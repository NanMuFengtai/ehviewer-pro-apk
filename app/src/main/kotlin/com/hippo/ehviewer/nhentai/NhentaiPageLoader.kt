package com.hippo.ehviewer.nhentai

import com.ehviewer.core.files.delete
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.sendTo
import com.hippo.ehviewer.gallery.PageLoader
import com.hippo.ehviewer.image.Image
import com.hippo.ehviewer.image.ImageSource
import com.hippo.ehviewer.image.PathSource
import com.hippo.ehviewer.util.displayString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import okio.Path

/** 在飞 + 排队的请求上限，防止网络卡死时无限堆积协程。 */
private const val MAX_QUEUED_REQUESTS = 12

/**
 * nhentai 的阅读器页加载器。
 *
 * 复用 E 站的 [PageLoader]：内存缓存、前后预取、解码、翻页手势全都一样，
 * 只有"从哪弄到这一页的字节"不同 —— 已下载的读本地文件，没下载的按详情给的路径下载。
 */
class NhentaiPageLoader(
    scope: CoroutineScope,
    val detail: NhentaiApi.Detail,
    startPage: Int,
) : PageLoader(scope, null, startPage, detail.pages.size) {

    private val jobs = java.util.concurrent.ConcurrentHashMap<Int, Job>()

    override val title: String = detail.displayTitle.ifBlank { "nhentai #${detail.id}" }

    private fun pathOf(index: Int) = detail.pages[index].path

    private fun extension(index: Int) = NhentaiImages.extensionOf(pathOf(index))

    /** 已下载优先，其次阅读缓存。 */
    private fun sourceOf(index: Int): Path =
        NhentaiDownloads.localPage(detail.id, index, pathOf(index))
            ?: NhentaiImages.file(detail.id, index, extension(index))

    override fun getImageExtension(index: Int): String? =
        detail.pages.getOrNull(index)?.let { extension(index) }

    override fun save(index: Int, file: Path): Boolean = runCatching {
        val source = sourceOf(index)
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
            NhentaiImages.file(detail.id, index, extension(index)).delete()
        }
        if (jobs[index]?.isActive == true) return
        // 排队上限：网络卡死的时候不能无限堆协程，否则内存和线程表都会被占爆。
        // 超出的交给下一轮补页（那时看门狗应该已经把槽位解开了）。
        if (jobs.size >= MAX_QUEUED_REQUESTS) return
        val job = scope.launch {
            runCatching {
                // 并发闸门：补页和预取同时发也不会一次几十个请求糊到图床上
                withDownloadSlot { NhentaiImages.ensure(detail.id, index, pathOf(index)) }
            }.onSuccess {
                notifySourceReady(index)
            }.onFailure {
                if (it is CancellationException) return@onFailure
                notifyPageFailed(index, it.displayString())
            }
        }
        jobs[index] = job
        // 结束后把槽位清掉，否则 isActive 判断会把后续重试全部吞掉
        job.invokeOnCompletion { jobs.remove(index, job) }
    }

    override fun prefetchPages(pages: List<Int>, bounds: IntRange) {
        pages.forEach { onRequest(it) }
    }

    /**
     * 这一页是不是已经有一个请求在飞（下载中或解码中）。
     *
     * 补页按这个跳过在飞的页，才能每轮都挑到真正空闲的页把并发填满；
     * 否则会反复挑中正在下载的那几页、被去重掉，并发永远只有一路。
     */
    override fun isRequestInFlight(index: Int): Boolean =
        jobs[index]?.isActive == true || isDecoding(index)

    /**
     * 看门狗回调：把所有在飞的下载掐掉。
     *
     * 网络请求挂死时（服务器握手后不返回响应头），协程会永远停在等待里，
     * 占着下载槽位不放。取消能让槽位立刻恢复，下一次补页重新发。
     */
    override fun cancelAllRequests() {
        val snapshot = jobs.values.toList()
        jobs.clear()
        snapshot.forEach { it.cancel() }
    }

    override fun openSource(index: Int): ImageSource = object : PathSource {
        override val source = sourceOf(index)
        override val type = extension(index)
        override fun close() = Unit
    }

    override val autoSaveProgress: Boolean get() = true

    /** nhentai 按页懒加载，可以随时把没下好的页重新请求一遍。 */
    override val supportsManualRefresh: Boolean get() = true

    override fun saveReadProgress(index: Int) {
        NhentaiHistory.saveProgress(detail, index)
    }

    /**
     * 先垫一张缩略图。
     *
     * nhentai 的详情里每页都带 `thumbnail`，比原图小一个数量级，走图床通常几百毫秒就能拿到。
     * 已经下载到本地的页（离线可读）直接返回 null —— 原图本来就在磁盘上，不需要垫图。
     */
    override suspend fun loadPreview(index: Int): Image? {
        val page = detail.pages.getOrNull(index) ?: return null
        if (page.thumbnail.isBlank()) return null
        if (NhentaiDownloads.localPage(detail.id, index, page.path) != null) return null
        val cached = NhentaiImages.file(detail.id, index, extension(index))
        if (cached.exists()) return null
        val path = NhentaiImages.ensureThumb(detail.id, index, page.thumbnail) ?: return null
        return runCatching {
            Image.decode(
                object : PathSource {
                    override val source = path
                    override val type = NhentaiImages.extensionOf(page.thumbnail)
                    override fun close() = Unit
                },
                // 这必须是 true：缩略图只是垫底用的低清图，标成原图的话
                // 补页会认为这页不缺原图、手动刷新也会跳过，永远出不来高清
                isPreview = true,
            )
        }.getOrNull()
    }
}

/**
 * 拿详情交给 [NhentaiPageLoader]。
 *
 * 顺序：已下载（离线也能读）→ 内存缓存 → 打接口。阅读器打开时不再重复请求详情。
 */
suspend inline fun <T> useNhentaiPageLoader(
    id: Long,
    startPage: Int,
    crossinline block: suspend (PageLoader) -> T,
): T = coroutineScope {
    val detail = NhentaiDownloads.completedDetail(id)?.takeIf { it.pages.isNotEmpty() }
        ?: NhentaiDetailCache.get(id)
        ?: NhentaiApi.detail(id).also { NhentaiDetailCache.put(it) }
    require(detail.pages.isNotEmpty()) { "Gallery has no pages" }
    // 直接从下载页/历史进阅读器时，详情页可能还没记过历史，这里先补一条，进度才有地方落
    NhentaiHistory.record(detail)
    block(NhentaiPageLoader(this, detail, startPage))
}
