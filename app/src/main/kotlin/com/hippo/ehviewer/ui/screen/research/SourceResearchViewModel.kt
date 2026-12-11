package com.hippo.ehviewer.ui.screen.research

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ehviewer.core.source.QueryMode
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceQuery
import com.ehviewer.core.source.search.QueryMapping
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.client.data.ListUrlBuilder.Companion.MODE_NORMAL
import com.hippo.ehviewer.hitomi.HitomiRepository
import com.hippo.ehviewer.hitomi.hitomiErrorText
import com.hippo.ehviewer.htmanga.HtmangaRepository
import com.hippo.ehviewer.htmanga.htmangaErrorText
import com.hippo.ehviewer.nhentai.NhentaiApi
import com.hippo.ehviewer.picacg.PicacgRepository
import com.hippo.ehviewer.picacg.picacgErrorText
import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val TAG = "SourceResearch"

/** 换源连点去抖：E 站搜索有限流，切来切去不能每次都打一发。 */
private const val SWITCH_DEBOUNCE_MS = 500L

private const val PAGE_SIZE = 25

/**
 * 统一后的列表卡片。三个源的数据模型差得远，这里只留 UI 真正要画的东西，
 * 外加一份 [payload]（E 的 GalleryInfo / nhentai 的 GalleryItem / hitomi 的 SourceGallery），
 * 点开时据此跳各自详情页。
 */
data class ResearchItem(
    val source: ResearchSource,
    val id: String,
    val title: String,
    val pages: Int,
    val language: String?,
    val payload: Any,
) {
    /** 两站同 id 不会撞 key。 */
    val key: String get() = "${source.siteKey}:$id"
}

/** 单个源在这次搜索里的状态（列表、页码、滚动位置、映射结果）。 */
class SourceListState(val source: ResearchSource) {
    var items by mutableStateOf<List<ResearchItem>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        internal set
    var error by mutableStateOf<String?>(null)
        internal set
    var hasMore by mutableStateOf(false)
        private set
    var loaded by mutableStateOf(false)
        internal set
    var mapping by mutableStateOf<MappedQuery?>(null)
        private set

    var page by mutableIntStateOf(0)
        private set
    var scrollIndex by mutableIntStateOf(0)

    private var nextUrl: String? = null

    internal fun reset(mapping: MappedQuery) {
        this.mapping = mapping
        items = emptyList()
        page = 0
        hasMore = false
        error = null
        loaded = false
        nextUrl = null
    }

    internal fun apply(reset: Boolean, next: List<ResearchItem>, more: Boolean, url: String? = null) {
        items = if (reset) next else items + next
        page = if (reset) 0 else page + 1
        hasMore = more
        nextUrl = url
        loaded = true
        error = null
    }

    internal fun nextPageUrl(): String? = nextUrl
}

/**
 * 换源重搜的页面状态。
 *
 * 每个源各存一份 [SourceListState]，切回原源时列表和页码都还在（同一次搜索会话内有效，
 * 进程重启丢弃）；换源本身**从第 1 页开始**，因为三家的排序和分页不可比。
 * 不写 `Settings.contentSource`，退出本页回原站。
 */
class SourceResearchViewModel(
    val origin: ResearchSource,
    val query: String,
) : ViewModel() {

    var current by mutableStateOf(origin)
        private set

    private val states = ResearchSource.entries.associateWith { SourceListState(it) }

    /** 「全部源」聚合视图：一次把五家都拉一遍，结果按源分段显示。 */
    var showAll by mutableStateOf(false)
        private set
    private val jobs = mutableMapOf<ResearchSource, Job>()
    private var lastSwitchAt = 0L

    fun stateOf(source: ResearchSource = current): SourceListState = states.getValue(source)

    fun ensureLoaded() {
        if (stateOf(current).mapping != null) return
        load(current, reset = true)
    }

    /** 点「全部」：五家一起拉，各自一页；切回单源只隐藏聚合视图，不丢已取的结果。 */
    fun loadAll() {
        showAll = true
        ResearchSource.entries.forEach { source ->
            if (stateOf(source).mapping == null) load(source, reset = true)
        }
    }

    fun showSingle(source: ResearchSource = current) {
        showAll = false
        if (source == current) return
        switchTo(source)
    }

    /** 聚合视图里某个源失败，单独重拉这一家。 */
    fun reload(source: ResearchSource) = load(source, reset = true)

    fun switchTo(source: ResearchSource) {
        showAll = false
        if (source == current) return
        val now = System.currentTimeMillis()
        if (now - lastSwitchAt < SWITCH_DEBOUNCE_MS) return
        lastSwitchAt = now
        current = source
        // 这个源已经有一份结果（或已知不支持）就直接展示缓存，不重发请求
        if (stateOf(source).mapping != null) return
        load(source, reset = true)
    }

    fun retry() {
        if (!showAll) {
            load(current, reset = true)
            return
        }
        ResearchSource.entries.forEach { source ->
            val st = stateOf(source)
            if (st.error != null || !st.loaded) load(source, reset = true)
        }
    }

    fun loadMore() {
        val state = stateOf()
        if (state.loading || !state.hasMore || !state.loaded) return
        if (state.mapping?.canSearch != true) return
        load(current, reset = false)
    }

    private fun load(source: ResearchSource, reset: Boolean) {
        val state = stateOf(source)
        if (reset) {
            jobs[source]?.cancel()
            state.loading = false
            val mapping = QueryMapping.map(query, source, origin)
            state.reset(mapping)
            if (!mapping.canSearch) {
                // 不支持就不发请求：绝不拿空列表冒充「没找到」
                state.loaded = true
                return
            }
        } else if (!state.loaded) {
            return
        }
        if (state.loading) return

        state.loading = true
        jobs[source] = viewModelScope.launch {
            try {
                withIOContext { fetch(source, state, reset) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                state.error = errorText(source, e)
                AppLog.w(TAG, "$source fetch failed", e)
            } finally {
                state.loading = false
            }
        }
    }

    private suspend fun fetch(source: ResearchSource, state: SourceListState, reset: Boolean) {
        val mapping = state.mapping ?: return
        when (source) {
            ResearchSource.EH -> fetchEh(state, mapping, reset)
            ResearchSource.NHENTAI -> fetchNhentai(state, mapping, reset)
            ResearchSource.HITOMI -> fetchHitomi(state, mapping, reset)
            ResearchSource.HTMANGA -> fetchHtmanga(state, mapping, reset)
            // 哔咔走同一个 Source 契约（PicacgRepository.source()），不另写解析
            ResearchSource.PICACG -> fetchPicacg(state, mapping, reset)
        }
    }

    private suspend fun fetchEh(state: SourceListState, mapping: MappedQuery, reset: Boolean) {
        val url = if (reset) {
            ListUrlBuilder(MODE_NORMAL, keyword = mapping.text).build()
        } else {
            state.nextPageUrl() ?: return
        }
        val result = EhEngine.getGalleryList(url)
        val items = result.galleryInfoList.map { info ->
            ResearchItem(
                source = ResearchSource.EH,
                id = info.gid.toString(),
                title = info.title ?: info.titleJpn.orEmpty(),
                pages = info.pages,
                language = info.simpleLanguage,
                payload = info,
            )
        }
        state.apply(reset = reset, next = items, more = result.next != null, url = result.next)
        AppLog.i(TAG, "eh page ${state.page} loaded ${items.size} more=${result.next != null}")
    }

    private suspend fun fetchNhentai(state: SourceListState, mapping: MappedQuery, reset: Boolean) {
        // 统一用 0 基页号，nhentai 接口是 1 基
        val index = if (reset) 0 else state.page + 1
        val apiPage = index + 1
        val paged = NhentaiApi.search(mapping.text, apiPage)
        val items = paged.result.map { item ->
            ResearchItem(
                source = ResearchSource.NHENTAI,
                id = item.id.toString(),
                title = item.title,
                pages = item.num_pages,
                language = null,
                payload = item,
            )
        }
        state.apply(reset = reset, next = items, more = apiPage < paged.num_pages)
        AppLog.i(TAG, "nhentai page $apiPage loaded ${items.size} of ${paged.num_pages}")
    }

    private suspend fun fetchHitomi(state: SourceListState, mapping: MappedQuery, reset: Boolean) {
        val next = if (reset) 0 else state.page + 1
        val page = HitomiRepository.source().list(
            SourceQuery(mode = QueryMode.SEARCH, text = mapping.text, page = next, pageSize = PAGE_SIZE),
        )
        val items = page.galleries.map { gallery: SourceGallery ->
            ResearchItem(
                source = ResearchSource.HITOMI,
                id = gallery.id,
                title = gallery.title,
                pages = gallery.pageCount,
                language = gallery.language,
                payload = gallery,
            )
        }
        state.apply(reset = reset, next = items, more = page.hasMore)
        AppLog.i(TAG, "hitomi page $next loaded ${items.size} more=${page.hasMore}")
    }

    /**
     * 绅士漫画（HTML 源）：关键词搜索 + 分页，没有章节。
     * 它的封面不需要 Referer，卡片直接走 URL。
     */
    private suspend fun fetchHtmanga(state: SourceListState, mapping: MappedQuery, reset: Boolean) {
        val next = if (reset) 0 else state.page + 1
        val page = HtmangaRepository.list(
            SourceQuery(mode = QueryMode.SEARCH, text = mapping.text, page = next, pageSize = PAGE_SIZE),
        )
        val items = page.galleries.map { gallery ->
            ResearchItem(
                source = ResearchSource.HTMANGA,
                id = gallery.id,
                title = gallery.title,
                pages = gallery.pageCount,
                language = gallery.language,
                payload = gallery,
            )
        }
        state.apply(reset = reset, next = items, more = page.hasMore)
        AppLog.i(TAG, "htmanga page $next loaded ${items.size} more=${page.hasMore}")
    }

    /**
     * 哔咔：接口搜索只有关键词，页表/封面和哔咔列表页完全同源（[PicacgRepository.source]）。
     * 没登录时 source 会抛 Unauthorized，文案由 [picacgErrorText] 给「去登录」那句。
     */
    private suspend fun fetchPicacg(state: SourceListState, mapping: MappedQuery, reset: Boolean) {
        val next = if (reset) 0 else state.page + 1
        val page = PicacgRepository.source().list(
            SourceQuery(mode = QueryMode.SEARCH, text = mapping.text, page = next, pageSize = PAGE_SIZE),
        )
        val items = page.galleries.map { gallery ->
            ResearchItem(
                source = ResearchSource.PICACG,
                id = gallery.id,
                title = gallery.title,
                pages = gallery.pageCount,
                language = gallery.language,
                payload = gallery,
            )
        }
        state.apply(reset = reset, next = items, more = page.hasMore)
        AppLog.i(TAG, "picacg page $next loaded ${items.size} more=${page.hasMore}")
    }

    private fun errorText(source: ResearchSource, error: Throwable): String = when (source) {
        ResearchSource.EH -> error.message?.takeIf { it.isNotBlank() } ?: "E-Hentai 搜索失败"
        ResearchSource.NHENTAI -> error.message?.takeIf { it.isNotBlank() } ?: "nhentai 搜索失败"
        ResearchSource.HITOMI -> hitomiErrorText(error)
        ResearchSource.HTMANGA -> htmangaErrorText(error)
        ResearchSource.PICACG -> picacgErrorText(error)
    }
}
