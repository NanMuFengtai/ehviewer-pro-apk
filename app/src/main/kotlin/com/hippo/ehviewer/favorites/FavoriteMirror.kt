package com.hippo.ehviewer.favorites

import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Sites
import com.hippo.ehviewer.util.AppLog

private const val TAG = "FavoriteMirror"

/**
 * 收藏双写：站内一份 + 本地一份。
 *
 * 为什么要本地那份：站内收藏会掉（cookie 过期、站点改版、被删），掉了用户就什么都没了；
 * 而且合并收藏页要跨六个源，只有本地这份是天然带站点标记的。
 *
 * 约定：**本地镜像失败不影响站内结果**，只记一行日志——不能因为写本地失败就把
 * 「已经收藏成功」报成失败。
 */
object FavoriteMirror {

    suspend fun onFavorited(
        site: Int,
        gid: Long,
        gidText: String?,
        title: String,
        thumbKey: String?,
    ) {
        runCatching {
            EhDB.mirrorLocalFavorite(
                site = Sites.keyOf(site),
                gid = gid,
                gidText = gidText,
                title = title,
                thumbKey = thumbKey,
            )
        }.onFailure { AppLog.w(TAG, "本地镜像写入失败 site=$site gid=$gid", it) }
    }

    suspend fun onUnfavorited(site: Int, gid: Long) {
        runCatching {
            EhDB.unmirrorLocalFavorite(Sites.keyOf(site), gid)
        }.onFailure { AppLog.w(TAG, "本地镜像清理失败 site=$site gid=$gid", it) }
    }
}
