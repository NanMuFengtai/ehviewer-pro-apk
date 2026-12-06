package com.hippo.ehviewer.ui.screen.htmanga

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ehviewer.core.source.QueryMode
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceQuery
import com.ehviewer.core.source.SourceTag
import com.hippo.ehviewer.htmanga.HtmangaRepository
import com.hippo.ehviewer.htmanga.htmangaErrorText
import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val TAG = "HtmangaList"

/**
 * 绅士漫画列表页：最新 / 分类 / 搜索共用。
 *
 * 分类是站点固定的几项（同人誌·漢化 之类），直接摆在列表顶部当 chips，不用进设置。
 */
class HtmangaListViewModel(private val args: HtmangaListArgs) : ViewModel() {

    var items by mutableStateOf<List<SourceGallery>>(emptyList())
        private set

    var loading by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    var hasMore by mutableStateOf(false)
        private set

    var category by mutableIntStateOf(args.category)
        private set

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
        appliedQuery = text.trim()
        reload()
    }

    fun chooseCategory(id: Int) {
        if (id == category) return
        category = id
        appliedQuery = ""
        reload()
    }

    private fun fetch(next: Int) {
        if (loading) return
        loading = true
        job = viewModelScope.launch {
            try {
                val result = HtmangaRepository.list(buildQuery(next))
                items = if (next == 0) result.galleries else items + result.galleries
                page = next
                hasMore = result.hasMore
                error = null
                AppLog.i(TAG, "page $next loaded ${result.galleries.size} more=${result.hasMore}")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = htmangaErrorText(e)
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
        category >= 0 -> SourceQuery(
            mode = QueryMode.TAGS,
            tags = listOf(SourceTag("cate", category.toString())),
            page = next,
        )
        else -> SourceQuery(mode = QueryMode.LATEST, page = next)
    }
}
