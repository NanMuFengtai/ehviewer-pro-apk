package com.hippo.ehviewer.ios.ui

import androidx.compose.ui.graphics.ImageBitmap
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.compose.asComposeImageBitmap
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import com.hippo.ehviewer.ios.download.DownloadStore
import com.hippo.ehviewer.ios.net.IosLog
import com.hippo.ehviewer.ios.source.Site
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * 下一话首屏预取（iOS 侧的执行部分）。
 *
 * 判据在 core 的 [com.ehviewer.core.reader.decideNextChapterPrefetch]（和 Android 同口径：
 * 末屏 + 多话 + 下一话整话在本地 + 横向 + 没预取过），这里只做两件事：
 *
 * 1. 把下一话第一屏的本地文件**读进来并解码成 `ImageBitmap`**，停在这个进程里；
 * 2. 切话后 `LocalPageImage` 按路径 `take()` 走这张已解码的图，省掉读盘 + 解码。
 *
 * 为什么 iOS 要自己存一张解码好的图、而不是像 Android 那样只缓存字节：iOS 的阅读页是
 * `AsyncImage(model = ByteArray)`，Coil 对 ByteArray 没有稳定的内存缓存键，每次重组都会
 * 重新解码。缓存解码结果才是真的省时间，代价是第一屏 1–2 张图的内存，退出/翻走就放掉。
 *
 * 只在主线程用：Compose 的组合、`LaunchedEffect`、点击都在主线程，没有并发写。
 */
object NextChapterPrefetch {
    private val images = mutableMapOf<String, ImageBitmap>()

    /** 缓存里装的是第几话（0 基）；-1 表示空。 */
    private var chapter: Int = -1

    private var inFlight: Int = -1

    /**
     * 只为「解码一张已经拿在手里的字节」用的 loader。
     *
     * 不复用 App 的 singleton loader：那一份带着跨淡入和内存缓存，预取只需要解码，
     * 而且我们的缓存键是文件路径，Coil 那边按 ByteArray 也没法命中，复用它只会多占一份缓存。
     */
    private val decodeLoader: ImageLoader by lazy {
        ImageLoader.Builder(PlatformContext.INSTANCE)
            .memoryCache(null)
            .diskCache(null)
            .build()
    }

    /** 这一话的首屏是不是已经在缓存里（判据里「已经预取过」用它）。 */
    fun isReadyFor(chapterIndex: Int): Boolean = chapter == chapterIndex && images.isNotEmpty()

    /** 取出并移除一张预取好的图；没有就返回 null（回到正常的读盘 + 解码）。 */
    fun take(path: String): ImageBitmap? {
        val bitmap = images.remove(path) ?: return null
        if (images.isEmpty()) chapter = -1
        IosLog.append("[prefetch] hit ${path.substringAfterLast('/')}")
        return bitmap
    }

    /** 放掉缓存。[reason] 只进日志，用来在证据里看清是哪种取消。 */
    fun clear(reason: String) {
        if (images.isEmpty() && chapter == -1) return
        val was = chapter
        val size = images.size
        images.clear()
        chapter = -1
        inFlight = -1
        IosLog.append("[prefetch] clear reason=$reason chapter=${was + 1} pages=$size")
    }

    /**
     * 预取某一话的第一屏。
     *
     * [pageIndices] 是这一话第一屏的逻辑页（单页 `[0]`；双页不封面独占 `[0, 1]`），
     * 由阅读器按 `TwoPagePager.pagesAt(0)` 算出来传进来——分屏规则只认 core 那份。
     */
    suspend fun prefetch(
        site: Site,
        galleryKey: String,
        chapterIndex: Int,
        pageIndices: List<Int>,
    ) {
        val paths = runCatching { DownloadStore.chapterLocalPages(site, galleryKey, chapterIndex) }
            .getOrNull()
        if (paths == null) {
            IosLog.append("[prefetch] skip chapter=${chapterIndex + 1} reason=${PrefetchSkipLabel.ONLINE}")
            return
        }
        val wanted = pageIndices.mapNotNull { paths.getOrNull(it) }
        if (wanted.isEmpty()) {
            IosLog.append("[prefetch] skip chapter=${chapterIndex + 1} reason=${PrefetchSkipLabel.NO_PAGES}")
            return
        }

        // 换了一话或者上次没取全：先把旧的放掉，别让缓存里混着两话的图
        if (chapter != chapterIndex) clear("换一话")
        inFlight = chapterIndex
        val started = TimeSource.Monotonic.markNow()
        IosLog.append("[prefetch] start chapter=${chapterIndex + 1} pages=${wanted.size}")
        var done = 0
        try {
            val loader = decodeLoader
            for (path in wanted) {
                val bytes = runCatching {
                    FileSystem.SYSTEM.read(path.toPath()) { readByteArray() }
                }.getOrNull()
                if (bytes == null) {
                    IosLog.append("[prefetch] read failed ${path.substringAfterLast('/')}")
                    continue
                }
                val request = ImageRequest.Builder(PlatformContext.INSTANCE).data(bytes).build()
                val result = loader.execute(request)
                val image = (result as? SuccessResult)?.image
                if (image == null) {
                    IosLog.append("[prefetch] decode failed ${path.substringAfterLast('/')}")
                    continue
                }
                images[path] = image.toBitmap().asComposeImageBitmap()
                done++
            }
        } catch (e: CancellationException) {
            // 碰屏 / 翻走 / 退出阅读器：已经解码好的那些也一起放掉，别在后台占内存
            clear("预取被取消")
            throw e
        } finally {
            if (inFlight == chapterIndex) inFlight = -1
        }
        chapter = chapterIndex
        IosLog.append(
            "[prefetch] ready chapter=${chapterIndex + 1} pages=$done/${wanted.size} " +
                "cost=${started.elapsedNow().inWholeMilliseconds}ms",
        )
    }

    private object PrefetchSkipLabel {
        const val ONLINE = "在线本"
        const val NO_PAGES = "没有可取的页"
    }
}

/**
 * 切话后首屏就绪耗时的观测点。
 *
 * 判据照 Android 那套：**从切话到首屏能画出来**的耗时，而不是「切话后 N ms 截图是不是纯色」
 * （那个时刻量的是转场动画，量不出解码）。
 *
 * - `page N composed +Xms`：这一页进入组合（相当于 Android 的 `Queued`）；
 * - `page N ready +Xms`：这一页的图能画了——预取命中时是取缓存的那一刻，
 *   没预取时是 Coil 解码完成（`onSuccess`）。
 */
object ReaderPerf {
    private var mark: TimeMark? = null
    private var currentChapter: Int = -1
    private var composed = mutableSetOf<Int>()
    private var ready = mutableSetOf<Int>()

    /** 阅读器每次组合都调；章节变了才重新起跑。 */
    fun ensureChapter(chapterIndex: Int) {
        if (mark != null && currentChapter == chapterIndex) return
        currentChapter = chapterIndex
        composed = mutableSetOf()
        ready = mutableSetOf()
        mark = TimeSource.Monotonic.markNow()
        IosLog.append("[perf] switch -> chapter=${chapterIndex + 1}")
    }

    fun pageComposed(index: Int) {
        val mark = mark ?: return
        if (!composed.add(index)) return
        IosLog.append("[perf] page $index composed +${mark.elapsedNow().inWholeMilliseconds}ms")
    }

    fun pageReady(index: Int, prefetched: Boolean) {
        val mark = mark ?: return
        if (!ready.add(index)) return
        IosLog.append(
            "[perf] page $index ready +${mark.elapsedNow().inWholeMilliseconds}ms prefetch=$prefetched",
        )
    }
}
