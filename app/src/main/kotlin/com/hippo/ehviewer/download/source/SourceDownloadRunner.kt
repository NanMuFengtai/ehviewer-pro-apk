package com.hippo.ehviewer.download.source

import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.files.delete
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.list
import com.ehviewer.core.files.metadataOrNull
import com.ehviewer.core.files.mkdirs
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.exception.FatalException
import com.hippo.ehviewer.download.downloadLocation
import com.hippo.ehviewer.spider.SpiderDen
import com.hippo.ehviewer.spider.SpiderQueen.OnSpiderListener
import com.hippo.ehviewer.spider.perFilename
import com.hippo.ehviewer.util.AppLog
import com.hippo.ehviewer.util.NetStats
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okio.Path

private const val TAG = "SourceDownload"

/** 单页最多试几次（每次之间退避）。 */
private const val PAGE_ATTEMPTS = 3

/** 整本失败后再重新拉一次页表（gg.js 轮换、htmanga 签名过期都靠这一下）。 */
private const val PAGE_LIST_REFRESH = 1

/**
 * 非 E 站任务的执行体。
 *
 * 和 `SpiderQueen` 的分工：`SpiderQueen` 负责 E 站（H@H 节点、ptoken、原图兜底、racing），
 * 这里负责其它所有站（直链、需要请求头、可能按天签名的都算）。
 *
 * 回调沿用 [OnSpiderListener]，所以下载页、通知、限速统计都感知不到差别。
 */
class SourceDownloadRunner(
    private val info: DownloadInfo,
    private val downloader: SourceDownloader,
    private val listener: OnSpiderListener,
    private val kind: String,
) {
    private var job: Job? = null

    /**
     * 开始下载。回调都在 [launch] 出来的协程里：
     * `onGetPages` → 每页 `onPageSuccess`/`onPageFailure` → （CBZ 时 `onArchiving`）→ `onFinish`。
     * 被 [stop] 取消时不发 `onFinish`：任务状态由 `DownloadManager` 自己结算成「未开始」。
     */
    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: FatalException) {
                listener.onFatal(e)
            } catch (e: Throwable) {
                AppLog.w(TAG, "download ${info.site}:${info.gid} failed", e)
                listener.onFinish(0, 0, 0, failed = true)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private suspend fun run() {
        val dirname = info.dirname ?: run {
            AppLog.w(TAG, "no dirname for ${info.site}:${info.gid}")
            listener.onFinish(0, 0, 0, failed = true)
            return
        }
        val dir = downloadLocation / dirname
        dir.mkdirs()

        var pages = downloader.plan(info.gid.toString(), null)
        if (pages.isEmpty()) {
            AppLog.w(TAG, "no pages for ${info.site}:${info.gid}")
            listener.onFinish(0, 0, 0, failed = true)
            return
        }
        var total = pages.size
        listener.onGetPages(total)
        // 页表落一份到下载目录：断网重开阅读器时靠它，不用先联网拿详情
        writeManifest(dir, pages)

        var finished = 0
        var downloaded = 0L
        var failed = false

        // 断点：目录里已经有的页直接算完成，并把已下的字节先记进进度
        var existing = scanExisting(dir, total)
        existing.forEach { (index, size) ->
            finished++
            downloaded += size
            listener.onPageSuccess(index, finished, downloaded.toInt(), total)
        }

        var refreshes = 0
        while (true) {
            val todo = pendingPages(total, existing.keys)
            if (todo.isEmpty()) break
            val failedNow = mutableListOf<Int>()
            todo.forEach { index ->
                coroutineContext.ensureActive()
                val page = pages[index]
                val ok = downloadPage(index, page, dir, total) { size ->
                    finished++
                    downloaded += size
                    listener.onPageSuccess(index, finished, downloaded.toInt(), total)
                }
                if (!ok) failedNow += index
            }
            if (failedNow.isEmpty()) break
            if (refreshes >= PAGE_LIST_REFRESH) {
                // 页表也重拉过了，还是失败：按失败收尾，已下的页留着给下次续
                failed = true
                break
            }
            refreshes++
            AppLog.i(TAG, "refetch page list for ${info.site}:${info.gid} after ${failedNow.size} failures")
            pages = runCatching { downloader.plan(info.gid.toString(), null) }.getOrNull() ?: pages
            total = pages.size
            listener.onGetPages(total)
            existing = scanExisting(dir, total)
            // 重新扫一遍：把这一轮已经下成的页算进 finished
            finished = existing.size
        }

        val allDone = pendingPages(total, scanExisting(dir, total).keys).isEmpty()
        if (allDone && Settings.saveAsCbz.value) {
            listener.onArchiving()
            val ok = runCatching {
                SpiderDen(info.galleryInfo, dirname).archive(total, refreshMetadata = false)
            }.onFailure { AppLog.w(TAG, "archive failed for ${info.site}:${info.gid}", it) }.getOrDefault(false)
            if (!ok) failed = true
        }
        listener.onFinish(finished.coerceAtMost(total), downloaded.toInt(), total, failed || !allDone)
    }

    /** 下第 [index] 页，最多试 [PAGE_ATTEMPTS] 次；成功返回 true。 */
    private suspend fun downloadPage(
        index: Int,
        page: DownloadPage,
        dir: Path,
        total: Int,
        onDone: (Long) -> Unit,
    ): Boolean {
        val target = dir / perFilename(index, page.extension())
        if (target.exists()) {
            onDone(target.metadataOrNull()?.size ?: 0L)
            return true
        }
        val startedAt = NetStats.begin()
        NetStats.request(kind, page.url)
        repeat(PAGE_ATTEMPTS) { attempt ->
            try {
                val size = DownloadTransfer.toFile(page.url, page.headers, target) { totalBytes, done, read ->
                    listener.onPageDownload(index, totalBytes, done, read)
                }
                NetStats.success(kind, page.url, size, startedAt)
                onDone(size)
                return true
            } catch (e: CancellationException) {
                NetStats.interrupted(kind, page.url, startedAt)
                target.delete()
                throw e
            } catch (e: Throwable) {
                val last = attempt == PAGE_ATTEMPTS - 1
                AppLog.w(TAG, "page ${index + 1}/$total attempt ${attempt + 1} failed: ${e.message}")
                if (last) {
                    NetStats.failure(kind, page.url, e.message ?: e.javaClass.simpleName, startedAt)
                    listener.onPageFailure(index, e.message, 0, 0, total)
                    return false
                }
                delay(500L * (attempt + 1))
            }
        }
        return false
    }

    private fun writeManifest(dir: Path, pages: List<DownloadPage>) {
        DownloadManifests.write(
            dir,
            DownloadManifest(
                site = info.site,
                galleryId = info.gid.toString(),
                title = info.title.orEmpty(),
                pages = pages.map { ManifestPage(it.url, it.headers, it.ext) },
                savedAt = System.currentTimeMillis(),
            ),
        )
    }

    /** 目录里已有的页：文件名 → 页号，值是字节数。 */
    private fun scanExisting(dir: Path, total: Int): Map<Int, Long> {
        val names = runCatching { dir.list().map { it.name } }.getOrDefault(emptyList())
        val sizes = runCatching {
            dir.list().associate { it.name to (it.metadataOrNull()?.size ?: 0L) }
        }.getOrDefault(emptyMap())
        return existingPages(names, sizes, total)
    }

    /** 给 `DownloadManager` 用：这个任务还在不在跑。 */
    val isActive: Boolean get() = job?.isActive == true

    companion object {
        /** 各源的流量统计分类（诊断页里能分开看）。 */
        fun kindOf(site: String): String = when (site) {
            "hitomi" -> "hitomi下载"
            "htmanga" -> "绅士漫画下载"
            "picacg" -> "哔咔下载"
            "nhentai" -> "N站下载"
            else -> "多源下载"
        }
    }
}
