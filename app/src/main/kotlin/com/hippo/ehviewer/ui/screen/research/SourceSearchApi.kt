package com.hippo.ehviewer.ui.screen.research

import com.ehviewer.core.source.QueryMode
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceQuery
import com.ehviewer.core.source.search.QueryMapping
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout

/** 单源一页搜索结果。`page` 是 0 基页号，[nextUrl] 只给 E 站这种拿 URL 翻页的源用。 */
data class SourceSearchPage(
    val source: ResearchSource,
    val items: List<ResearchItem>,
    val hasMore: Boolean,
    val nextUrl: String? = null,
    val page: Int = 0,
)

/** 「单源取一页」的缝：生产各源自己实现，单测塞假的。 */
interface SourceSearchHandler {
    suspend fun fetch(mapping: MappedQuery, page: Int, nextUrl: String?): SourceSearchPage
}

/**
 * 全源搜索里一个源的结局。
 *
 * [page] 和 [error] 二选一：有结果就没错误，失败就只有错误文案（文案口径和换源页一致）。
 * 支持不了的查询（比如 E 站不认的语法）给一页空结果，不是错误——页面要能区分「没搜到」和「搜挂了」。
 */
data class SourceSearchOutcome(
    val source: ResearchSource,
    val page: SourceSearchPage? = null,
    val error: String? = null,
    /** 这一个源是自己超时了（不是请求失败）——页面顶部要单独提示一句「某源超时，其它源照常」。 */
    val timedOut: Boolean = false,
) {
    val items: List<ResearchItem> get() = page?.items.orEmpty()
}

/**
 * 一个搜索框搜全部源的后端。
 *
 * 三件事在这里收口，页面只管画：
 * 1. **每源一个 job**：`supervisorScope` + `async`，一家抛异常不影响别家（异常在 async 内就地转成
 *    [SourceSearchOutcome.error]）；
 * 2. **E 站限流**：并发的 EH 请求共用一个 [Semaphore]，上限默认 3，超了排队而不是打出 509；
 *    失败（非取消）退避 [retryDelayMs] 毫秒后重试一次，还失败就交给上层显示错误；
 * 3. **不串味**：结果 key 用 `"$siteKey:$id"`（见 [ResearchItem.key]），两站同 id 也是两条。
 *
 * 换源页（[SourceResearchViewModel]）和新的「搜全部」页面都走这一份取数代码，不再各写一遍。
 */
class SourceSearchApi internal constructor(
    private val handlers: Map<ResearchSource, SourceSearchHandler>,
    ehParallelism: Int = 3,
    private val retryDelayMs: Long = 700L,
    /** 单源超时：一个源卡住只让它那一段空着，别的源照常出结果。 */
    private val timeoutMs: Long = 8_000L,
) {

    private val ehLimiter = Semaphore(ehParallelism)

    /** 取某个源的一页。[page] 从 0 开始；翻页时把上一页的 [SourceSearchPage.nextUrl] 带回来。 */
    suspend fun fetchPage(
        source: ResearchSource,
        mapping: MappedQuery,
        page: Int,
        nextUrl: String? = null,
    ): SourceSearchPage {
        val handler = handlers[source] ?: error("$source 没有注册搜索实现")
        if (source != ResearchSource.EH) {
            return withTimeout(timeoutMs) { handler.fetch(mapping, page, nextUrl) }
        }
        return ehLimiter.withPermit {
            // 超时要包住「整条 EH 链路」（含一次退避重试），否则卡在重试里仍然是无限等
            withTimeout(timeoutMs) {
                try {
                    handler.fetch(mapping, page, nextUrl)
                } catch (e: CancellationException) {
                    throw e
                } catch (first: Throwable) {
                    // E 站偶发 509/连接重置，等一会儿重一次就够；再退避下去用户已经走了
                    delay(retryDelayMs)
                    handler.fetch(mapping, page, nextUrl)
                }
            }
        }
    }

    /**
     * 一个查询并发打所有源（默认五家），返回顺序与 [sources] 一致。
     *
     * 单源失败只记在该源的 outcome 里；全部失败也不会抛给调用方。
     */
    suspend fun searchAll(
        query: String,
        origin: ResearchSource,
        sources: List<ResearchSource> = ResearchSource.entries,
    ): List<SourceSearchOutcome> = supervisorScope {
        sources.map { source ->
            async {
                val mapping = QueryMapping.map(query, source, origin)
                if (!mapping.canSearch) {
                    // 不支持就不发请求：给一页空结果，绝不当成「网络错误」
                    return@async SourceSearchOutcome(
                        source = source,
                        page = SourceSearchPage(source = source, items = emptyList(), hasMore = false),
                    )
                }
                try {
                    SourceSearchOutcome(source = source, page = fetchPage(source, mapping, page = 0))
                } catch (e: TimeoutCancellationException) {
                    // 只让这一段失败，别把整页拖死
                    SourceSearchOutcome(
                        source = source,
                        error = "${source.displayName} 超时（${timeoutMs / 1000}s），其它源照常",
                        timedOut = true,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    SourceSearchOutcome(source = source, error = sourceErrorText(source, e))
                }
            }
        }.awaitAll()
    }

    companion object {
        /** 生产用的一份（handler 都是无状态的）。 */
        val default: SourceSearchApi by lazy { SourceSearchApi(defaultHandlers()) }
    }
}

/** 各源错误文案口径：和研究页原来那套完全一致，别在这里另起一套。 */
fun sourceErrorText(source: ResearchSource, error: Throwable): String = when (source) {
    ResearchSource.EH -> error.message?.takeIf { it.isNotBlank() } ?: "E-Hentai 搜索失败"
    ResearchSource.NHENTAI -> error.message?.takeIf { it.isNotBlank() } ?: "nhentai 搜索失败"
    ResearchSource.HITOMI -> hitomiErrorText(error)
    ResearchSource.HTMANGA -> htmangaErrorText(error)
    ResearchSource.PICACG -> picacgErrorText(error)
}

private const val SEARCH_PAGE_SIZE = 25

private fun defaultHandlers(): Map<ResearchSource, SourceSearchHandler> = mapOf(
    ResearchSource.EH to EhSearchHandler,
    ResearchSource.NHENTAI to NhentaiSearchHandler,
    ResearchSource.HITOMI to HitomiSearchHandler,
    ResearchSource.HTMANGA to HtmangaSearchHandler,
    ResearchSource.PICACG to PicacgSearchHandler,
)

private object EhSearchHandler : SourceSearchHandler {
    override suspend fun fetch(mapping: MappedQuery, page: Int, nextUrl: String?): SourceSearchPage {
        val url = nextUrl ?: ListUrlBuilder(MODE_NORMAL, keyword = mapping.text).build()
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
        return SourceSearchPage(
            source = ResearchSource.EH,
            items = items,
            hasMore = result.next != null,
            nextUrl = result.next,
            page = page,
        )
    }
}

private object NhentaiSearchHandler : SourceSearchHandler {
    override suspend fun fetch(mapping: MappedQuery, page: Int, nextUrl: String?): SourceSearchPage {
        // 统一 0 基页号，nhentai 接口是 1 基
        val apiPage = page + 1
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
        return SourceSearchPage(
            source = ResearchSource.NHENTAI,
            items = items,
            hasMore = apiPage < paged.num_pages,
            page = page,
        )
    }
}

private object HitomiSearchHandler : SourceSearchHandler {
    override suspend fun fetch(mapping: MappedQuery, page: Int, nextUrl: String?): SourceSearchPage {
        val result = HitomiRepository.source().list(
            SourceQuery(mode = QueryMode.SEARCH, text = mapping.text, page = page, pageSize = SEARCH_PAGE_SIZE),
        )
        val items = result.galleries.map { gallery: SourceGallery ->
            ResearchItem(
                source = ResearchSource.HITOMI,
                id = gallery.id,
                title = gallery.title,
                pages = gallery.pageCount,
                language = gallery.language,
                payload = gallery,
            )
        }
        return SourceSearchPage(
            source = ResearchSource.HITOMI,
            items = items,
            hasMore = result.hasMore,
            page = page,
        )
    }
}

private object HtmangaSearchHandler : SourceSearchHandler {
    override suspend fun fetch(mapping: MappedQuery, page: Int, nextUrl: String?): SourceSearchPage {
        val result = HtmangaRepository.list(
            SourceQuery(mode = QueryMode.SEARCH, text = mapping.text, page = page, pageSize = SEARCH_PAGE_SIZE),
        )
        val items = result.galleries.map { gallery ->
            ResearchItem(
                source = ResearchSource.HTMANGA,
                id = gallery.id,
                title = gallery.title,
                pages = gallery.pageCount,
                language = gallery.language,
                payload = gallery,
            )
        }
        return SourceSearchPage(
            source = ResearchSource.HTMANGA,
            items = items,
            hasMore = result.hasMore,
            page = page,
        )
    }
}

private object PicacgSearchHandler : SourceSearchHandler {
    override suspend fun fetch(mapping: MappedQuery, page: Int, nextUrl: String?): SourceSearchPage {
        // 没登录时 source 会抛 Unauthorized，文案由 picacgErrorText 给「去登录」那句
        val result = PicacgRepository.source().list(
            SourceQuery(mode = QueryMode.SEARCH, text = mapping.text, page = page, pageSize = SEARCH_PAGE_SIZE),
        )
        val items = result.galleries.map { gallery ->
            ResearchItem(
                source = ResearchSource.PICACG,
                id = gallery.id,
                title = gallery.title,
                pages = gallery.pageCount,
                language = gallery.language,
                payload = gallery,
            )
        }
        return SourceSearchPage(
            source = ResearchSource.PICACG,
            items = items,
            hasMore = result.hasMore,
            page = page,
        )
    }
}

/**
 * 分页合并：按 `site:id` 去重、**保留首次出现的顺序**。
 *
 * 两个场景都会撞：分页边界上同一本既在上页末尾又在下页开头；同一个查询被触发两次，
 * 第二页和已有的第一批重叠。页面上的 key 也是这个口径，所以这里直接用 [ResearchItem.key]。
 */
fun mergeSearchPage(existing: List<ResearchItem>, next: List<ResearchItem>): List<ResearchItem> {
    if (next.isEmpty()) return existing
    if (existing.isEmpty()) return dedupeSearchItems(next)
    val seen = HashSet<String>(existing.size + next.size)
    existing.forEach { seen.add(it.key) }
    val merged = ArrayList<ResearchItem>(existing.size + next.size)
    merged.addAll(existing)
    next.forEach { item ->
        if (seen.add(item.key)) merged.add(item)
    }
    return merged
}

/** 一页内部的去重（源站自己也可能在同一页里重复给同一本）。 */
fun dedupeSearchItems(items: List<ResearchItem>): List<ResearchItem> {
    if (items.size < 2) return items
    val seen = HashSet<String>(items.size)
    return items.filter { seen.add(it.key) }
}
