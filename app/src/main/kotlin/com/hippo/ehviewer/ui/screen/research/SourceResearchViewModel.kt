package com.hippo.ehviewer.ui.screen.research

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ehviewer.core.source.search.QueryMapping
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

private const val TAG = "SourceResearch"

/** 换源连点去抖：E 站搜索有限流，切来切去不能每次都打一发。 */
private const val SWITCH_DEBOUNCE_MS = 500L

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

/**
 * 禁漫（jm）在「全部源」结果里的那一段。
 *
 * 不走 [ResearchSource]：那个枚举在 core/common，加一项会牵动 iOS 侧的穷尽 when，
 * 而 iOS 12-10 起停工。所以禁漫单独一个状态，照样并发、照样按段显示。
 */
class JmSearchState {
    var items by mutableStateOf<List<com.hippo.ehviewer.jm.JmApi.AlbumItem>>(emptyList())
        internal set
    var loading by mutableStateOf(false)
        internal set
    var error by mutableStateOf<String?>(null)
        internal set
    var loaded by mutableStateOf(false)
        internal set

    /** 已加载到第几页（1 基）与还有没有下一页；禁漫也参与滚动到底自动翻页。 */
    var page by mutableIntStateOf(0)
        internal set
    var hasMore by mutableStateOf(false)
        internal set
    var timedOut by mutableStateOf(false)
        internal set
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

    /** 这一个源是超时失败（不是普通报错），页面顶部要汇总提示。 */
    var timedOut by mutableStateOf(false)
        internal set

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
        timedOut = false
    }

    internal fun apply(reset: Boolean, next: List<ResearchItem>, more: Boolean, url: String? = null) {
        // 分页边界/重复触发都会撞同一本：按 site:id 去重，保序，页面 key 也认这个口径
        items = if (reset) dedupeSearchItems(next) else mergeSearchPage(items, next)
        page = if (reset) 0 else page + 1
        hasMore = more
        nextUrl = url
        loaded = true
        error = null
        timedOut = false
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

    /** 禁漫那一段（见 [JmSearchState]）。 */
    val jm = JmSearchState()
    private var jmJob: Job? = null
    private var lastSwitchAt = 0L

    fun stateOf(source: ResearchSource = current): SourceListState = states.getValue(source)

    /** 有源超时了（页面顶部提示一句，不挡住其它源的结果）。 */
    val timeoutNotice: String?
        get() {
            val names = ResearchSource.entries
                .filter { stateOf(it).timedOut }
                .map { it.displayName }
                .toMutableList()
            if (jm.timedOut) names.add("禁漫")
            return names.takeIf { it.isNotEmpty() }?.joinToString("、")?.let { "$it 超时，其它源结果照常显示" }
        }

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
        loadJm()
    }

    /** 禁漫第一页（重置）。 */
    fun loadJm() = loadJmPage(page = 1, reset = true)

    /** 禁漫翻页：滚动到底时调，和五个源互不阻塞。 */
    fun loadMoreJm() {
        if (jm.loading || !jm.hasMore || !jm.loaded) return
        loadJmPage(page = jm.page + 1, reset = false)
    }

    private fun loadJmPage(page: Int, reset: Boolean) {
        if (jm.loading) return
        jm.loading = true
        jm.error = null
        jmJob?.cancel()
        jmJob = viewModelScope.launch {
            try {
                val result = withIOContext {
                    com.hippo.ehviewer.jm.JmApi.list(page = page, query = query)
                }
                jm.items = if (reset) {
                    result.content.distinctBy { it.albumId }
                } else {
                    val seen = jm.items.mapTo(HashSet()) { it.albumId }
                    jm.items + result.content.filter { seen.add(it.albumId) }
                }
                jm.page = page
                jm.hasMore = result.content.isNotEmpty() && jm.items.size < result.total
                jm.loaded = true
                jm.timedOut = false
                AppLog.i(TAG, "jm page $page loaded ${result.content.size} total=${result.total}")
            } catch (e: TimeoutCancellationException) {
                jm.error = "禁漫超时（8s），其它源照常"
                jm.timedOut = true
                jm.loaded = true
                AppLog.w(TAG, "jm page $page timeout")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                jm.error = e.message?.takeIf { it.isNotBlank() } ?: "禁漫搜索失败"
                jm.loaded = true
                AppLog.w(TAG, "jm fetch failed", e)
            } finally {
                jm.loading = false
            }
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
        if (jm.error != null || !jm.loaded) loadJm()
    }

    fun loadMore() = loadMore(current)

    /** 聚合视图里每一段各自到底各自翻页，互不阻塞。 */
    fun loadMore(source: ResearchSource) {
        val state = stateOf(source)
        if (state.loading || !state.hasMore || !state.loaded) return
        if (state.mapping?.canSearch != true) return
        load(source, reset = false)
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
            } catch (e: TimeoutCancellationException) {
                // 超时只让这一段空着，别的源照常
                state.error = "${source.displayName} 超时（8s），其它源照常"
                state.timedOut = true
                AppLog.w(TAG, "$source page timeout")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                state.error = sourceErrorText(source, e)
                AppLog.w(TAG, "$source fetch failed", e)
            } finally {
                state.loading = false
            }
        }
    }

    /** 取一页交给 [SourceSearchApi]：换源页和「搜全部」页共用同一份单源取数代码。 */
    private suspend fun fetch(source: ResearchSource, state: SourceListState, reset: Boolean) {
        val mapping = state.mapping ?: return
        val nextPage = if (reset) 0 else state.page + 1
        val nextUrl = if (reset) null else state.nextPageUrl()
        val result = SourceSearchApi.default.fetchPage(source, mapping, nextPage, nextUrl)
        state.apply(reset = reset, next = result.items, more = result.hasMore, url = result.nextUrl)
        AppLog.i(TAG, "$source page $nextPage loaded ${result.items.size} more=${result.hasMore}")
    }
}
