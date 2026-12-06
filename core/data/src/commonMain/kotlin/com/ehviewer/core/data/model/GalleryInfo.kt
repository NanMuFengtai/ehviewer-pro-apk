package com.ehviewer.core.data.model

import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryDetail
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.util.unreachable

fun GalleryInfo.findBaseInfo(): BaseGalleryInfo = when (this) {
    is BaseGalleryInfo -> this
    is GalleryDetail -> galleryInfo
    else -> unreachable()
}

fun GalleryInfo.asGalleryDetail(): GalleryDetail? = this as? GalleryDetail

fun GalleryInfo.asEntity() = this as? GalleryEntity ?: toEntitySnapshot()

fun GalleryInfo.toEntitySnapshot() = GalleryEntity(
    // site 必须跟着走：漏了它，非 E 站的画廊一落库就会被归到 E 站（主键里带 SITE）
    site = site,
    gid = gid,
    token = token,
    title = title,
    titleJpn = titleJpn,
    thumbKey = thumbKey,
    category = category,
    posted = posted,
    uploader = uploader,
    rating = rating,
    simpleTags = simpleTags?.toList(),
    pages = pages,
    simpleLanguage = simpleLanguage,
    favoriteSlot = favoriteSlot,
    localFavorited = localFavorited,
    gidText = gidText,
)

/**
 * 写回 `GALLERIES` 时 `GID_TEXT` 取哪个。
 *
 * 规则：**快照里的值优先，但快照没带（null）时用库里已有的**。
 *
 * 为什么需要：很多写回路径手里只有一份 `GalleryInfo` 快照（历史、收藏、WebDAV 同步的旧
 * payload），这些快照从来不带 `gidText`——直接 upsert 会把 picacg 那行的完整 id 洗成 NULL，
 * 下载任务和跳详情就拿不回真实 id 了（5560 上出现过一次）。
 */
fun mergedGidText(incoming: String?, existing: String?): String? = incoming ?: existing
