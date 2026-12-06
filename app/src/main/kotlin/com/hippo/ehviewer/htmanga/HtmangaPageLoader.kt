package com.hippo.ehviewer.htmanga

import com.ehviewer.core.files.delete
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.sendTo
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.source.SourceId
import com.hippo.ehviewer.download.source.toDetail
import com.hippo.ehviewer.gallery.PageLoader
import com.hippo.ehviewer.image.ImageSource
import com.hippo.ehviewer.image.PathSource
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import okio.Path

/** 在飞 + 排队上限，HTML 站点更怕打太多并发。 */
private const val MAX_QUEUED_REQUESTS = 8

/**
 * 绅士漫画的阅读器页加载器。
 *
 * 详情里已经带着整本图片表（带 verify 签名），这里只负责下载到本地。
 * 签名过期（403/410）或图片挂了就重新拉一次 detail，用新签名重试一次。
 */
class HtmangaPageLoader(
    scope: CoroutineScope,
    initial: SourceGalleryDetail,
    startPage: Int,
) : PageLoader(scope, null, startPage, initial.pages.size) {

    private var detail: SourceGalleryDetail = initial
    private val jobs = ConcurrentHashMap<Int, Job>()

    private val galleryId: String get() = detail.gallery.id

    override val title: String
        get() = detail.gallery.title.ifBlank { "wnacg #${detail.gallery.id}" }

    override val autoSaveProgress: Boolean get() = false

    override val supportsManualRefresh: Boolean get() = true

    override fun getImageExtension(index: Int): String? = detail.pages.getOrNull(index)?.let { HtmangaImages.extensionOf(it.primaryUrl) }

    override fun save(index: Int, file: Path): Boolean = runCatching {
        val image = detail.pages.getOrNull(index) ?: return false
        val source = HtmangaImages.resolvePage(galleryId, index, image.primaryUrl)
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
            HtmangaImages.pageFile(galleryId, index, detail.pages[index].primaryUrl).delete()
        }
        if (jobs[index]?.isActive == true) return
        if (jobs.size >= MAX_QUEUED_REQUESTS) return
        val job = scope.launch {
            try {
                HtmangaImages.ensure(galleryId, index, detail.pages[index])
                notifySourceReady(index)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 多半是 verify 签名过期：重新拉详情拿新 URL 再试一次
                val retried = runCatching {
                    val fresh = HtmangaRepository.detail(galleryId)
                    if (index < fresh.pages.size) {
                        detail = fresh
                        HtmangaImages.ensure(galleryId, index, fresh.pages[index])
                    } else {
                        null
                    }
                }.getOrNull()
                if (retried != null) {
                    notifySourceReady(index)
                } else {
                    notifyPageFailed(index, htmangaErrorText(e))
                }
            }
        }
        jobs[index] = job
        job.invokeOnCompletion { jobs.remove(index, job) }
    }

    override fun prefetchPages(pages: List<Int>, bounds: IntRange) {
        pages.forEach { onRequest(it) }
    }

    override fun isRequestInFlight(index: Int): Boolean = jobs[index]?.isActive == true || isDecoding(index)

    override fun cancelAllRequests() {
        val snapshot = jobs.values.toList()
        jobs.clear()
        snapshot.forEach { it.cancel() }
    }

    override fun openSource(index: Int): ImageSource = object : PathSource {
        private val image = detail.pages.getOrNull(index) ?: error("No page $index")
        override val source: Path = HtmangaImages.resolvePage(galleryId, index, image.primaryUrl)
        override val type: String = HtmangaImages.extensionOf(image.primaryUrl)
        override fun close() = Unit
    }
}

/** 打开阅读器前把详情（含整本图片表）拉齐。 */
suspend inline fun <T> useHtmangaPageLoader(
    id: String,
    startPage: Int,
    crossinline block: suspend (PageLoader) -> T,
): T = coroutineScope {
    // 预热下载目录：之后 openSource 要同步判断这页是不是已经下载过
    HtmangaDownloads.warm(id)
    // 下载过的书优先用下载目录里的页表：断网也能进阅读器（签名过期也无所谓，文件都在本地）
    val detail = HtmangaDownloads.manifest(id)?.toDetail(SourceId.HTMANGA)
        ?: HtmangaRepository.detail(id)
    require(detail.pages.isNotEmpty()) { "wnacg 这本没有可读的页" }
    block(HtmangaPageLoader(this, detail, startPage))
}
