package com.hippo.ehviewer.favorites

import com.ehviewer.core.model.SiteKey
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.nhentai.NhentaiApi
import kotlinx.coroutines.CancellationException

/**
 * nhentai 的站内收藏。
 *
 * 鉴权是 `Authorization: User <access_token>`（不是 Bearer），`POST` 收藏 / `DELETE` 取消，
 * 两个接口都回 `{"favorited": bool}`，所以「现在到底收没收」以响应为准，不靠本地猜。
 * token 过期由 [NhentaiApi.authedText] 内部 refresh 一次，这里不重试。
 */
class NhentaiSourceFavorites(
    private val gateway: NhentaiFavoritesGateway = LiveNhentaiFavoritesGateway,
    private val signedIn: () -> Boolean = { Settings.nhentaiAccessToken.value.isNotBlank() },
) : SourceFavorites {

    override val source: String = SiteKey.NHENTAI

    override suspend fun isFavorite(galleryId: Long, extra: String?): Boolean {
        requireSignedIn()
        return call { gateway.state(galleryId) }
    }

    override suspend fun add(galleryId: Long, title: String, extra: String?): Boolean {
        requireSignedIn()
        return call { gateway.set(galleryId, favorited = true) }
    }

    override suspend fun remove(galleryId: Long, extra: String?): Boolean {
        requireSignedIn()
        // 接口回的是「现在是否已收藏」，取反才是「现在是否已移出」
        return call { !gateway.set(galleryId, favorited = false) }
    }

    override suspend fun list(page: Int): List<FavoriteItem> {
        requireSignedIn()
        val safePage = page.coerceAtLeast(1)
        return call {
            gateway.page(safePage).map { (id, title) -> FavoriteItem(galleryId = id, title = title) }
        }
    }

    private fun requireSignedIn() {
        if (!signedIn()) throw FavoritesNotSignedInException(source, "nhentai 还没登录")
    }

    private suspend fun <T> call(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: FavoritesNotSignedInException) {
        throw e
    } catch (e: Throwable) {
        throw FavoritesRequestException(source, "nhentai 收藏请求失败：${e.message ?: e.javaClass.simpleName}", e)
    }
}

/** 收藏接口缝：生产走 [NhentaiApi]，单测塞假的。 */
interface NhentaiFavoritesGateway {
    suspend fun state(galleryId: Long): Boolean

    /** @return 操作后是否已收藏 */
    suspend fun set(galleryId: Long, favorited: Boolean): Boolean

    /** @return (galleryId, 标题) */
    suspend fun page(page: Int): List<Pair<Long, String>>
}

object LiveNhentaiFavoritesGateway : NhentaiFavoritesGateway {

    override suspend fun state(galleryId: Long): Boolean = NhentaiApi.favoriteState(galleryId).favorited

    override suspend fun set(galleryId: Long, favorited: Boolean): Boolean = NhentaiApi.setFavorite(galleryId, favorited).favorited

    override suspend fun page(page: Int): List<Pair<Long, String>> = NhentaiApi.favorites(page).result.map {
        it.id to it.english_title.ifBlank { it.japanese_title.orEmpty() }
    }
}
