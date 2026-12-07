package com.ehviewer.core.source.picacg

import com.ehviewer.core.source.PopularPeriod
import com.ehviewer.core.source.QueryMode
import com.ehviewer.core.source.Source
import com.ehviewer.core.source.SourceCapability
import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceId
import com.ehviewer.core.source.SourcePage
import com.ehviewer.core.source.SourceQuery
import com.ehviewer.core.source.SourceSession
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException

/**
 * picacg（哔咔）内容源。
 *
 * 三件事和别的源不一样，接 UI 时要知道：
 * 1. **必须登录**：没登录时所有接口 401，这里会先抛 [SourceException.Unauthorized]，
 *    别让用户以为是网络问题；
 * 2. **一本书多话**：`detail` 会返回 `chapters`（阅读顺序），`pages` 是 `chapter` 指定那一话的；
 *    `chapter` 为空取第一话；
 * 3. 站点只提供 24 小时 / 7 天 / 30 天排行，**没有全年**，`PopularPeriod.YEAR` 抛 Unsupported。
 */
class PicacgSource(
    http: SourceHttp,
    private val session: SourceSession,
    /** 排序：dd 新到旧（默认）/ da 旧到新 / ld 最多喜欢 / vd 最多指名。 */
    private val sort: String = PicacgEndpoints.DEFAULT_SORT,
    channel: String = PicacgEndpoints.DEFAULT_CHANNEL,
    imageQuality: String = PicacgEndpoints.DEFAULT_IMAGE_QUALITY,
    uuid: String = PicacgEndpoints.APP_UUID,
    clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : Source {

    internal val api = PicacgApi(
        http = http,
        session = session,
        clock = clock,
        channel = channel,
        imageQuality = imageQuality,
        uuid = uuid,
    )

    override val id: SourceId = SourceId.PICACG

    override val capabilities: Set<SourceCapability> = setOf(
        SourceCapability.LATEST,
        SourceCapability.POPULAR,
        SourceCapability.SEARCH,
        SourceCapability.TAG_BROWSE,
        SourceCapability.RELATED,
        SourceCapability.RANDOM,
        SourceCapability.FAVORITES,
        SourceCapability.LOGIN,
    )

    override suspend fun list(query: SourceQuery): SourcePage = guard {
        requireSignedIn()
        when (query.mode) {
            QueryMode.LATEST -> {
                val comics = api.comics(page = query.page + 1, sort = sort, category = null)
                pageOf(comics, query.page)
            }
            QueryMode.POPULAR -> {
                if (query.page > 0) {
                    SourcePage(emptyList(), query.page, hasMore = false)
                } else {
                    val tt = when (query.period) {
                        PopularPeriod.TODAY -> "H24"
                        PopularPeriod.WEEK -> "D7"
                        PopularPeriod.MONTH -> "D30"
                        // 站点只有 30 天，别把「全年」静默当 30 天
                        PopularPeriod.YEAR -> throw SourceException.Unsupported(SourceCapability.POPULAR)
                    }
                    SourcePage(api.leaderboard(tt).map(PicacgMapper::gallery), 0, hasMore = false)
                }
            }
            QueryMode.SEARCH -> {
                if (query.text.isBlank()) {
                    SourcePage(emptyList(), query.page, hasMore = false)
                } else {
                    val comics = api.advancedSearch(page = query.page + 1, keyword = query.text, sort = sort)
                    pageOf(comics, query.page)
                }
            }
            QueryMode.TAGS -> {
                // picacg 的「标签浏览」就是按分类列（服务端 /categories），
                // 没有独立标签页；namespace 是 tag 的也按分类名试一次。
                val category = query.tags.firstOrNull()?.name.orEmpty()
                if (category.isBlank()) {
                    SourcePage(emptyList(), query.page, hasMore = false)
                } else {
                    val comics = api.comics(page = query.page + 1, sort = sort, category = category)
                    pageOf(comics, query.page)
                }
            }
            QueryMode.RELATED -> {
                val relatedTo = query.relatedTo
                    ?: throw SourceException.Parse("picacg 相关推荐缺少源 id")
                if (query.page > 0) {
                    SourcePage(emptyList(), query.page, hasMore = false)
                } else {
                    SourcePage(api.recommendation(relatedTo).map(PicacgMapper::gallery), 0, hasMore = false)
                }
            }
            QueryMode.RANDOM -> {
                if (query.page > 0) {
                    SourcePage(emptyList(), query.page, hasMore = false)
                } else {
                    SourcePage(api.random().map(PicacgMapper::gallery), 0, hasMore = false)
                }
            }
        }
    }

    override suspend fun detail(id: String, chapter: String?, includeRelated: Boolean): SourceGalleryDetail = guard {
        requireSignedIn()
        val comic = api.comic(id)
        val chapters = PicacgMapper.episodes(api.episodeTitles(id))
        val order = PicacgMapper.chapterOrder(chapter)
        if (chapters.isNotEmpty() && order > chapters.size) {
            throw SourceException.Parse("picacg 没有第 $order 话（共 ${chapters.size} 话）")
        }
        val pages = api.episodePages(id, order)
        // 相关推荐失败不该让整个详情页挂掉；批量下载逐话取页时传 false，省掉这一次请求
        val related = if (includeRelated) {
            runCatching { api.recommendation(id) }.getOrElse { emptyList() }
        } else {
            emptyList()
        }
        PicacgMapper.detail(comic, pages, chapters).copy(relatedIds = related.map { it.id })
    }

    /**
     * 邮箱 + 密码登录，返回 token。
     *
     * 不在 [Source] 契约里（契约没有登录），但登录本身要走同一个签名与错误映射，
     * 所以放在这里给 app 的会话层调；token 由调用方保管，源自己不做登录态。
     */
    suspend fun signIn(email: String, password: String): String = guard { api.signIn(email, password) }

    /** 分类名列表（服务端 `/categories`），分类浏览页的 chip 用。 */
    suspend fun categories(): List<String> = guard {
        api.categories().map { it.title }.filter { it.isNotBlank() }
    }

    /**
     * 相关推荐的卡片（详情页底部那一行）。
     *
     * 契约里的 [SourceGalleryDetail.relatedIds] 只有 id，UI 要画封面/标题就得再拉一次；
     * 这里直接复用 `/comics/{id}/recommendation`，失败返回空列表——推荐挂了不该让详情页报错。
     */
    suspend fun related(id: String, limit: Int = 8): List<SourceGallery> = guard {
        runCatching { api.recommendation(id) }
            .getOrElse { emptyList() }
            .filter { it.id != id }
            .take(limit)
            .map(PicacgMapper::gallery)
    }

    private fun requireSignedIn() {
        if (!session.signedIn) {
            throw SourceException.Unauthorized("哔咔需要登录后才能浏览，先去设置里登录账号")
        }
    }

    private fun pageOf(comics: PicacgComicsPage, page: Int): SourcePage = SourcePage(
        galleries = comics.docs.map(PicacgMapper::gallery),
        page = page,
        hasMore = comics.pages > 0 && page + 1 < comics.pages,
    )

    // ---------- 网络收藏 ----------

    /**
     * 加入 / 移出网络收藏。
     *
     * 和 E 站的区别：哔咔没有夹子，就是一个开关；未登录直接抛 [SourceException.Unauthorized]，
     * UI 据此把菜单项置灰并说明原因，不要「点了没反应」。
     */
    suspend fun setFavorite(id: String, favorite: Boolean): Unit = guard {
        requireSignedIn()
        api.setFavorite(id, favorite)
    }

    /** 当前是否已在网络收藏里；未登录抛 Unauthorized。 */
    suspend fun favoriteState(id: String): Boolean = guard {
        requireSignedIn()
        api.favoriteState(id)
    }

    /** 我的网络收藏列表（分页，0 基页号）。 */
    suspend fun favorites(page: Int = 0): SourcePage = guard {
        requireSignedIn()
        pageOf(api.favorites(page), page)
    }

    private suspend fun <T> guard(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: SourceException) {
        throw e
    } catch (e: Throwable) {
        throw SourceException.Network(e.message ?: "picacg 请求失败", e)
    }
}
