package com.hippo.ehviewer.picacg

import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.model.GalleryInfo.Companion.NOT_FAVORITED
import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.source.picacg.PicacgId

/**
 * 源侧详情 → `GALLERIES` 表的最小行（picacg 专用）。
 *
 * 和 M1 的 `sourceGalleryEntity` 的区别只有一处：picacg 的 id 是 24 位十六进制，
 * `gid` 填 60 bit 前缀、**`gidText` 填完整 id**（下载任务、跳详情、发请求都读它）。
 * 其它源的 id 是纯数字，走原来的那个函数就行。
 *
 * `DOWNLOADS` / `PROGRESS` 都有指向 `GALLERIES(SITE, GID)` 的外键，不先落这一行，
 * 建下载任务会直接 `SQLiteConstraintException`（hitomi 那轮踩过）。
 */
fun picacgGalleryEntity(detail: SourceGalleryDetail): GalleryEntity {
    val gallery = detail.gallery
    val gid = PicacgId.toLongGid(gallery.id)
    val pages = detail.pages.size.takeIf { it > 0 } ?: gallery.pageCount
    return GalleryEntity(
        gid = gid,
        token = gallery.id,
        title = gallery.title.ifBlank { "picacg $gid" },
        titleJpn = null,
        thumbKey = null,
        category = 0,
        posted = null,
        uploader = null,
        rating = 0f,
        simpleTags = gallery.tags.map { "${it.namespace}:${it.name}" }.takeIf { it.isNotEmpty() },
        pages = pages.coerceAtLeast(0),
        simpleLanguage = null,
        favoriteSlot = NOT_FAVORITED,
        site = SiteKey.PICACG,
        gidText = gallery.id,
    )
}
