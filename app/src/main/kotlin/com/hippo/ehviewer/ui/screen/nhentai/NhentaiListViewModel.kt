package com.hippo.ehviewer.ui.screen.nhentai

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hippo.ehviewer.nhentai.NhentaiApi
import com.hippo.ehviewer.nhentai.NhentaiCdn
import com.hippo.ehviewer.nhentai.NhentaiDateIndex
import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.tarsin.coroutines.runSuspendCatching

private const val TAG = "NhentaiList"

/** 带时间筛选时一次最多自动往后跳几页空结果（每页 25 条）。 */
private const val MAX_SKIP_PAGES = 10

/**
 * nhentai 列表页的状态。
 *
 * 放在 ViewModel 里，作用域是导航返回栈里的这条记录：点进本子再返回时
 * 列表不会被重建，既不会重新请求第一页，滚动位置也还在原处。
 */
class NhentaiListViewModel(val args: NhentaiListArgs) : ViewModel() {

    var items by mutableStateOf<List<NhentaiApi.GalleryItem>>(emptyList())
        private set

    var activeQuery by mutableStateOf("")
        private set

    var loading by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    var hasMore by mutableStateOf(true)
        private set

    /** 第一页是否已经请求过（成功或失败都算），避免返回时重复请求。 */
    var loadedOnce by mutableStateOf(false)
        private set

    /** 时间段筛选的起点（秒级时间戳），0 表示不限。 */
    var dateFrom by mutableStateOf(0L)
        private set

    /** 时间段筛选的终点，0 表示不限。 */
    var dateTo by mutableStateOf(0L)
        private set

    val hasDateFilter: Boolean get() = dateFrom > 0L && dateTo > 0L

    /** 换算出来的 id 区间，翻页时用来过滤；换了时间段就作废重算。 */
    private var idRange: LongRange? = null

    /** 时间筛选定位后，逻辑页号和实际页号的偏移。 */
    private var pageOffset = 0
    private var offsetReady = false

    private var page = 0
    private var job: Job? = null

    /** 应用时间段筛选：列表清空重拉，换算只在需要时做一次。 */
    fun setDateRange(from: Long, to: Long) {
        dateFrom = from.coerceAtLeast(0L)
        dateTo = to.coerceAtLeast(0L)
        idRange = null
        pageOffset = 0
        offsetReady = false
        items = emptyList()
        start(reset = true)
    }

    fun clearDateRange() {
        if (!hasDateFilter) return
        dateFrom = 0L
        dateTo = 0L
        idRange = null
        pageOffset = 0
        offsetReady = false
        items = emptyList()
        start(reset = true)
    }

    private suspend fun ensureIdRange(): LongRange? {
        if (!hasDateFilter) return null
        idRange?.let { return it }
        return runCatching { NhentaiDateIndex.idRangeOf(dateFrom, dateTo) }
            .onFailure { AppLog.w(TAG, "换算时间段失败", it) }
            .getOrNull()
            ?.also {
                idRange = it
                AppLog.i(TAG, "时间段 ${dateFrom}~${dateTo} → id ${it.first}..${it.last}")
            }
    }

    /**
     * 取一页原始结果（不做时间过滤），顺便带回总页数。
     *
     * 时间筛选要二分定位起始页，得知道总页数才好在 [1, numPages] 里折半。
     */
    private suspend fun rawPage(page: Int): Pair<List<NhentaiApi.GalleryItem>, Int> {
        val query = activeQuery
        // 热门接口不分页，一次给一页
        if (args.mode == NhentaiApi.MODE_POPULAR) {
            val list = if (page == 1) NhentaiApi.popular() else emptyList()
            return list to 1
        }
        val paged = when {
            query.isNotBlank() -> NhentaiApi.search(query, page)
            args.mode == NhentaiApi.MODE_TAGGED -> NhentaiApi.tagged(args.tagId, page)
            args.mode == NhentaiApi.MODE_FAVORITES -> NhentaiApi.favorites(page)
            else -> NhentaiApi.list(page)
        }
        return paged.result to paged.num_pages
    }

    /**
     * 二分找出「目标时间段开始出现」的那一页。
     *
     * 结果按时间倒序（id 降序），所以可以按 id 直接折半：
     * 整页都比区间旧就往前半段找，整页都比区间新就往后半段找。
     * 900 多页也只要十次请求，比一页页往下翻强太多——后者对「首页最新」这种
     * 全站列表要翻几百页，还没翻到就把接口刷爆被限流了。
     */
    private suspend fun locateStartPage(range: LongRange): Int {
        val (firstItems, numPages) = rawPage(1)
        if (firstItems.isEmpty()) return 1
        val pages = numPages.coerceAtLeast(1)
        // 第一页就落在区间里（或者已经比区间旧），从第一页开始
        if (firstItems.minOf { it.id } <= range.last) return 1
        var lo = 1
        var hi = pages
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (mid == 1) break
            val (items, _) = rawPage(mid)
            if (items.isEmpty()) break
            val newest = items.maxOf { it.id }
            val oldest = items.minOf { it.id }
            when {
                newest < range.first -> hi = mid        // 整页都比区间旧，往后半段找
                oldest > range.last -> lo = mid + 1     // 整页都比区间新，往前半段找
                else -> return mid
            }
        }
        return lo.coerceIn(1, pages)
    }

    fun ensureLoaded() {
        if (!loadedOnce) reload()
    }

    fun reload() = start(reset = true)

    fun loadMore() {
        // 有时间筛选时列表可能是空的（这一页全落在区间外），也要能继续往后翻
        if (!hasMore) return
        start(reset = false)
    }

    fun search(query: String) {
        activeQuery = query
        items = emptyList()
        start(reset = true)
    }

    /** 一页结果 + 它实际对应到的页码（带筛选时会自动跳过空页）。 */
    private data class PageResult(
        val items: List<NhentaiApi.GalleryItem>,
        val hasMore: Boolean,
        val lastPage: Int,
    )

    private fun start(reset: Boolean) {
        if (reset) {
            job?.cancel()
            loading = false
            page = 0
            hasMore = true
        }
        if (loading) return
        loading = true
        error = null
        val next = page + 1
        job = viewModelScope.launch {
            runSuspendCatching { fetch(next) }
                .onSuccess { result ->
                    page = result.lastPage
                    val merged = (if (reset) result.items else items + result.items).distinctBy { it.id }
                    items = merged
                    hasMore = result.hasMore
                    loadedOnce = true
                }
                .onFailure { throwable ->
                    AppLog.e(TAG, "load page $next failed mode=${args.mode} query=$activeQuery", throwable)
                    error = throwable.message ?: throwable.javaClass.simpleName
                    hasMore = false
                    loadedOnce = true
                }
            loading = false
        }
    }

    private suspend fun fetch(target: Int): PageResult {
        NhentaiCdn.refresh()
        val range = ensureIdRange()
        if (range == null) {
            pageOffset = 0
            offsetReady = true
            val (items, more) = fetchOne(target, null)
            return PageResult(items, more, target)
        }
        // 第一次带筛选请求：先二分定位到时间段真正开始的那一页，再顺序往下读。
        // 不定位的话，「首页最新」要从 12 月一页页翻到 9 月，得几百页、几百个请求。
        if (!offsetReady) {
            pageOffset = locateStartPage(range) - 1
            offsetReady = true
            AppLog.i(TAG, "时间段定位：从第 ${pageOffset + 1} 页开始")
        }
        var current = target + pageOffset
        var hops = 0
        var more = true
        val collected = mutableListOf<NhentaiApi.GalleryItem>()
        while (true) {
            val (items, hasMore) = fetchOne(current, range)
            collected += items
            more = hasMore
            if (collected.isNotEmpty() || !more || hops >= MAX_SKIP_PAGES) break
            current++
            hops++
        }
        if (hops > 0) AppLog.i(TAG, "时间筛选连续跳过 $hops 页空结果，落到第 $current 页")
        return PageResult(collected, more, current - pageOffset)
    }

    private suspend fun fetchOne(
        target: Int,
        range: LongRange?,
    ): Pair<List<NhentaiApi.GalleryItem>, Boolean> {
        val (items, numPages) = rawPage(target)
        if (range == null) return items to (target < numPages)
        val kept = items.filter { it.id in range }
        // 结果按 id 降序：最后一条已经低于下界，说明翻过目标时间段了，不用再往下翻
        val passedLower = items.lastOrNull()?.let { it.id < range.first } ?: false
        return kept to (!passedLower && target < numPages)
    }
}
