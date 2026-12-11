package com.hippo.ehviewer.favorites

import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.source.picacg.PicacgId
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.picacg.PicacgRepository
import kotlinx.coroutines.CancellationException

/**
 * 哔咔的站内收藏。
 *
 * 两件事必须记住：
 *
 * 1. **接口要的是 24 位十六进制的完整 id**，库里的 `GID` 只是前 15 位的键。
 *    所以 [extra] 优先，没给就读 `GALLERIES.GID_TEXT`，两边都没有直接报错——
 *    拿 15 位前缀去请求只会 404，还看不出原因。
 * 2. `POST comics/<id>/favourite` 是**开关**。`PicacgApi.setFavorite` 已经做成
 *    「先读 `isFavourite`，一致就不发请求」，这里再用返回后的状态确认一次，不靠猜。
 */
class PicacgSourceFavorites(
    private val gateway: PicacgFavoritesGateway = LivePicacgFavoritesGateway,
    private val signedIn: () -> Boolean = { PicacgRepository.signedIn() },
    private val gidText: suspend (gid: Long) -> String? = { EhDB.gidTextOf(SiteKey.PICACG, it) },
) : SourceFavorites {

    override val source: String = SiteKey.PICACG

    override suspend fun isFavorite(galleryId: Long, extra: String?): Boolean {
        requireSignedIn()
        val id = idOf(galleryId, extra)
        return call { gateway.state(id) }
    }

    override suspend fun add(galleryId: Long, title: String, extra: String?): Boolean {
        requireSignedIn()
        val id = idOf(galleryId, extra)
        return call {
            gateway.set(id, favorite = true)
            gateway.state(id)
        }
    }

    override suspend fun remove(galleryId: Long, extra: String?): Boolean {
        requireSignedIn()
        val id = idOf(galleryId, extra)
        return call {
            gateway.set(id, favorite = false)
            !gateway.state(id)
        }
    }

    override suspend fun list(page: Int): List<FavoriteItem> {
        requireSignedIn()
        val safePage = page.coerceAtLeast(1)
        return call {
            gateway.page(safePage).map { (id, title) ->
                FavoriteItem(
                    galleryId = runCatching { PicacgId.toLongGid(id) }.getOrDefault(0L),
                    title = title,
                    extra = id,
                )
            }
        }
    }

    private suspend fun idOf(galleryId: Long, extra: String?): String {
        extra?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        gidText(galleryId)?.takeIf { it.isNotBlank() }?.let { return it }
        throw FavoritesRequestException(
            source,
            "哔咔收藏需要完整 id：extra 没带，库里也查不到 gid=$galleryId 的 GID_TEXT",
        )
    }

    private fun requireSignedIn() {
        if (!signedIn()) throw FavoritesNotSignedInException(source, "哔咔还没登录")
    }

    private suspend fun <T> call(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: FavoritesNotSignedInException) {
        throw e
    } catch (e: FavoritesRequestException) {
        throw e
    } catch (e: Throwable) {
        throw FavoritesRequestException(source, "哔咔收藏请求失败：${e.message ?: e.javaClass.simpleName}", e)
    }
}

/** 收藏接口缝：生产走 [PicacgRepository.source]，单测塞假的。 */
interface PicacgFavoritesGateway {
    suspend fun state(fullId: String): Boolean
    suspend fun set(fullId: String, favorite: Boolean)

    /** @return (完整 id, 标题)，[page] 从 1 开始 */
    suspend fun page(page: Int): List<Pair<String, String>>
}

object LivePicacgFavoritesGateway : PicacgFavoritesGateway {

    override suspend fun state(fullId: String): Boolean = PicacgRepository.source().favoriteState(fullId)

    override suspend fun set(fullId: String, favorite: Boolean) {
        PicacgRepository.source().setFavorite(fullId, favorite)
    }

    /** 接口是 0 基页号，这里统一吃 1 基。 */
    override suspend fun page(page: Int): List<Pair<String, String>> = PicacgRepository.source().favorites(page - 1).galleries.map { it.id to it.title }
}
