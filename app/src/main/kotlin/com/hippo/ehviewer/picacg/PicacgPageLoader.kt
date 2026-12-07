package com.hippo.ehviewer.picacg

import com.ehviewer.core.files.delete
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.sendTo
import com.ehviewer.core.source.SourceGalleryDetail
import com.hippo.ehviewer.gallery.NextChapterPrefetcher
import com.hippo.ehviewer.gallery.PageLoader
import com.hippo.ehviewer.gallery.PagePrefetchCache
import com.hippo.ehviewer.image.Image
import com.hippo.ehviewer.image.ImageSource
import com.hippo.ehviewer.image.PathSource
import com.hippo.ehviewer.util.displayString
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Path

/** 在飞 + 排队的请求上限，网络卡死时不能无限堆协程。 */
private const val MAX_QUEUED_REQUESTS = 12

/**
 * 哔咔的阅读器页加载器。
 *
 * 复用 E 站的 [PageLoader]（缓存、预取、手势），只替换取图：一话的图片直接给 URL，
 * 下载到 `cacheDir/picacg/<id>-<话>/<页号>`；内测假数据在本地生成 PNG。
 *
 * 多话本靠 [chapters] 暴露章节表，阅读器底部/结尾的「下一話」走 [switchChapter]。
 * 进度按 (本子 id, 话) 写进 [PicacgHistory]。
 */
class PicacgPageLoader(
    scope: CoroutineScope,
    val detail: SourceGalleryDetail,
    val chapterId: String,
    startPage: Int,
    private val onSwitchChapter: (String) -> Unit = {},
) : PageLoader(scope, null, startPage, detail.pages.size), NextChapterPrefetcher {

    private val jobs = ConcurrentHashMap<Int, Job>()

    override val title: String
        get() = detail.gallery.title.ifBlank { "哔咔 #${detail.gallery.id}" }

    override val autoSaveProgress: Boolean get() = true

    override val chapters: List<PageLoader.ChapterEntry>
        get() = detail.chapters.mapNotNull { chapter ->
            chapter.id.toLongOrNull()?.let { PageLoader.ChapterEntry(it, chapter.title, chapter.index) }
        }

    override val currentChapterIndex: Int
        get() = chapters.indexOfFirst { it.id == chapterId.toLongOrNull() }

    override fun switchChapter(chapterId: Long) = onSwitchChapter(chapterId.toString())

    /** 本话的预取作用域：切话后新 loader 用它从预取缓存里取第一屏。 */
    override val prefetchScope: String
        get() = prefetchScopeOf(chapterId)

    private fun prefetchScopeOf(chapter: String) = PagePrefetchCache.scopeKey("picacg", detail.gallery.id, chapter)

    override fun nextChapterPrefetchScope(): String? {
        val next = nextChapterId()?.toString() ?: return null
        return prefetchScopeOf(next)
    }

    override suspend fun isNextChapterLocal(): Boolean = withContext(Dispatchers.IO) {
        val next = nextChapterId()?.toString() ?: return@withContext false
        PicacgDownloads.localDetail(detail.gallery.id, next)?.pages?.isNotEmpty() == true
    }

    /**
     * 预解码下一话第一屏（只第一屏，几张）。
     *
     * 只在下一话**已经下载到本地**时做：在线本的图要从网络拉，停在这屏就抢带宽，
     * 切过去也不一定更快，所以直接返回 0。
     */
    override suspend fun prefetchNextChapterFirstScreen(screenIndexes: List<Int>): Int = withContext(Dispatchers.IO) {
        val next = nextChapterId()?.toString() ?: return@withContext 0
        // localDetail 只读本地 pages.json，不联网；拿不到就是没下载过这一话
        val local = PicacgDownloads.localDetail(detail.gallery.id, next) ?: return@withContext 0
        if (local.pages.isEmpty()) return@withContext 0
        val scope = prefetchScopeOf(next)
        var decoded = 0
        for (index in screenIndexes) {
            if (index !in local.pages.indices) continue
            if (PagePrefetchCache.contains(scope, index)) continue
            val path = PicacgDownloads.localPage(detail.gallery.id, next, index) ?: continue
            val image = runCatching {
                Image.decode(
                    object : PathSource {
                        override val source = path
                        override val type = path.name.substringAfterLast('.', "jpg")
                        override fun close() = Unit
                    },
                )
            }.getOrNull() ?: continue
            if (PagePrefetchCache.put(scope, index, image)) decoded++
        }
        decoded
    }

    private fun url(index: Int) = detail.pages[index].primaryUrl

    override fun getImageExtension(index: Int): String? = detail.pages.getOrNull(index)?.let { PicacgImages.extensionOf(it.primaryUrl) }

    override fun save(index: Int, file: Path): Boolean = runCatching {
        val source = PicacgImages.localDownloaded(detail.gallery.id, chapterId, index)
            ?: PicacgImages.pageFile(detail.gallery.id, chapterId, index, url(index))
        if (!source.exists()) return false
        file.delete()
        source sendTo file
        true
    }.getOrDefault(false)

    override fun onRequest(index: Int, force: Boolean, orgImg: Boolean) {
        if (index !in detail.pages.indices) {
            notifyPageFailed(index, "Invalid page")
            return
        }
        if (force) {
            jobs.remove(index)?.cancel()
            PicacgImages.clearChapter(detail.gallery.id, chapterId)
        }
        if (jobs[index]?.isActive == true) return
        if (jobs.size >= MAX_QUEUED_REQUESTS) return
        val job = scope.launch {
            runCatching {
                PicacgImages.ensure(detail.gallery.id, chapterId, index, detail.pages[index])
            }.onSuccess {
                notifySourceReady(index)
            }.onFailure {
                if (it is CancellationException) return@onFailure
                notifyPageFailed(index, it.displayString())
            }
        }
        jobs[index] = job
        job.invokeOnCompletion { jobs.remove(index, job) }
    }

    override fun prefetchPages(pages: List<Int>, bounds: IntRange) {
        pages.forEach { onRequest(it) }
    }

    override fun cancelAllRequests() {
        val snapshot = jobs.values.toList()
        jobs.clear()
        snapshot.forEach { it.cancel() }
    }

    override fun isRequestInFlight(index: Int): Boolean = jobs[index]?.isActive == true

    override fun openSource(index: Int): ImageSource {
        val url = url(index)
        return object : PathSource {
            override val source = PicacgImages.localDownloaded(detail.gallery.id, chapterId, index)
                ?: PicacgImages.pageFile(detail.gallery.id, chapterId, index, url)
            override val type = PicacgImages.extensionOf(url)
            override fun close() = Unit
        }
    }

    /** 翻页即存，阅读器被系统杀掉也不丢进度；按 (本子, 话) 分开记。 */
    override fun saveReadProgress(index: Int) {
        PicacgHistory.saveProgress(detail.gallery.id, chapterId, index)
        PicacgHistory.record(
            PicacgHistoryEntry(
                id = detail.gallery.id,
                chapter = chapterId,
                title = detail.chapters.firstOrNull { it.id == chapterId }?.title
                    ?: detail.gallery.title,
                pages = detail.pages.size,
                timestamp = System.currentTimeMillis(),
                lastPage = index,
            ),
        )
    }
}

/** 打开阅读器前把这一话的详情（含页表）拉齐。 */
suspend inline fun <T> usePicacgPageLoader(
    id: String,
    chapter: String?,
    startPage: Int,
    noinline onSwitchChapter: (String) -> Unit,
    crossinline block: suspend (PageLoader) -> T,
): T = coroutineScope {
    // 下载过这一话就直接读本地：断网也能翻，也不会因为签名/登录态过期读不了
    val local = PicacgDownloads.localDetail(id, chapter)
    val detail = local ?: run {
        val source = PicacgRepository.source()
        try {
            source.detail(id, chapter)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            // 网络挂了但本地有别的话：拿本地那份（章节表也是本地的），至少能读下过的
            PicacgDownloads.localDetail(id, chapter) ?: throw e
        }
    }
    require(detail.pages.isNotEmpty()) { "哔咔这一话没有可读的页" }
    val actualChapter = chapter ?: detail.chapters.firstOrNull()?.id ?: "1"
    block(PicacgPageLoader(this, detail, actualChapter, startPage, onSwitchChapter))
}
