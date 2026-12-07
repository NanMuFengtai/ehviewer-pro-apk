package com.hippo.ehviewer.ios.download

import com.ehviewer.core.download.ChapterLayout
import com.ehviewer.core.download.ChapterPlan
import com.ehviewer.core.download.DownloadPage
import com.ehviewer.core.download.DownloadPlan
import com.ehviewer.core.download.extension
import com.ehviewer.core.download.normalizeExtension
import com.ehviewer.core.source.SourceId
import com.ehviewer.core.source.SourceImage
import com.ehviewer.core.source.picacg.PicacgFake
import com.hippo.ehviewer.ios.net.AppHttp
import com.hippo.ehviewer.ios.net.IosLog
import com.hippo.ehviewer.ios.source.CoreSources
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
 * iOS 的下载引擎。
 *
 * 契约用 **core/common 的** `DownloadPlan` / `ChapterPlan` / `DownloadPage`（`com.ehviewer.core.download`），
 * 目录布局用 core 的 [ChapterLayout]：单话源不建子目录、多话源按 `dirName` 或两位序号建子目录。
 * iOS 只负责「把 core 的源翻译成 plan」和「把页写到磁盘」，不另写一套规则。
 *
 * 规则照 Android 的 `SourceDownloadRunner`（`docs/MULTI-SOURCE-DOWNLOAD.md` §5）：
 * - 一次只下一本；页串行，页间 20ms（hitomi/CDN 抢太快会 429）；
 * - 每页 3 次尝试，退避 1s / 3s；
 * - 某页彻底失败后**重拉一次 plan**（gg.js 轮换、htmanga 的 `verify` 跨天过期都吃这一下），
 *   页数/章节结构变了就不采用；
 * - 断点：开跑前扫目录，已有的 `00000001.webp` 直接算完成；
 * - 写盘先 `.part` 再 `atomicMove`；
 * - 进度每 5 页 / 2 秒 / 结束落一次 Prefs。
 *
 * 和 Android 的差别：没有前台服务；App 退后台会被系统挂起，回前台自动续（协程没被打断就不算失败）。
 */
object IosDownloader {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    // 只在前台/主线程写
    private var currentSite: Site? = null
    private var currentId: String? = null

    /** 当前任务是不是「只下某一话」（picacg）；null 表示整本。暂停后继续要用它。 */
    private var currentChapterId: String? = null

    fun isRunning(): Boolean = job?.isActive == true

    /** 后台起一个任务（UI 用）。同一时间只保留一个任务。 */
    fun start(
        site: Site,
        sourceId: SourceId,
        galleryId: String,
        /** picacg 只下某一话；null = 整本（会跳过已经整话下完的）。 */
        chapterId: String? = null,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        onEnd: (DownloadState) -> Unit = {},
    ) {
        job?.cancel()
        currentSite = site
        currentId = galleryId
        currentChapterId = chapterId
        job = scope.launch {
            val state = download(site, sourceId, galleryId, chapterId, onProgress)
            onEnd(state)
        }
    }

    /** 暂停：取消协程 + 状态写「已暂停」。已下好的页留在盘上，继续时靠扫描跳过。 */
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

    /** 继续 = 重新开一遍（断点靠扫描）。 */
    fun resume(
        site: Site,
        sourceId: SourceId,
        galleryId: String,
        chapterId: String? = currentChapterId,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        onEnd: (DownloadState) -> Unit = {},
    ) = start(site, sourceId, galleryId, chapterId, onProgress, onEnd)

    /** 同步下一本（冒烟直接用这个）。 */
    suspend fun download(
        site: Site,
        sourceId: SourceId,
        galleryId: String,
        /** picacg 只下某一话；null = 整本（会跳过已经整话下完的）。 */
        chapterId: String? = null,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): DownloadState {
        currentSite = site
        currentId = galleryId
        currentChapterId = chapterId
        DownloadStore.setState(site, galleryId, DownloadState.DOWNLOADING)
        IosLog.append("[download] start ${site.name}:$galleryId chapter=${chapterId ?: "all"}")
        val backgroundToken = BackgroundTask.begin()
        return try {
            runDownload(site, sourceId, galleryId, chapterId, onProgress)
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

    // ---------- 取页：core 源 → DownloadPlan ----------

    /**
     * 一次下载的计划。
     *
     * [full] 是整本所有话（算进度分母、算目录序号），[todo] 是这次真正要下的：
     * 单话下载只有那一话；整本下载会剔掉**整话已下完**的。两者分开是因为
     * 「只下第 2 话」时进度分母仍要是整本，而目录名要用原始序号。
     */
    private data class Planned(
        val title: String,
        val full: DownloadPlan,
        val todo: DownloadPlan,
    )

    /**
     * 把 core 的详情翻译成下载计划。
     *
     * 单话源（hitomi/绅漫/单话本 picacg）：一个 `id=null` 的 chapter，落在书名目录。
     * 多话源（picacg）：逐话取页表，`dirName` 用**原始序号**（`01`/`02`）——
     * 单话下载时 plan 里只有一话，若交给 `ChapterLayout` 按 plan 内下标补零会落到 `01`，
     * 和整本下载的 `02` 对不上，所以这里显式给目录名（Android 的 `PicacgChapterPlan` 同做法）。
     */
    private suspend fun planOf(
        site: Site,
        sourceId: SourceId,
        galleryId: String,
        chapterId: String?,
    ): Planned {
        val detail = CoreSources.detail(sourceId, galleryId)
        val title = detail.gallery.title.ifBlank { "#$galleryId" }
        if (detail.chapters.isEmpty()) {
            val pages = detail.pages.map(::toDownloadPage)
            val plan = if (sourceId == SourceId.PICACG) {
                // picacg 的单话本也落成一个「话」（目录 01、清单带 chapterId=1）：
                // 卡片才会显示「1 話 · 12P」、阅读器按话读，和 Android 的 runner 口径一致。
                // 详情页的章节区判据是 `chapters.size > 1`，单话本仍然不显示章节区。
                DownloadPlan(chapters = listOf(ChapterPlan(id = "1", dirName = "01", pages = pages)))
            } else {
                DownloadPlan(chapters = listOf(ChapterPlan(id = null, pages = pages)))
            }
            return Planned(title, plan, plan)
        }
        val full = detail.chapters.map { chapter ->
            val one = CoreSources.detail(sourceId, galleryId, chapter.id, includeRelated = false)
            ChapterPlan(
                id = chapter.id,
                title = chapter.title.ifBlank { null },
                dirName = (chapter.index + 1).toString().padStart(2, '0'),
                pages = one.pages.map(::toDownloadPage),
            )
        }
        val selected = if (chapterId != null) full.filter { it.id == chapterId }.ifEmpty { full } else full
        val downloaded = DownloadStore.downloadedChapterIds(site, galleryId)
        val todo = selected.filterNot { it.id in downloaded }
        return Planned(title, DownloadPlan(chapters = full), DownloadPlan(chapters = todo))
    }

    private fun toDownloadPage(image: SourceImage): DownloadPage = DownloadPage(
        url = image.primaryUrl,
        headers = image.headers,
        // 扩展名规则交给 core：iOS 不另写一套
        ext = normalizeExtension(image.mimeType),
    )

    private suspend fun runDownload(
        site: Site,
        sourceId: SourceId,
        galleryId: String,
        chapterId: String?,
        onProgress: (Int, Int) -> Unit,
    ): DownloadState {
        var planned = planOf(site, sourceId, galleryId, chapterId)
        var title = planned.title
        val relativeBase = DownloadLayout.dirName(site, galleryId, title)
        DownloadStore.register(site, galleryId, title, relativeBase)
        val baseDir = "${DownloadDirs.root()}/$relativeBase".toPath()
        FileSystem.SYSTEM.createDirectories(baseDir)

        if (planned.todo.totalPages == 0) {
            // 已经全下完（整本点第二次 / 单话点第二次）：直接结算成完成，不报错
            val pages = DownloadStore.downloadedPageTotal(site, galleryId)
            DownloadStore.setProgress(site, galleryId, pages, pages)
            DownloadStore.setState(site, galleryId, DownloadState.FINISHED)
            IosLog.append("[download] nothing to do ${site.name}:$galleryId (${pages}P already)")
            return DownloadState.FINISHED
        }
        var todo = planned.todo
        writeManifests(site, galleryId, title, todo, baseDir)

        // 进度分母按**整本**算（和 Android 同口径）；done 从磁盘上已有的页数开始
        val bookTotal = planned.full.totalPages
        var done = DownloadStore.downloadedPageTotal(site, galleryId)
        DownloadStore.setProgress(site, galleryId, done, bookTotal)
        onProgress(done, bookTotal)
        IosLog.append("[download] resume ${site.name}:$galleryId $done/$bookTotal in ${baseDir.name}")

        var replanned = false
        var lastProgressAt = Clock.System.now().toEpochMilliseconds()
        for (chapterIndex in todo.chapters.indices) {
            val chapter = todo.chapters[chapterIndex]
            val dir = chapterDir(baseDir, todo, chapterIndex)
            FileSystem.SYSTEM.createDirectories(dir)
            for (pageIndex in chapter.pages.indices) {
                val page = chapter.pages[pageIndex]
                val target = dir / DownloadLayout.pageName(pageIndex, page.extension())
                if (isComplete(target)) continue

                val ok = fetchToFile(page, target)
                if (!ok) {
                    if (!replanned) {
                        replanned = true
                        val fresh = runCatching { planOf(site, sourceId, galleryId, chapterId) }.getOrNull()
                        // 章节数或页数变了就不换：换了会让已下的页错位
                        if (fresh != null && sameShape(todo, fresh.todo)) {
                            todo = fresh.todo
                            title = fresh.title
                            planned = fresh
                            writeManifests(site, galleryId, title, todo, baseDir)
                            IosLog.append("[download] replanned ${site.name}:$galleryId at $chapterIndex/$pageIndex")
                            continue
                        }
                    }
                    IosLog.append(
                        "[download] page failed ${site.name}:$galleryId chapter=$chapterIndex page=${pageIndex + 1}",
                    )
                    DownloadStore.setProgress(site, galleryId, done, bookTotal)
                    DownloadStore.setState(site, galleryId, DownloadState.ERROR)
                    return DownloadState.ERROR
                }
                done++
                val now = Clock.System.now().toEpochMilliseconds()
                if (done % 5 == 0 || done == bookTotal || now - lastProgressAt > 2_000) {
                    lastProgressAt = now
                    DownloadStore.setProgress(site, galleryId, done, bookTotal)
                    onProgress(done, bookTotal)
                }
                delay(20)
            }
        }

        // 完成判定看**整本**（这次要下的都下完了）；页数用磁盘实际，删过话也不会虚高
        val todoComplete = todo.chapters.indices.all { chapterIndex ->
            val dir = chapterDir(baseDir, todo, chapterIndex)
            todo.chapters[chapterIndex].pages.indices.all { pageIndex ->
                isComplete(dir / DownloadLayout.pageName(pageIndex, todo.chapters[chapterIndex].pages[pageIndex].extension()))
            }
        }
        // 再写一次清单：上面那次是计划时就写的（那时还没有页文件），
        // 这次把已经落盘的页的字节数补进去，供读取侧做完整性校验
        writeManifests(site, galleryId, title, todo, baseDir)
        val pages = DownloadStore.downloadedPageTotal(site, galleryId)
        val state = if (todoComplete) DownloadState.FINISHED else DownloadState.ERROR
        DownloadStore.setProgress(site, galleryId, if (todoComplete) pages else done, if (todoComplete) pages else bookTotal)
        DownloadStore.setState(site, galleryId, state)
        IosLog.append("[download] ${if (todoComplete) "done" else "incomplete"} ${site.name}:$galleryId ${pages}P")
        return state
    }

    /** 多话源每话一个子目录一份清单；单话源直接放书名目录里。 */
    private fun chapterDir(baseDir: Path, plan: DownloadPlan, chapterIndex: Int): Path {
        val sub = ChapterLayout.relativeDir(plan, chapterIndex) ?: return baseDir
        return baseDir / sub
    }

    private fun writeManifests(
        site: Site,
        galleryId: String,
        title: String,
        plan: DownloadPlan,
        baseDir: Path,
    ) {
        val now = Clock.System.now().toEpochMilliseconds()
        val fs = FileSystem.SYSTEM
        plan.chapters.forEachIndexed { index, chapter ->
            val dir = chapterDir(baseDir, plan, index)
            // 每页**已经落盘**的字节数（这次还没下的就是 null，下次再补）
            val sizes = chapter.pages.mapIndexed { pageIndex, page ->
                runCatching {
                    fs.metadata(dir / DownloadLayout.pageName(pageIndex, page.extension())).size
                }.getOrNull()
            }
            PagesManifest.write(
                dir = dir,
                site = site.name.lowercase(),
                galleryId = galleryId,
                title = chapter.title ?: title,
                pages = chapter.pages,
                savedAt = now,
                chapterId = chapter.id,
                pageBytes = sizes,
            )
        }
    }

    private fun sameShape(a: DownloadPlan, b: DownloadPlan): Boolean =
        a.chapters.size == b.chapters.size &&
            a.chapters.indices.all { a.chapters[it].pages.size == b.chapters[it].pages.size }

    private fun countExisting(plan: DownloadPlan, baseDir: Path): Int {
        var count = 0
        for (chapterIndex in plan.chapters.indices) {
            val chapter = plan.chapters[chapterIndex]
            val dir = chapterDir(baseDir, plan, chapterIndex)
            for (pageIndex in chapter.pages.indices) {
                if (isComplete(dir / DownloadLayout.pageName(pageIndex, chapter.pages[pageIndex].extension()))) {
                    count++
                }
            }
        }
        return count
    }

    private fun isComplete(path: Path): Boolean = runCatching {
        val fs = FileSystem.SYSTEM
        fs.exists(path) && (fs.metadata(path).size ?: 0L) > 0L
    }.getOrDefault(false)

    /** 一页：3 次尝试，退避 1s / 3s；成功写成 `.part` 再原子改名。 */
    private suspend fun fetchToFile(page: DownloadPage, target: Path): Boolean {
        // picacg 假数据：地址是 fake-image:，不是 http(s)，直接写端内生成的 PNG。
        // 这条只会在 `PicacgFake` 的假数据模式下出现，真实源永远走网络。
        if (PicacgFake.isFakeImage(page.url)) {
            return runCatching {
                val fs = FileSystem.SYSTEM
                val tmp = (target.parent ?: target) / (target.name + ".part")
                fs.write(tmp) { write(IosFakeImage.png(page.url)) }
                fs.atomicMove(tmp, target)
                true
            }.getOrElse { false }
        }
        var lastError: String? = null
        for (attempt in 0 until 3) {
            try {
                val response = AppHttp.client.get(page.url, page.headers)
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
        IosLog.append("[download] fetch failed ${page.url} $lastError")
        return false
    }
}
