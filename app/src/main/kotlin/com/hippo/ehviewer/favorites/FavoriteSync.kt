package com.hippo.ehviewer.favorites

import com.ehviewer.core.model.SiteKey
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.data.FavListUrlBuilder
import com.hippo.ehviewer.util.AppLog

private const val TAG = "FavoriteSync"

/**
 * 从各站的「站内收藏」拉一遍，写进本地镜像，让合并收藏页看到历史收藏。
 *
 * 为什么要它：双写只对**新**收藏生效，用户之前收藏的几百本还躺在站内；
 * 合并页如果只读本地镜像，老账号点进去是空的——那就不叫合并了。
 *
 * 口径：
 * - E 站：走网络收藏夹（`EhEngine.getFavorites`），一次 50 本，最多翻 [MAX_EH_PAGES] 页；
 * - nhentai / 哔咔 / 禁漫：走 `SourceFavorites.list(page)`，每站最多 [MAX_REMOTE_PAGES] 页；
 * - 任何一个源失败**只跳过这个源**，其它源照常同步——不能因为哔咔没登录就整页失败。
 * - 只写本地，不反向改站内（避免把本地测试数据灌回账号）。
 */
object FavoriteSync {

    private const val MAX_EH_PAGES = 10
    private const val MAX_REMOTE_PAGES = 3

    data class Result(
        val imported: Int,
        val failedSources: List<String>,
    )

    suspend fun syncAll(): Result {
        var imported = 0
        val failed = mutableListOf<String>()

        runCatching { syncEh() }
            .onSuccess { imported += it }
            .onFailure {
                failed += SiteKey.EH
                AppLog.w(TAG, "E 站收藏同步失败", it)
            }

        SourceFavoritesRegistry.all().forEach { favorites ->
            runCatching { syncRemote(favorites) }
                .onSuccess { imported += it }
                .onFailure {
                    failed += favorites.source
                    AppLog.w(TAG, "${favorites.source} 收藏同步失败", it)
                }
        }
        return Result(imported = imported, failedSources = failed)
    }

    private suspend fun syncEh(): Int {
        if (!Settings.hasSignedIn.value) return 0
        var count = 0
        var url = FavListUrlBuilder(favCat = FavListUrlBuilder.FAV_CAT_ALL).build()
        repeat(MAX_EH_PAGES) {
            val result = EhEngine.getFavorites(url)
            result.galleryInfoList.forEach { info ->
                EhDB.mirrorLocalFavorite(
                    site = SiteKey.EH,
                    gid = info.gid,
                    gidText = info.gidText,
                    title = info.title.orEmpty(),
                    thumbKey = info.thumbKey,
                )
                count++
            }
            val next = result.next ?: return count
            url = FavListUrlBuilder(favCat = FavListUrlBuilder.FAV_CAT_ALL)
                .apply { setIndex(next, isNext = true) }
                .build()
        }
        return count
    }

    private suspend fun syncRemote(favorites: SourceFavorites): Int {
        var count = 0
        for (page in 1..MAX_REMOTE_PAGES) {
            val items = favorites.list(page)
            if (items.isEmpty()) break
            items.forEach { item ->
                EhDB.mirrorLocalFavorite(
                    site = favorites.source,
                    gid = item.galleryId,
                    gidText = item.extra,
                    title = item.title,
                    thumbKey = null,
                )
                count++
            }
            // 站点一页固定 50（EH 内部）；不满一页说明到底了
            if (items.size < 50) break
        }
        return count
    }
}
