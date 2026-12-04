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

    private var page = 0
    private var job: Job? = null

    /** 应用时间段筛选：列表清空重拉，换算只在需要时做一次。 */
    fun setDateRange(from: Long, to: Long) {
        dateFrom = from.coerceAtLeast(0L)
        dateTo = to.coerceAtLeast(0L)
        idRange = null
        items = emptyList()
        start(reset = true)
    }

    fun clearDateRange() {
        if (!hasDateFilter) return
        dateFrom = 0L
        dateTo = 0L
        idRange = null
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
     * 按 id 区间筛一页结果。
     *
     * 结果按时间倒序（id 降序），最后一条一旦低于下界，说明已经翻过目标时间段，不用再往下翻了。
     */
    private fun filterByRange(
        paged: NhentaiApi.PagedGalleries,
        target: Int,
        range: LongRange?,
    ): Pair<List<NhentaiApi.GalleryItem>, Boolean> {
        if (range == null) return paged.result to (target < paged.num_pages)
        val kept = paged.result.filter { it.id in range }
        val passedLower = paged.result.lastOrNull()?.let { it.id < range.first } ?: false
        return kept to (!passedLower && target < paged.num_pages)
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
            val (items, more) = fetchOne(target, null)
            return PageResult(items, more, target)
        }
        // 带时间筛选时，一页 25 条可能全部落在区间外（比如筛的是更早的月份），
        // 这时候必须自动往后翻，不能让用户停在一个空列表上。
        var current = target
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
        return PageResult(collected, more, current)
    }

    private suspend fun fetchOne(
        target: Int,
        range: LongRange?,
    ): Pair<List<NhentaiApi.GalleryItem>, Boolean> {
        val query = activeQuery
        return when {
            query.isNotBlank() -> filterByRange(NhentaiApi.search(query, target), target, range)
            args.mode == NhentaiApi.MODE_POPULAR -> if (target == 1) {
                val list = NhentaiApi.popular()
                (if (range != null) list.filter { it.id in range } else list) to false
            } else {
                emptyList<NhentaiApi.GalleryItem>() to false
            }
            args.mode == NhentaiApi.MODE_TAGGED -> filterByRange(NhentaiApi.tagged(args.tagId, target), target, range)
            args.mode == NhentaiApi.MODE_FAVORITES -> NhentaiApi.favorites(target).let { it.result to (target < it.num_pages) }
            else -> filterByRange(NhentaiApi.list(target), target, range)
        }
    }
}
