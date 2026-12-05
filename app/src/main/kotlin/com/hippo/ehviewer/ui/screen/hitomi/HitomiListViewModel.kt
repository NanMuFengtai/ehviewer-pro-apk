package com.hippo.ehviewer.ui.screen.hitomi

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ehviewer.core.source.PopularPeriod
import com.ehviewer.core.source.QueryMode
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceQuery
import com.ehviewer.core.source.SourceTag
import com.hippo.ehviewer.hitomi.HitomiRepository
import com.hippo.ehviewer.hitomi.hitomiErrorText
import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val TAG = "HitomiList"

/**
 * hitomi 列表页状态：最新 / 热门 / 标签 / 搜索共用。
 *
 * 放在 ViewModel 里跟导航记录走，点进详情再返回不会重拉第一页。
 */
class HitomiListViewModel(private val args: HitomiListArgs) : ViewModel() {

    var items by mutableStateOf<List<SourceGallery>>(emptyList())
        private set

    var loading by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    var hasMore by mutableStateOf(false)
        private set

    var period by mutableStateOf(args.period)
        private set

    var query by mutableStateOf(args.initialQuery)
        private set

    /** 已经搜过的关键词；空串表示不是搜索态。 */
    var appliedQuery by mutableStateOf("")
        private set

    var page by mutableIntStateOf(0)
        private set

    private var started = false
    private var job: Job? = null

    fun ensureLoaded() {
        if (started) return
        started = true
        reload()
    }

    fun reload() {
        job?.cancel()
        items = emptyList()
        page = 0
        hasMore = false
        error = null
        fetch(next = 0)
    }

    fun loadMore() {
        if (loading || !hasMore) return
        fetch(next = page + 1)
    }

    fun search(text: String) {
        val trimmed = text.trim()
        appliedQuery = trimmed
        if (trimmed.isBlank() && args.mode != HITOMI_MODE_POPULAR) return
        reload()
    }

    fun choosePeriod(value: String) {
        if (value == period) return
        period = value
        reload()
    }

    private fun fetch(next: Int) {
        if (loading) return
        loading = true
        job = viewModelScope.launch {
            try {
                val result = HitomiRepository.source().list(buildQuery(next))
                items = if (next == 0) result.galleries else items + result.galleries
                page = next
                hasMore = result.hasMore
                error = null
                AppLog.i(TAG, "page $next loaded ${result.galleries.size} more=${result.hasMore}")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = hitomiErrorText(e)
                AppLog.w(TAG, "page $next failed", e)
            } finally {
                loading = false
            }
        }
    }

    private fun buildQuery(next: Int): SourceQuery = when {
        appliedQuery.isNotBlank() -> SourceQuery(
            mode = QueryMode.SEARCH,
            text = appliedQuery,
            page = next,
        )

        args.mode == HITOMI_MODE_TAGS && args.tagName.isNotBlank() -> SourceQuery(
            mode = QueryMode.TAGS,
            tags = listOf(SourceTag(args.tagNamespace.ifBlank { "tag" }, args.tagName)),
            page = next,
        )

        args.mode == HITOMI_MODE_POPULAR -> SourceQuery(
            mode = QueryMode.POPULAR,
            period = popularPeriod(period),
            page = next,
        )

        else -> SourceQuery(mode = QueryMode.LATEST, page = next)
    }

    private fun popularPeriod(value: String): PopularPeriod = when (value) {
        "week" -> PopularPeriod.WEEK
        "month" -> PopularPeriod.MONTH
        "year" -> PopularPeriod.YEAR
        else -> PopularPeriod.TODAY
    }
}
