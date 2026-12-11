package com.hippo.ehviewer.favorites

import com.ehviewer.core.model.SiteKey
import com.hippo.ehviewer.jm.JmApi
import com.hippo.ehviewer.jm.JmAuth
import kotlinx.coroutines.CancellationException

/**
 * 禁漫（JM）的站内收藏。
 *
 * `POST /favorite` 是**开关**，不传方向：本来就是收藏的点一下会取消。
 * 所以这里绝不直接 toggle——先读 `album.is_favorite`，状态一致就一次请求都不发，
 * 不一致才切换，再用返回值确认结果。这条在哔咔那边已经踩过一次，不能再来一次。
 */
class JmSourceFavorites(
    private val gateway: JmFavoritesGateway = LiveJmFavoritesGateway,
    private val signedIn: () -> Boolean = { JmAuth.loggedIn },
) : SourceFavorites {

    override val source: String = SiteKey.JM

    override suspend fun isFavorite(galleryId: Long, extra: String?): Boolean {
        requireSignedIn()
        return call { gateway.state(galleryId) }
    }

    override suspend fun add(galleryId: Long, title: String, extra: String?): Boolean {
        requireSignedIn()
        return call {
            if (gateway.state(galleryId)) return@call true
            gateway.toggle(galleryId)
        }
    }

    override suspend fun remove(galleryId: Long, extra: String?): Boolean {
        requireSignedIn()
        return call {
            if (!gateway.state(galleryId)) return@call true
            !gateway.toggle(galleryId)
        }
    }

    override suspend fun list(page: Int): List<FavoriteItem> {
        requireSignedIn()
        val safePage = page.coerceAtLeast(1)
        return call {
            gateway.page(safePage).map { (id, title) -> FavoriteItem(galleryId = id, title = title) }
        }
    }

    private fun requireSignedIn() {
        if (!signedIn()) throw FavoritesNotSignedInException(source, "禁漫还没登录")
    }

    private suspend fun <T> call(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: FavoritesNotSignedInException) {
        throw e
    } catch (e: Throwable) {
        throw FavoritesRequestException(source, "禁漫收藏请求失败：${e.message ?: e.javaClass.simpleName}", e)
    }
}

/** 收藏接口缝：生产走 [JmApi]，单测塞假的。 */
interface JmFavoritesGateway {
    suspend fun state(albumId: Long): Boolean

    /** 切换收藏；@return 切换后是否已收藏 */
    suspend fun toggle(albumId: Long): Boolean

    /** @return (albumId, 标题) */
    suspend fun page(page: Int): List<Pair<Long, String>>
}

object LiveJmFavoritesGateway : JmFavoritesGateway {

    override suspend fun state(albumId: Long): Boolean = JmApi.album(albumId).is_favorite

    override suspend fun toggle(albumId: Long): Boolean = JmApi.toggleFavorite(albumId)

    override suspend fun page(page: Int): List<Pair<Long, String>> = JmApi.favorites(page).list.map {
        it.albumId to it.name
    }
}
