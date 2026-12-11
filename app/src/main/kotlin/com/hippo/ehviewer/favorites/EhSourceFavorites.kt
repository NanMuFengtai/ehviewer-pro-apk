package com.hippo.ehviewer.favorites

import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.SiteKey
import com.hippo.ehviewer.EhDB

/**
 * E 站的「站内收藏」。
 *
 * E 站这边没有单独的站内收藏接口可调（网络收藏夹是 `EhEngine` 那套槽位，属于另一个概念），
 * 用户说的「站内」在 EH 上就等于本地那张 `LOCAL_FAVORITES` 表，所以这里直接操作它：
 * 重复 add 是幂等的，remove 之后再 add 也能回来。
 *
 * 注意 `remove` 走的是 `EhDB.removeLocalFavorites`，它顺手清理只在收藏里出现过的 `GALLERIES` 行，
 * 和用户在收藏页里点「移除」的行为完全一致。
 */
class EhSourceFavorites(
    private val store: EhFavoriteStore = EhDbFavoriteStore,
) : SourceFavorites {

    override val source: String = SiteKey.EH

    override suspend fun isFavorite(galleryId: Long, extra: String?): Boolean = store.contains(galleryId)

    override suspend fun add(galleryId: Long, title: String, extra: String?): Boolean {
        store.put(galleryId, title, extra)
        return store.contains(galleryId)
    }

    override suspend fun remove(galleryId: Long, extra: String?): Boolean {
        store.remove(galleryId, extra)
        return !store.contains(galleryId)
    }

    override suspend fun list(page: Int): List<FavoriteItem> {
        val safePage = page.coerceAtLeast(1)
        return store.page(offset = (safePage - 1) * PAGE_SIZE, limit = PAGE_SIZE)
    }

    companion object {
        /** 本地表没有「每页多少条」的概念，统一按 50 条一页切。 */
        const val PAGE_SIZE = 50
    }
}

/**
 * EH 收藏的存储缝：生产走 [EhDbFavoriteStore]，单测塞假的，不用起真库。
 */
interface EhFavoriteStore {
    suspend fun contains(galleryId: Long): Boolean
    suspend fun put(galleryId: Long, title: String, token: String?)
    suspend fun remove(galleryId: Long, token: String?)
    suspend fun page(offset: Int, limit: Int): List<FavoriteItem>
}

/** 生产实现：全部走 [EhDB] 现有方法，不新开表、不写第二条收藏路径。 */
object EhDbFavoriteStore : EhFavoriteStore {

    override suspend fun contains(galleryId: Long): Boolean = EhDB.containLocalFavorites(SiteKey.EH, galleryId)

    override suspend fun put(galleryId: Long, title: String, token: String?) {
        EhDB.putLocalFavorites(
            BaseGalleryInfo(
                site = SiteKey.EH,
                gid = galleryId,
                token = token.orEmpty(),
                title = title.ifBlank { "EH $galleryId" },
            ),
        )
    }

    /** 删除只需要 `(site, gid)`，这里不带标题是为了不拿假标题去覆盖页面上的真实标题。 */
    override suspend fun remove(galleryId: Long, token: String?) {
        EhDB.removeLocalFavorites(
            BaseGalleryInfo(site = SiteKey.EH, gid = galleryId, token = token.orEmpty()),
        )
    }

    override suspend fun page(offset: Int, limit: Int): List<FavoriteItem> = EhDB.localFavoritesPage(SiteKey.EH, limit = limit, offset = offset).map {
        FavoriteItem(
            galleryId = it.gid,
            title = it.title.orEmpty(),
            extra = it.token.takeIf { token -> token.isNotBlank() },
        )
    }
}
