package com.hippo.ehviewer.download.source

import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.download.ChapterLayout
import com.ehviewer.core.download.DEFAULT_DOWNLOAD_EXT
import com.ehviewer.core.download.DownloadManifest
import com.ehviewer.core.download.DownloadManifests
import com.ehviewer.core.download.DownloadPage
import com.ehviewer.core.download.DownloadPlan
import com.ehviewer.core.download.ManifestPage
import com.ehviewer.core.download.SourceDownloader
import com.ehviewer.core.download.existingPages
import com.ehviewer.core.download.extension
import com.ehviewer.core.download.extensionFromUrl
import com.ehviewer.core.download.normalizeExtension
import com.ehviewer.core.download.pendingPages
import com.ehviewer.core.download.resumeProgress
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

/** 整本失败后再重新拉一次计划（gg.js 轮换、htmanga 签名过期都靠这一下）。 */
private const val PLAN_REFRESH = 1

/**
 * 非 E 站任务的执行体。
 *
 * 和 `SpiderQueen` 的分工：`SpiderQueen` 负责 E 站（H@H 节点、ptoken、原图兜底、racing），
 * 这里负责其它所有站（直链、需要请求头、可能按天签名、可能多话的）。
 *
 * 落盘布局：
 * - 单话源（hitomi、绅士漫画）：`downloadLocation/<书名目录>/00000001.webp` + `pages.json`
 * - 多话源（picacg）：`downloadLocation/<书名目录>/<话目录>/00000001.jpg`，每话一份 `pages.json`
 *
 * 回调沿用 [OnSpiderListener]，索引是**整本的全局页号**（各话串起来数），
 * 所以下载页的「x/y」对多话本也是整本口径。
 */
class SourceDownloadRunner(
    private val info: DownloadInfo,
    private val downloader: SourceDownloader,
    private val listener: OnSpiderListener,
    private val kind: String,
) {
    private var job: Job? = null

    /** 站点自己的作品 id：picacg 的完整 id 在 GID_TEXT 里，其它源就是数字 gid。 */
    private val galleryId: String get() = info.gidText ?: info.gid.toString()

    /**
     * 开始下载。回调都在 [start] 出来的协程里：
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
                AppLog.w(TAG, "download ${info.site}:$galleryId failed", e)
                listener.onFinish(0, 0, 0, failed = true)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    /** 给 `DownloadManager` 用：这个任务还在不在跑。 */
    val isActive: Boolean get() = job?.isActive == true

    private suspend fun run() {
        val dirname = info.dirname ?: run {
            AppLog.w(TAG, "no dirname for ${info.site}:$galleryId")
            listener.onFinish(0, 0, 0, failed = true)
            return
        }
        val root = downloadLocation / dirname
        root.mkdirs()

        var plan = downloader.plan(galleryId, null)
        // 页数为 0 = 真的没有页可下（不是「已经下完」：整本下完时 totalPages 仍大于 0，
        // chapters 为空但 bookDonePages 是整本页数，走下面正常结算）
        if (plan.totalPages == 0) {
            AppLog.w(TAG, "no pages for ${info.site}:$galleryId")
            listener.onFinish(0, 0, 0, failed = true)
            return
        }
        var total = plan.totalPages
        listener.onGetPages(total)
        writeManifests(root, plan)

        var downloaded = 0L
        var failed = false
        // 已经为「直链过期」刷新过页表的话（同一话只刷一次，别每页都打一次详情）
        val refreshedChapters = mutableSetOf<Int>()

        // 断点：各话目录里已有的页直接算完成，并把已下的字节先记进进度。
        // 进度按「整本」算：计划里可能只剩没下完的那几话，已完成的话由 bookDonePages 补上。
        var existing = scanExisting(root, plan)
        var finished = resumeProgress(plan.planPages, plan.bookDonePages, plan.totalPages, existing.keys).finished
        var shown = plan.bookDonePages
        existing.entries.sortedBy { it.key }.forEach { (index, size) ->
            shown++
            downloaded += size
            // 显示页号加偏移：计划内第 0 页在整本里是第 bookDonePages 页
            listener.onPageSuccess(plan.bookDonePages + index, shown, downloaded.toInt(), total)
        }

        var refreshes = 0
        while (true) {
            // 待下页用**计划内**页号：计划可能只含剩下那几话，用整本页号会定位不到
            val todo = pendingPages(plan.planPages, existing.keys)
            if (todo.isEmpty()) break
            val failedNow = mutableListOf<Int>()
            todo.forEach { planIndex ->
                coroutineContext.ensureActive()
                val located = ChapterLayout.locate(plan, planIndex) ?: return@forEach
                val (chapterIndex, localIndex) = located
                val chapter = plan.chapters[chapterIndex]
                val dir = chapterDir(root, plan, chapterIndex)
                val displayIndex = plan.bookDonePages + planIndex
                val onPageDone: (Long) -> Unit = { size ->
                    finished++
                    downloaded += size
                    listener.onPageSuccess(displayIndex, finished, downloaded.toInt(), total)
                }
                var failure = downloadPage(dir, localIndex, chapter.pages[localIndex], displayIndex, total, onPageDone)
                if (failure != null) {
                    // 直链过期（401/403）：回详情**只刷新这一话**的页表，再重试这一页一次。
                    // 不整本重拉：一本要下几分钟，令牌几乎必然过期，整本重拉的代价太大。
                    failure = retryExpiredPage(
                        failure = failure,
                        alreadyRefreshed = chapterIndex in refreshedChapters,
                        isExpired = downloader::isExpiredLink,
                        refresh = {
                            val fresh = runCatching { downloader.refreshChapter(galleryId, chapter.id) }.getOrNull()
                            if (fresh != null && localIndex in fresh.indices) {
                                refreshedChapters += chapterIndex
                                plan = plan.copy(
                                    chapters = plan.chapters.toMutableList().also { it[chapterIndex] = chapter.copy(pages = fresh) },
                                )
                                AppLog.i(TAG, "chapter ${chapter.id} link expired, refreshed ${fresh.size} pages")
                                true
                            } else {
                                false
                            }
                        },
                        retry = {
                            if (plan.chapters[chapterIndex].pages.size != chapter.pages.size) {
                                // 页数变了：分母跟着改，清单也重写，别让续传对不上
                                total = plan.totalPages
                                listener.onGetPages(total)
                                writeManifests(root, plan)
                            }
                            downloadPage(dir, localIndex, plan.chapters[chapterIndex].pages[localIndex], displayIndex, total, onPageDone)
                        },
                    ).let { ok -> if (ok) null else failure }
                }
                if (failure != null) {
                    listener.onPageFailure(displayIndex, failure.message, 0, 0, total)
                    failedNow += planIndex
                }
            }
            if (failedNow.isEmpty()) break
            // 1-2 页失败按「这几页失败」结算（已下的留着下次续）；连续多页失败或整轮全挂才整本重拉
            if (refreshes >= PLAN_REFRESH || !shouldRefetchPlan(failedNow.size, todo.size)) {
                failed = true
                break
            }
            refreshes++
            AppLog.i(TAG, "refetch plan for ${info.site}:$galleryId after ${failedNow.size} failures")
            val fresh = runCatching { downloader.plan(galleryId, null) }.getOrNull()
            // 重拉的计划也可能「已经全下完」（chapters 为空但整本页数还在），那种要照常结算
            if (fresh != null && fresh.totalPages > 0) {
                plan = fresh
                total = plan.totalPages
                listener.onGetPages(total)
                writeManifests(root, plan)
                existing = scanExisting(root, plan)
                finished = resumeProgress(plan.planPages, plan.bookDonePages, plan.totalPages, existing.keys).finished
            }
        }

        val allDone = pendingPages(plan.planPages, scanExisting(root, plan).keys).isEmpty()
        // 全下完：清单里补上每页字节数（下载前那一次写的时候文件还不全）
        if (allDone) writeManifests(root, plan)
        if (allDone && Settings.saveAsCbz.value) {
            listener.onArchiving()
            if (!archive(root, dirname, plan)) failed = true
        }
        listener.onFinish(finished.coerceAtMost(total), downloaded.toInt(), total, failed || !allDone)
    }

    /**
     * 打 CBZ。
     *
     * 单话源：整本一个包，落在书名目录里（和 E 站一致）。
     * 多话源：**每话一个包**，落在各自的话目录里（同一个文件名 `<gid>.cbz` 在有话目录隔离，
     * 不会互相覆盖）。整本打一个包要把各话目录都并进 SpiderDen 的 fileIndex，改动比收益大。
     */
    private suspend fun archive(root: Path, dirname: String, plan: DownloadPlan): Boolean {
        val multi = ChapterLayout.isMulti(plan)
        var ok = true
        plan.chapters.forEachIndexed { index, chapter ->
            if (chapter.pages.isEmpty()) return@forEachIndexed
            val relative = if (multi) {
                val sub = ChapterLayout.relativeDir(plan, index) ?: return@forEachIndexed
                "$dirname/$sub"
            } else {
                dirname
            }
            val archived = runCatching {
                SpiderDen(info.galleryInfo, relative).archive(chapter.pages.size, refreshMetadata = false)
            }.onFailure {
                AppLog.w(TAG, "archive failed for ${info.site}:$galleryId chapter $index", it)
            }.getOrDefault(false)
            if (!archived) ok = false
        }
        return ok
    }

    private fun chapterDir(root: Path, plan: DownloadPlan, index: Int): Path {
        val sub = ChapterLayout.relativeDir(plan, index) ?: return root
        return root / sub
    }

    /** 每话一份页表清单：断网重开阅读器时靠它，不用先联网拿详情。 */
    private fun writeManifests(root: Path, plan: DownloadPlan) {
        val multi = ChapterLayout.isMulti(plan)
        plan.chapters.forEachIndexed { index, chapter ->
            if (chapter.pages.isEmpty()) return@forEachIndexed
            val dir = chapterDir(root, plan, index)
            dir.mkdirs()
            // 多话源用章节标题，单话源用书名
            val title = if (multi) {
                chapter.title?.takeIf { it.isNotBlank() } ?: info.title.orEmpty()
            } else {
                info.title.orEmpty()
            }
            DownloadManifests.write(
                dir,
                DownloadManifest(
                    site = info.site,
                    galleryId = galleryId,
                    title = title,
                    chapterId = chapter.id,
                    pages = chapter.pages.mapIndexed { pageIndex, it ->
                        // 断点续传时已存在的页能读到大小，先写上；全下完后再刷一次完整值
                        val ext = normalizeExtension(it.ext) ?: extensionFromUrl(it.url) ?: DEFAULT_DOWNLOAD_EXT
                        val file = dir / perFilename(pageIndex, ext)
                        ManifestPage(it.url, it.headers, it.ext, bytes = file.metadataOrNull()?.size)
                    },
                    savedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    /** 下第 [globalIndex] 页（在 [dir] 里的 [localIndex] 号位），最多试 [PAGE_ATTEMPTS] 次。 */
    private suspend fun downloadPage(
        dir: Path,
        localIndex: Int,
        page: DownloadPage,
        globalIndex: Int,
        total: Int,
        onDone: (Long) -> Unit,
    ): Throwable? {
        dir.mkdirs()
        val target = dir / perFilename(localIndex, page.extension())
        if (target.exists()) {
            onDone(target.metadataOrNull()?.size ?: 0L)
            return null
        }
        val startedAt = NetStats.begin()
        NetStats.request(kind, page.url)
        repeat(PAGE_ATTEMPTS) { attempt ->
            try {
                val size = DownloadTransfer.toFile(page.url, page.headers, target) { totalBytes, done, read ->
                    listener.onPageDownload(globalIndex, totalBytes, done, read)
                }
                NetStats.success(kind, page.url, size, startedAt)
                onDone(size)
                return null
            } catch (e: CancellationException) {
                NetStats.interrupted(kind, page.url, startedAt)
                target.delete()
                throw e
            } catch (e: Throwable) {
                val last = attempt == PAGE_ATTEMPTS - 1
                AppLog.w(TAG, "page ${globalIndex + 1}/$total attempt ${attempt + 1} failed: ${e.message}")
                if (last) {
                    NetStats.failure(kind, page.url, e.message ?: e.javaClass.simpleName, startedAt)
                    // 失败回调交给调用方：它可能先换新直链再试一次，先报失败会闪一下
                    return e
                }
                delay(500L * (attempt + 1))
            }
        }
        return null
    }

    /** 全局页号 → 字节数；各话目录分别扫，页号加上该话的起始偏移。 */
    private fun scanExisting(root: Path, plan: DownloadPlan): Map<Int, Long> {
        var offset = 0
        val result = LinkedHashMap<Int, Long>()
        plan.chapters.forEachIndexed { index, chapter ->
            val dir = chapterDir(root, plan, index)
            val names = runCatching { dir.list().map { it.name } }.getOrDefault(emptyList())
            val sizes = runCatching {
                dir.list().associate { it.name to (it.metadataOrNull()?.size ?: 0L) }
            }.getOrDefault(emptyMap())
            existingPages(names, sizes, chapter.pages.size).forEach { (local, size) ->
                result[offset + local] = size
            }
            offset += chapter.pages.size
        }
        return result
    }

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
