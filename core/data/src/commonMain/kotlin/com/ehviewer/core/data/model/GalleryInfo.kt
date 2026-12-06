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
