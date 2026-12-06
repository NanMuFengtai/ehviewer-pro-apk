package com.hippo.ehviewer.ios.download

import com.ehviewer.core.source.SourceId
import com.ehviewer.core.source.SourceImage
import com.hippo.ehviewer.ios.net.IosLog
import com.hippo.ehviewer.ios.source.CoreSources
import com.hippo.ehviewer.ios.net.AppHttp
import com.hippo.ehviewer.ios.source.Site
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import kotlin.time.Clock

/**
 * iOS 的下载引擎（M1：只有取页 + 落盘 + 状态 + 清单，还没有下载页 UI）。
 *
 * 规则全部照 Android 的 `SourceDownloadRunner`（`docs/MULTI-SOURCE-DOWNLOAD.md` §5）：
 * - **一次只下一本、页串行**，每页之间歇 20ms（hitomi/CDN 抢太快会 429）；
 * - 每页最多 3 次尝试，退避 1s / 3s；
 * - 一整页彻底失败后**重拉一次页表**（gg.js 轮换、htmanga 的 `verify` 跨天过期都吃这一下），
 *   拿到新 URL 再试同一页；页数变了就不换（宁可按旧页表报失败，也不要把页错位写进目录）；
 * - 断点：开跑前扫目录，已有的 `00000001.webp` 这类文件直接算完成；
 * - 写盘先写 `.part` 再 `atomicMove`，半截文件不会被当成有效页；
 * - 进度每 5 页（或结束/失败/暂停）落一次 Prefs，别每页都写。
 *
 * 和 Android 的差别：
 * - 没有前台服务/通知。**App 离开前台后进程被挂起，协程跟着停**；回前台自动接着跑
 *   （协程没被打断就不算失败）。首版就按「保持 App 在前台」设计，UI 要写明。
 * - 目录用 Application Support（见 [DownloadDirs]），并排除 iCloud 备份。
 */
object IosDownloader {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    // 只在前台/主线程写，K/N 上没有 @Volatile 的语义，保持单线程访问即可
    private var currentSite: Site? = null
    private var currentId: String? = null

    fun isRunning(): Boolean = job?.isActive == true

    fun currentTitle(): String? {
        val site = currentSite ?: return null
        val id = currentId ?: return null
        return DownloadStore.titleOf(site, id).takeIf { it.isNotBlank() }
    }

    /** 后台起一个任务（M2 的 UI 用）。同一时间只保留一个任务。 */
    fun start(
        site: Site,
        sourceId: SourceId,
        galleryId: String,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        onEnd: (DownloadState) -> Unit = {},
    ) {
        job?.cancel()
        currentSite = site
        currentId = galleryId
        job = scope.launch {
            val state = download(site, sourceId, galleryId, onProgress)
            onEnd(state)
        }
    }

    /** 暂停：取消协程 + 状态写「已暂停」。已经下好的页留在盘上，继续时靠扫描跳过。 */
    fun pause() {
        val site = currentSite
        val id = currentId
        job?.cancel()
        job = null
        if (site != null && id != null) {
            DownloadStore.setState(site, id, DownloadState.PAUSED)
            IosLog.append("[download] paused ${site.name}:$id")
        }
    }

    /** 继续 = 重新开一遍（断点靠扫描，不另存清单）。 */
    fun resume(
        site: Site,
        sourceId: SourceId,
        galleryId: String,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        onEnd: (DownloadState) -> Unit = {},
    ) = start(site, sourceId, galleryId, onProgress, onEnd)

    /**
     * 同步下一本（冒烟直接用这个，await 到结束再截图）。返回最终状态。
     */
    suspend fun download(
        site: Site,
        sourceId: SourceId,
        galleryId: String,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): DownloadState {
        currentSite = site
        currentId = galleryId
        DownloadStore.setState(site, galleryId, DownloadState.DOWNLOADING)
        IosLog.append("[download] start ${site.name}:$galleryId")
        // 争取几十秒宽限期：切出去的瞬间不至于写一半；真正挂起后回前台会自己续
        val backgroundToken = BackgroundTask.begin()
        return try {
            runDownload(site, sourceId, galleryId, onProgress)
        } catch (e: CancellationException) {
            DownloadStore.setState(site, galleryId, DownloadState.PAUSED)
            throw e
        } catch (t: Throwable) {
            IosLog.append("[download] failed ${site.name}:$galleryId ${t::class.simpleName}: ${t.message}")
            DownloadStore.setState(site, galleryId, DownloadState.ERROR)
            DownloadState.ERROR
        } finally {
            BackgroundTask.end(backgroundToken)
        }
    }

    private suspend fun runDownload(
        site: Site,
        sourceId: SourceId,
        galleryId: String,
        onProgress: (Int, Int) -> Unit,
    ): DownloadState {
        val detail = CoreSources.detail(sourceId, galleryId)
        val title = detail.gallery.title.ifBlank { "#$galleryId" }
        val relativeDir = DownloadLayout.dirName(site, galleryId, title)
        DownloadStore.register(site, galleryId, title, relativeDir)
        val dir = "${DownloadDirs.root()}/$relativeDir".toPath()
        val fs = FileSystem.SYSTEM
        fs.createDirectories(dir)

        var pages = detail.pages
        if (pages.isEmpty()) {
            IosLog.append("[download] no pages ${site.name}:$galleryId")
            DownloadStore.setState(site, galleryId, DownloadState.ERROR)
            return DownloadState.ERROR
        }
        PagesManifest.write(
            dir = dir,
            site = site.name.lowercase(),
            galleryId = galleryId,
            title = title,
            pages = pages,
            savedAt = Clock.System.now().toEpochMilliseconds(),
        )

        var done = pages.indices.count { index -> isComplete(dir / nameOf(index, pages[index])) }
        DownloadStore.setProgress(site, galleryId, done, pages.size)
        onProgress(done, pages.size)
        IosLog.append("[download] resume ${site.name}:$galleryId $done/${pages.size} in ${dir.name}")

        var replanned = false
        var lastProgressAt = Clock.System.now().toEpochMilliseconds()
        var index = 0
        while (index < pages.size) {
            val page = pages[index]
            val target = dir / nameOf(index, page)
            if (isComplete(target)) {
                index++
                continue
            }
            val ok = fetchToFile(page, target)
            if (!ok) {
                if (!replanned) {
                    replanned = true
                    val fresh = runCatching { CoreSources.detail(sourceId, galleryId) }.getOrNull()
                    if (fresh != null && fresh.pages.size == pages.size) {
                        pages = fresh.pages
                        PagesManifest.write(
                            dir = dir,
                            site = site.name.lowercase(),
                            galleryId = galleryId,
                            title = title,
                            pages = pages,
                            savedAt = Clock.System.now().toEpochMilliseconds(),
                        )
                        IosLog.append("[download] replanned ${site.name}:$galleryId at page ${index + 1}")
                        continue
                    }
                }
                IosLog.append("[download] page failed ${site.name}:$galleryId ${index + 1}/${pages.size}")
                DownloadStore.setProgress(site, galleryId, done, pages.size)
                DownloadStore.setState(site, galleryId, DownloadState.ERROR)
                return DownloadState.ERROR
            }
            index++
            done++
            val now = Clock.System.now().toEpochMilliseconds()
            if (index % 5 == 0 || index == pages.size || now - lastProgressAt > 2_000) {
                lastProgressAt = now
                DownloadStore.setProgress(site, galleryId, done, pages.size)
                onProgress(done, pages.size)
            }
            // 温和一点：CDN 抢太快会 429，Android 那边也是页间留缝
            delay(20)
        }

        val complete = pages.indices.all { i -> isComplete(dir / nameOf(i, pages[i])) }
        val state = if (complete) DownloadState.FINISHED else DownloadState.ERROR
        DownloadStore.setProgress(site, galleryId, if (complete) pages.size else done, pages.size)
        DownloadStore.setState(site, galleryId, state)
        IosLog.append("[download] ${if (complete) "done" else "incomplete"} ${site.name}:$galleryId $done/${pages.size}")
        return state
    }

    private fun nameOf(index: Int, page: SourceImage): String =
        DownloadLayout.pageName(index, DownloadLayout.extensionOf(page.primaryUrl, page.mimeType))

    private fun isComplete(path: Path): Boolean = runCatching {
        val fs = FileSystem.SYSTEM
        fs.exists(path) && fs.metadata(path).size.orZero() > 0
    }.getOrDefault(false)

    private fun Long?.orZero(): Long = this ?: 0L

    /**
     * 一页：3 次尝试，退避 1s / 3s。成功写成 `.part` 再原子改名。
     * 返回 false 表示这一页彻底失败（调用方负责重拉页表或报错）。
     */
    private suspend fun fetchToFile(page: SourceImage, target: Path): Boolean {
        val url = page.primaryUrl
        var lastError: String? = null
        for (attempt in 0 until 3) {
            try {
                val response = AppHttp.client.get(url, page.headers)
                if (response.status in 200..299 && response.body.isNotEmpty()) {
                    val fs = FileSystem.SYSTEM
                    val tmp = (target.parent ?: target) / (target.name + ".part")
                    fs.write(tmp) { write(response.body) }
                    fs.atomicMove(tmp, target)
                    return true
                }
                lastError = "HTTP ${response.status}"
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                lastError = t.message ?: t::class.simpleName
            }
            if (attempt < 2) delay(if (attempt == 0) 1_000 else 3_000)
        }
        IosLog.append("[download] fetch failed $url $lastError")
        return false
    }
}
