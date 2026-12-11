package com.hippo.ehviewer.favorites

import com.ehviewer.core.model.SiteKey

/**
 * 「站内收藏」的统一接口。
 *
 * 用户要的是「收藏一次，站内和本地各存一份」：本地镜像由 UI 侧（`EhDB` 的本地收藏表）负责，
 * 这里只负责**站点那一边**的增删查。两条线互不阻断——站内失败不该让本地写不进去，
 * 所以失败一律抛明确异常或返回 `false`，绝不假装成功。
 *
 * 四个源的口径：
 * - `EH`：本站没有「站内收藏」的独立接口，收藏就是本地那张 `LOCAL_FAVORITES` 表，
 *   所以 [EhSourceFavorites] 直接操作它（等价于本地写入，重复调用是幂等的）。
 * - `NHENTAI`：`Authorization: User <access_token>`，`POST`/`DELETE /api/v2/galleries/<id>/favorite`。
 * - `PICACG`：英式 `POST comics/<id>/favourite` 是**开关**，实现里先读状态再决定是否发请求。
 * - `JM`：`POST /favorite` 也是**开关**，同样是先读 `album.is_favorite` 再决定。
 *
 * **页码从 1 开始**（和站点分页一致）。取不到、没登录都不是「空列表」：
 * - 没登录 → 抛 [FavoritesNotSignedInException]；
 * - 请求失败 / 解析失败 → 抛 [FavoritesRequestException]；
 * - 调用方要「失败也继续」就自己 catch，别指望这里吞掉。
 */
interface SourceFavorites {

    /** 站点标识，用 [SiteKey] 的口径（`eh` / `nhentai` / `picacg` / `jm`）。 */
    val source: String

    /** 是否在**站内**收藏里。 */
    suspend fun isFavorite(galleryId: Long, extra: String? = null): Boolean

    /**
     * 加入站内收藏。
     *
     * @return true = 现在确实在收藏里；false = 请求成功但站点没把它变成「已收藏」（别当成功用）。
     * @throws FavoritesNotSignedInException 没登录
     * @throws FavoritesRequestException 请求或解析失败
     */
    suspend fun add(galleryId: Long, title: String, extra: String? = null): Boolean

    /** 移出站内收藏，语义同 [add]：true = 现在确实不在收藏里。 */
    suspend fun remove(galleryId: Long, extra: String? = null): Boolean

    /** 站内收藏列表，[page] 从 1 开始。 */
    suspend fun list(page: Int): List<FavoriteItem>
}

/**
 * 站内收藏条目。
 *
 * [extra] 是这个源「回去找那本书」要用的额外字段：
 * - `EH`：`token`（详情页要它）；
 * - `PICACG`：完整 24 位 id（`gid` 只是 60 bit 前缀）；
 * - 其它源暂时为 null。
 */
data class FavoriteItem(
    val galleryId: Long,
    val title: String,
    val extra: String? = null,
)

/** 没登录：调用方应该提示「去登录」，不要当网络错误。 */
class FavoritesNotSignedInException(
    val source: String,
    message: String = "${source.ifBlank { "这个源" }}还没登录",
) : Exception(message)

/** 请求/解析失败：带原因，别吞。 */
class FavoritesRequestException(
    val source: String,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * 按 [SiteKey] 取实现。没做站内收藏的源（hitomi / htmanga）返回 null。
 */
object SourceFavoritesRegistry {

    private val bySource: Map<String, SourceFavorites> by lazy {
        listOf(
            EhSourceFavorites(),
            NhentaiSourceFavorites(),
            PicacgSourceFavorites(),
            JmSourceFavorites(),
        ).associateBy { it.source }
    }

    fun of(source: String): SourceFavorites? = bySource[source]

    /** 有站内收藏能力的全部源（顺序固定，UI 直接拿去渲染）。 */
    fun all(): List<SourceFavorites> = bySource.values.toList()
}
