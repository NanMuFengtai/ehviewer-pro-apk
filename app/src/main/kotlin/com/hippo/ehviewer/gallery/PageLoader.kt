package com.hippo.ehviewer.gallery

import android.os.SystemClock
import androidx.collection.SieveCache
import androidx.collection.mutableIntObjectMapOf
import arrow.fx.coroutines.ExitCase
import arrow.fx.coroutines.bracketCase
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.util.withNonCancellableContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.image.Image
import com.hippo.ehviewer.image.ImageSource
import com.hippo.ehviewer.util.AppLog
import com.hippo.ehviewer.util.FileUtils
import com.hippo.ehviewer.util.NetStats
import com.hippo.ehviewer.util.OSUtils
import com.hippo.ehviewer.util.detectAds
import com.hippo.ehviewer.util.displayString
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import moe.tarsin.coroutines.NamedMutex
import moe.tarsin.coroutines.withLock
import okio.Path

private val progressScope = CoroutineScope(Dispatchers.IO)
private const val TAG = "PageLoader"
private const val PREVIEW_BATCH = 30
private const val MAX_ERROR_PREVIEWS = 24

/** 补页 worker 的扫描间隔：太密会抢预取的带宽，太疏翻页会等。 */
private const val FILL_INTERVAL_MS = 1_200L

/** 每轮最多补几页，避免一次性把并发打满再被图床限流。 */
private const val FILL_BATCH = 4

/** 同时下载的页数上限；补页和预取一起发也不会把图床打爆。 */
private const val DOWNLOAD_SLOTS = 4

/** 每隔多少轮打一次阅读快照（1.2s × 8 ≈ 10 秒）。 */
private const val DIAG_EVERY_TICKS = 8

/**
 * 多久没有任何页面推进就认为「请求集体卡死」。
 *
 * 网络层偶发挂起（服务器握手后不响应），请求既不成功也不失败，协程永远挂着，
 * 下载槽位被占满，后面所有页排队——没有流量、没有报错、界面停在预览图。
 * 这种状态光靠超时救不了（超时本身也可能被引擎忽略），必须有看门狗主动掐掉重来。
 */
private const val STALL_TIMEOUT_MS = 25_000L
internal const val CANCELLED_MESSAGE = "Cancelled"

/**
 * 一次预热铺多少页。
 *
 * 原来铺 600 页：一本书从头到尾的缩略图全抢着下，翻到二十几页时后台还在猛拉第 300 页的缩略图，
 * 把本来就紧张的带宽全吃掉了。改成只铺当前位置附近 90 页，更远的部分靠翻页时的 request() 随走随补。
 */
private const val PREVIEW_WARMUP_LIMIT = 90
private const val MAX_CACHE_SIZE = 512 * 1024 * 1024
private const val MIN_CACHE_SIZE = 256 * 1024 * 1024
private val activeLoaders = WeakHashMap<PageLoader, Unit>()

internal fun trimReaderMemory() {
    val loaders = synchronized(activeLoaders) { activeLoaders.keys.toList() }
    loaders.forEach { it.trimIdleImages() }
}

abstract class PageLoader(val scope: CoroutineScope, val info: GalleryInfo?, startPage: Int, val size: Int, val hasAds: Boolean = false) : AutoCloseable {
    var startPage = startPage.coerceIn(0, size - 1)

    private val jobs = mutableIntObjectMapOf<Job>()
    private val previewJobs = mutableIntObjectMapOf<Job>()

    /**
     * 预览图同时下载的数量。
     *
     * 原来是 12，太贪了：低带宽下（实测 100-200 KB/s 很常见）预览会把带宽吃光，
     * 原图要么等到超时、要么一张要几十秒，用户看到的就是「翻页之后一直停在预览图」。
     * 预览只是垫底，原图才是要看的，所以这里只留 3 路。
     */
    private val previewSemaphore = Semaphore(3)

    @Volatile
    private var previewWarmupStarted = false
    private val mutex = NamedMutex<Int>()
    private val semaphore = Semaphore(4)

    /**
     * 失败页保留的预览图：原图挂了也能看到低清底图，错误提示叠在上面。
     * 成功、重试成功或阅读器关闭时释放。
     */
    private val errorPreviews = LinkedHashMap<Int, Image>()

    private val cache = SieveCache<Int, Image>(
        maxSize = (OSUtils.totalMemory / 8).toInt().coerceIn(MIN_CACHE_SIZE, MAX_CACHE_SIZE),
        sizeOf = { _, v -> v.allocationSize.toInt() },
        onEntryRemoved = { k, o, n, _ -> if (o.unpin()) n ?: notifyPageWait(k) },
    )

    private suspend fun atomicallyDecodeAndUpdate(index: Int) {
        bracketCase(
            { openSource(index) },
            { src ->
                withNonCancellableContext {
                    val decoded = Image.decode(src, hasAds && detectAds(index, size))
                    // 截断的 jpg 会被宽容地解成一张 1x1/空白图，状态变成 Ready、界面一片白，
                    // 用户看不出是坏图；尺寸不可用就按解码失败处理，走错误页
                    require(isDecodedImageUsable(decoded.intrinsicSize.width, decoded.intrinsicSize.height)) {
                        "图片解码失败：${decoded.intrinsicSize.width}x${decoded.intrinsicSize.height}"
                    }
                    notifyPageSucceed(index, decoded)
                }
            },
            { src, case -> if (case !is ExitCase.Completed) src.close() },
        )
    }

    private val lock = ReentrantReadWriteLock()

    val pages = (0 until size).map { Page(it) }

    private val prefetchPageCount = Settings.preloadImage.value
    private var fillWorkerStarted = false

    /**
     * 原图是否曾经成功解码过。
     *
     * 内存缓存被 onTrimMemory 清空时，页会退回 Queued。如果补页 worker 把这些页
     * 当成「还没下过」反复重排，就会一直围着前几页打转（磁盘上其实早就有图了），
     * 用户正在看的新页反而永远排不上。这里记住真正拿到过原图的页。
     */
    private val originalLoaded = AtomicIntegerArray(size)

    /** 每页连续失败次数，用来做退避：失败页不能每轮都占满补页名额。 */
    private val failCount = ConcurrentHashMap<Int, Int>()

    /** 这个时间点之前不再重试这一页（SystemClock.elapsedRealtime）。 */
    private val retryAt = ConcurrentHashMap<Int, Long>()

    /** 下载并发闸门，子类的 onRequest 里用 [withDownloadSlot] 包住真正的网络请求。 */
    private val downloadSemaphore = Semaphore(DOWNLOAD_SLOTS)

    /** 子类下载时套一层，保证同时在飞的页数不超过 [DOWNLOAD_SLOTS]。 */
    protected suspend fun <T> withDownloadSlot(block: suspend () -> T): T = downloadSemaphore.withPermit { block() }

    protected val downloadSlotsFree: Int
        get() = downloadSemaphore.availablePermits

    /**
     * 最近一次「原图真正推进」的时刻（成功/失败/取消都算）。
     *
     * 只认原图：预览图铺开的时候每页都会成功，如果那些也更新这个时间，
     * 原图卡死了看门狗也永远不会醒。
     */
    @Volatile
    private var lastProgressAt = SystemClock.elapsedRealtime()

    /** 子类实现：把所有在飞的下载请求掐掉，看门狗发现集体卡死时用。 */
    protected open fun cancelAllRequests() = Unit

    /**
     * 这一页现在是不是已经有一个请求在飞（下载中或解码中）。
     *
     * 补页必须知道这个：不然每轮都挑出「最该补的那 4 页」，而它们正好都在下载中，
     * 补页调用被去重掉，这一轮等于空转——表现就是并发永远上不去，
     * 一张图 1 秒就能下完，一分钟却只出三四十张。
     */
    protected open fun isRequestInFlight(index: Int): Boolean = false

    /** 基类自己的解码任务是否占着这一页。 */
    protected fun isDecoding(index: Int): Boolean = synchronized(jobs) { jobs[index]?.isActive == true }

    private fun markProgress() {
        lastProgressAt = SystemClock.elapsedRealtime()
    }

    fun restart() {
        lock.write { cache.evictAll() }
        pages.forEach(Page::reset)
    }

    private val prevIndex = AtomicInt(-1)

    init {
        synchronized(activeLoaders) { activeLoaders[this] = Unit }
    }

    internal fun trimIdleImages() = lock.write {
        val current = prevIndex.load()
        val candidates = mutableListOf<Int>()
        cache.forEach { index, image ->
            if (index != current && image.refcnt.load() == 1) candidates += index
        }
        candidates.forEach { cache.remove(it) }
    }

    fun retryPage(index: Int, orgImg: Boolean = false) {
        // 用户手动点重试：清掉退避，立刻发
        failCount.remove(index)
        retryAt.remove(index)
        notifyPageWait(index)
        lock.write { cache.remove(index) }
        onRequest(index, true, orgImg)
    }

    protected abstract fun prefetchPages(pages: List<Int>, bounds: IntRange)

    protected abstract fun onRequest(index: Int, force: Boolean = false, orgImg: Boolean = false)

    fun notifyPageWait(index: Int, expected: Image? = null) {
        pages[index].statusFlow.update { status ->
            // 只在「当前显示的仍是这张图」时才退回等待，避免把已经替换好的原图打回加载圈
            if (expected != null && status is PageStatus.Ready && status.image !== expected) {
                status
            } else {
                PageStatus.Queued
            }
        }
    }

    fun notifyPagePercent(index: Int, percent: Float) {
        pages[index].statusFlow.update { current ->
            when (current) {
                is PageStatus.Loading -> current.apply { progress.update { percent } }
                // 已经有图在显示（预览图或原图）：原图进度只属于后台，
                // 不能把画面打回加载圈，否则预览会被"重新加载一遍"
                is PageStatus.Ready -> current
                else -> PageStatus.Loading(MutableStateFlow(percent))
            }
        }
    }

    fun notifyPageSucceed(index: Int, image: Image, replaceCache: Boolean = true) {
        forgetErrorPreview(index)
        if (!image.isPreview) {
            markProgress()
            originalLoaded.set(index, 1)
            failCount.remove(index)
            retryAt.remove(index)
        }
        if (replaceCache) lock.write { cache[index] = image }
        pages[index].statusFlow.update { current ->
            if (current is PageStatus.Ready && current.image !== image) {
                AppLog.i(
                    TAG,
                    "page ${index + 1} swapped ${current.image.intrinsicSize.width}x${current.image.intrinsicSize.height} -> " +
                        "${image.intrinsicSize.width}x${image.intrinsicSize.height}",
                )
            }
            if (image.hasQrCode) PageStatus.Blocked(image) else PageStatus.Ready(image)
        }
    }

    /** 请求被取消（翻走、换页、退出）不是失败：能显示预览就继续显示，回来再拉原图。 */
    private fun notifyPageCancelled(index: Int) {
        markProgress()
        val preview = lock.read { cache[index] }?.takeIf { it.isPreview }
        pages[index].statusFlow.update { current ->
            when {
                current is PageStatus.Ready && !current.image.isPreview -> current
                preview != null -> PageStatus.Ready(preview)
                else -> PageStatus.Queued
            }
        }
        AppLog.i(TAG, "page ${index + 1} request cancelled, preview=${preview != null}")
    }

    fun notifyPageFailed(index: Int, error: String?) {
        // SpiderQueen 在下载任务被取消时上报的就是这个字符串
        if (error == CANCELLED_MESSAGE) {
            notifyPageCancelled(index)
            return
        }
        // 连续失败要退避：否则一页永远失败的图会每轮都占住补页名额，
        // 后面所有页都被饿死，表现就是「翻到二十几页之后再也不动了」。
        markProgress()
        val failures = failCount.merge(index, 1, Int::plus) ?: 1
        val wait = backoffOf(failures)
        retryAt[index] = SystemClock.elapsedRealtime() + wait
        AppLog.w(TAG, "page ${index + 1} failed $failures 次: ${error ?: "unknown"}，${wait}ms 后重试")
        // 失败时把预览图留下来当底图（钉住引用，缓存移除后仍可用），错误提示叠在上面
        val preview = lock.read { cache[index] }?.takeIf { it.isPreview }
        if (preview != null && preview.pin()) {
            rememberErrorPreview(index, preview)
        }
        // 缓存里的预览图要清掉：否则下次 request() 会把它当成"已加载"贴回去，状态从 Error 变回 Ready
        lock.write { cache.remove(index) }
        pages[index].statusFlow.update { PageStatus.Error(error) }
    }

    /** 失败页可以拿来当底图的预览图；没有就是 null。 */
    fun errorPreview(index: Int): Image? = lock.read { errorPreviews[index] }

    private fun rememberErrorPreview(index: Int, preview: Image) = lock.write {
        errorPreviews.remove(index)?.unpin()
        errorPreviews[index] = preview
        while (errorPreviews.size > MAX_ERROR_PREVIEWS) {
            val eldest = errorPreviews.keys.first()
            errorPreviews.remove(eldest)?.unpin()
        }
    }

    private fun forgetErrorPreview(index: Int) {
        lock.write { errorPreviews.remove(index)?.unpin() }
    }

    override fun close() {
        synchronized(activeLoaders) { activeLoaders.remove(this) }
        lock.write {
            errorPreviews.values.forEach { it.unpin() }
            errorPreviews.clear()
            cache.evictAll()
        }
        saveProgress()
    }

    /**
     * 记录阅读进度。
     *
     * E 站的书写进 Room 的 progress 表；nhentai 没有 Room 记录，靠 [saveReadProgress] 回写自己的历史。
     */
    fun saveProgress() {
        val page = startPage.coerceIn(0, size - 1)
        info?.run {
            progressScope.launch {
                EhDB.putReadProgress(site, gid, page)
            }
        }
        saveReadProgress(page)
    }

    /** 子类覆盖：把「看到第几页」存到自己的地方。 */
    protected open fun saveReadProgress(index: Int) = Unit

    /**
     * 用不随阅读器取消的 IO scope 写进度。
     *
     * 阅读器关闭时 `coroutineScope` 会结束，子类若用 `scope.launch` 写库，退出那一次会被取消；
     * 这个 scope 是进程级的，专门给「落盘」用。
     */
    protected fun launchProgressWrite(block: suspend () -> Unit) {
        progressScope.launch { block() }
    }

    /**
     * 是否每翻一页就落一次进度。
     *
     * E 站写 Room，退出时存一次就够；nhentai 用 JSON，翻页即存，
     * 这样即使阅读器被系统杀掉、或者返回时没走到 onDispose，详情页也拿得到页码。
     */
    open val autoSaveProgress: Boolean get() = false

    /**
     * 这个源默认就是条漫（竖长图、按宽度铺满、上下连续滚动）。
     *
     * 阅读器的阅读模式是「跟随设置」时，用这个值决定默认排版；
     * 禁漫的韩漫页图是 720x3008 这种超长条，塞进左右翻页会被压成一屏，所以它返回 true。
     */
    open val defaultWebtoon: Boolean get() = false

    /** 多话本的一话（目前只有禁漫的多话本会填）。 */
    data class ChapterEntry(val id: Long, val title: String, val sort: Int)

    /** 这个本子的全部章节；空列表表示不支持章节切换（E 站、nhentai、单话本）。 */
    open val chapters: List<ChapterEntry> get() = emptyList()

    /** 当前正在读的是第几话（[chapters] 的下标），-1 表示不知道。 */
    open val currentChapterIndex: Int get() = -1

    /** 切到指定章节（由实现方负责跳转）。 */
    open fun switchChapter(chapterId: Long) = Unit

    val hasPreviousChapter: Boolean get() = currentChapterIndex > 0
    val hasNextChapter: Boolean get() = currentChapterIndex >= 0 && currentChapterIndex < chapters.lastIndex

    fun previousChapterId(): Long? = chapters.getOrNull(currentChapterIndex - 1)?.id
    fun nextChapterId(): Long? = chapters.getOrNull(currentChapterIndex + 1)?.id

    abstract val title: String

    protected abstract fun getImageExtension(index: Int): String?

    fun getImageFilename(index: Int): String? = getImageExtension(index)?.let {
        FileUtils.sanitizeFilename("$title - ${index + 1}.${it.lowercase()}")
    }

    /**
     * 这个加载器能不能吃上一话预取好的图；null = 不支持（E 站/nhentai/单话本）。
     * 见 [PagePrefetchCache]。
     */
    open val prefetchScope: String? get() = null

    fun request(index: Int) {
        // 上一话停在末屏时可能已经把这一话第一屏解好了：直接命中，省掉磁盘读 + 解码，
        // 切话后的第一帧就是图。所有权从预取缓存转到本 loader 的页缓存（那边 evict 时 unpin）。
        prefetchScope?.let { scope ->
            PagePrefetchCache.take(scope, index)?.let { image ->
                AppLog.i(TAG, "page ${index + 1} hit next-chapter prefetch")
                notifyPageSucceed(index, image)
                return
            }
        }
        val prefetchRange = if (index >= prevIndex.load()) {
            index + 1..(index + prefetchPageCount).coerceAtMost(size - 1)
        } else {
            index - 1 downTo (index - prefetchPageCount).coerceAtLeast(0)
        }
        prevIndex.store(index)
        val image = lock.read { cache[index] }
        if (image != null) {
            notifyPageSucceed(index, image, false)
            // 缓存里只有预览图：原图还没拉过（或者还没回来），继续把原图请求发出去
            if (image.isPreview) {
                AppLog.i(TAG, "page ${index + 1} only preview cached, request original")
                onRequest(index)
            }
        } else {
            notifyPageWait(index)
            // 先贴一张低清预览，原图在后台继续拉
            requestPreview(index)
            onRequest(index)
        }

        // Prefetch to disk
        val pagesAbsent = prefetchRange.filter { pages[it].needsOriginal }
        val start = if (prefetchRange.step > 0) prefetchRange.first else prefetchRange.last
        val end = if (prefetchRange.step > 0) prefetchRange.last else prefetchRange.first
        prefetchPages(pagesAbsent, start - 5..end + 5)
        // 预取页也顺手把预览图拉下来，翻页时就立刻有东西看
        pagesAbsent.take(2).forEach(::requestPreview)
    }

    /** 还差原图吗：没有图、报错、或者现在只有一张预览图。 */
    private val Page.needsOriginal: Boolean
        get() = when (val current = status) {
            // 从没成功过的才归补页管。曾经出过原图、只是被内存清理打回 Queued 的页，
            // 交给翻页时的 request() 重建，否则补页会永远围着前面几十页打转。
            PageStatus.Queued -> originalLoaded.get(index) == 0
            is PageStatus.Error -> true
            is PageStatus.Ready -> current.image.isPreview
            else -> false
        }

    /** 低清预览图：先给一张能看的，原图到了会自动替换。返回 null 表示这页没有预览。 */
    protected open suspend fun loadPreview(index: Int): Image? = null

    /**
     * 一进阅读器就把预览图铺开：先同时拉 30 页，拉完接着下一批 30 页，
     * 直到全书（或上限）或者退出阅读器。
     *
     * 预览图只有几百 KB 甚至几十 KB，比原图快一个量级；铺开之后随便翻到哪一页都有东西看，
     * 不用再盯着转圈等原图。真正要看的页仍然优先进 [request]，原图下载不受影响。
     */
    fun startPreviewWarmup(startPage: Int = this.startPage) {
        if (!Settings.readerPreviewFirst.value) return
        if (previewWarmupStarted) return
        previewWarmupStarted = true
        scope.launch {
            // 当前页优先：先把正在看的这页预览铺上，再批量预热后面的页
            val first = startPage.coerceIn(0, (size - 1).coerceAtLeast(0))
            requestPreview(first)
            previewJobs[first]?.join()
            var from = first
            val limit = (from + PREVIEW_WARMUP_LIMIT).coerceAtMost(size)
            while (from < limit) {
                val end = (from + PREVIEW_BATCH).coerceAtMost(limit)
                val jobs = (from until end).map { index ->
                    requestPreview(index)
                    previewJobs[index]
                }
                jobs.forEach { it?.join() }
                AppLog.i(TAG, "preview warmed ${from + 1}-$end/$size")
                from = end
            }
        }
    }

    /**
     * 后台补页：每 1.2 秒扫一遍还有哪些页缺原图，挑最该补的几页发请求。
     *
     * 原来的预取只由 [request] 触发，而 [request] 又只在页面首次进入组合时调用一次，
     * 预取窗口只有 [prefetchPageCount] 页（默认 5）。滚动过程中一旦某几页没触发到、
     * 或者请求在窗口内失败后没人再喊，就会出现「下十几页之后彻底没流量」。
     *
     * 这个 worker 独立于预取窗口，盯着整本书补。三条规则缺一不可：
     * 1. 按离当前阅读位置的远近排序——用户翻到第 30 页，最该补的是 31、32；
     * 2. 失败页指数退避——一页永远失败的图不能每轮都占住名额把后面的页饿死；
     * 3. 记住已经成功过的页——内存缓存被系统清掉回退 Queued 的页不算「缺原图」，
     *    否则补页会永远围着前面几十页重解码，新页一动不动。
     */
    fun startFillWorker() {
        if (fillWorkerStarted) return
        fillWorkerStarted = true
        scope.launch {
            var tick = 0
            while (true) {
                delay(FILL_INTERVAL_MS)
                // 一轮出问题不能把整个 worker 打死，更不能把 scope 带崩
                runCatching { fillOnce(++tick) }.onFailure { error ->
                    if (error is CancellationException) throw error
                    AppLog.w(TAG, "fill worker 本轮异常", error)
                }
            }
        }
    }

    private fun fillOnce(tick: Int) {
        if (tick % DIAG_EVERY_TICKS == 0) logReaderSnapshot()
        val now = SystemClock.elapsedRealtime()
        val anchor = currentAnchor()

        // 扫一遍整本书：哪些还缺原图、其中哪些已经在飞
        var waiting = 0
        var inFlight = 0
        val candidates = ArrayList<Int>()
        pages.forEach { page ->
            if (!page.needsOriginal) return@forEach
            waiting++
            if (isRequestInFlight(page.index)) {
                inFlight++
            } else if ((retryAt[page.index] ?: 0L) <= now) {
                candidates += page.index
            }
        }

        // 看门狗：还有页要补，却连续很久没有任何推进，说明请求集体挂住了
        if (waiting > 0) {
            val idle = now - lastProgressAt
            if (idle >= STALL_TIMEOUT_MS) {
                if (inFlight > 0) {
                    AppLog.w(TAG, "补页卡死：${idle}ms 无进展，待补 $waiting，在飞 $inFlight，掐掉全部请求重来")
                    cancelAllRequests()
                } else {
                    AppLog.w(TAG, "补页停滞：${idle}ms 无进展，待补 $waiting，但没有任何请求在飞")
                }
                markProgress()
            }
        }

        if (candidates.isEmpty()) return
        candidates.sortBy { fillPriority(it, anchor) }
        val pending = candidates.take(FILL_BATCH)
        AppLog.i(
            TAG,
            "fill worker: ${pending.joinToString(",") { "${it + 1}" }}" +
                "（锚点 ${anchor + 1}，待补 $waiting，在飞 $inFlight）",
        )
        pending.forEach(::onRequest)
    }

    /** 排序键：当前页之后由近及远；之前的页权重放大，只在名额富余时才补。 */
    private fun fillPriority(index: Int, anchor: Int): Int = if (index >= anchor) index - anchor else (anchor - index) * 4 + 10_000

    private fun currentAnchor(): Int {
        val prev = prevIndex.load()
        val base = if (prev >= 0) prev else startPage
        return base.coerceIn(0, (size - 1).coerceAtLeast(0))
    }

    /**
     * 阅读快照：每 10 秒往日志写一行。
     *
     * 一看就知道卡在哪：`仅预览` 一直不降 = 原图没回来；`失败` 在涨 = 图床在踢；
     * `排队` 不降而流量不动 = worker 没把请求发出去。
     */
    private fun logReaderSnapshot() {
        var loaded = 0
        var previewOnly = 0
        var errors = 0
        var queued = 0
        var loading = 0
        pages.forEach { page ->
            if (originalLoaded.get(page.index) == 1) loaded++
            when (val status = page.status) {
                is PageStatus.Ready -> if (status.image.isPreview) previewOnly++
                is PageStatus.Error -> errors++
                PageStatus.Queued -> queued++
                is PageStatus.Loading -> loading++
                is PageStatus.Blocked -> Unit
            }
        }
        AppLog.i(
            TAG,
            "reader tick: 当前 ${currentAnchor() + 1}/$size，已出原图 $loaded，仅预览 $previewOnly，" +
                "失败 $errors，排队 $queued，加载中 $loading，槽位 ${downloadSemaphore.availablePermits}/$DOWNLOAD_SLOTS，" +
                "${NetStats.briefLine()}",
        )
    }

    private fun backoffOf(failures: Int): Long = when {
        failures <= 1 -> 1_500L
        failures == 2 -> 3_000L
        failures == 3 -> 6_000L
        failures == 4 -> 15_000L
        else -> 60_000L
    }

    private fun requestPreview(index: Int) {
        if (!Settings.readerPreviewFirst.value) return
        if (lock.read { cache[index] } != null) return
        // 原图已经报错了就别再贴预览图盖住重试按钮
        if (pages[index].status is PageStatus.Error) return
        if (synchronized(previewJobs) { previewJobs[index]?.isActive } == true) return
        val fetch: suspend () -> Unit = {
            val preview = runCatching { loadPreview(index) }
                .onFailure { if (it !is CancellationException) AppLog.w(TAG, "page ${index + 1} preview failed", it) }
                .getOrNull()
            if (preview != null) {
                val current = pages[index].status
                // 原图已经就绪/报错（或者正在替换）时不要用预览覆盖它
                if (lock.read { cache[index] } == null &&
                    current !is PageStatus.Ready &&
                    current !is PageStatus.Blocked &&
                    current !is PageStatus.Error
                ) {
                    AppLog.i(TAG, "page ${index + 1} preview shown (${preview.intrinsicSize.width}x${preview.intrinsicSize.height})")
                    notifyPageSucceed(index, preview)
                } else {
                    preview.unpin()
                }
            }
        }
        val job = scope.launch {
            // 当前正在看的那页不排队：否则首屏要等预热队列里其他页的预览
            if (index == prevIndex.load()) {
                fetch()
            } else {
                previewSemaphore.withPermit { fetch() }
            }
        }
        synchronized(previewJobs) { previewJobs[index] = job }
        job.invokeOnCompletion {
            synchronized(previewJobs) { if (previewJobs[index] === job) previewJobs.remove(index) }
        }
    }

    fun cancelRequest(index: Int) = synchronized(jobs) { jobs[index]?.cancel() }

    /** 自动保存进度时用不到外部刷新；只给按页懒加载、能重新请求的源打开。 */
    open val supportsManualRefresh: Boolean get() = false

    /**
     * 手动刷新：把 [center] 前后 [radius] 页里还没出原图的重新请求一遍。
     *
     * 已经是原图的页一律跳过——用户要的是「把没下好的补上」，不是把看过的重下一遍。
     * 只有预览图的页不改显示状态，预览继续留在屏幕上，原图在后台替换，不会闪回转圈。
     *
     * @return 实际发出刷新的页数
     */
    fun refreshAround(center: Int, radius: Int): Int {
        val from = (center - radius).coerceAtLeast(0)
        val to = (center + radius).coerceAtMost(size - 1)
        if (from > to) return 0
        var count = 0
        for (index in from..to) {
            val status = pages[index].status
            if (status is PageStatus.Ready && !status.image.isPreview) continue
            count++
            if (status is PageStatus.Ready) {
                // 只有预览图：不动状态，预览继续显示，原图后台换
                onRequest(index, force = true, orgImg = true)
            } else {
                retryPage(index, orgImg = true)
            }
        }
        AppLog.i(TAG, "手动刷新第 ${center + 1} 页前后 $radius 页：实际刷新 $count 页")
        return count
    }

    abstract fun save(index: Int, file: Path): Boolean

    fun notifySourceReady(index: Int) = synchronized(jobs) {
        if (jobs[index]?.isActive != true) {
            val job = scope.launch {
                try {
                    mutex.withLock(index) {
                        semaphore.withPermit {
                            atomicallyDecodeAndUpdate(index)
                        }
                    }
                } catch (e: Throwable) {
                    if (e is CancellationException) {
                        notifyPageFailed(index, CANCELLED_MESSAGE)
                        throw e
                    } else {
                        notifyPageFailed(index, e.displayString())
                    }
                }
            }
            jobs[index] = job
            // 结束就清槽位：卡在表里的 job 会让这页之后所有 notifySourceReady 被 isActive 吞掉，
            // 表现是「图已经下到磁盘了，界面永远停在预览图」
            job.invokeOnCompletion {
                synchronized(jobs) { if (jobs[index] === job) jobs.remove(index) }
            }
        }
    }

    abstract fun openSource(index: Int): ImageSource
}

/**
 * 解出来的图能不能用。
 *
 * 0 或 1 像素的图不可能是正片：`BitmapFactory` 对截断的 jpg 会「成功」返回一张空白小图，
 * 阅读器把它当 Ready 画出来就是一片白，没有任何错误提示（2026-12-08 异常路径审计）。
 */
internal fun isDecodedImageUsable(width: Int, height: Int): Boolean = width > 1 && height > 1
