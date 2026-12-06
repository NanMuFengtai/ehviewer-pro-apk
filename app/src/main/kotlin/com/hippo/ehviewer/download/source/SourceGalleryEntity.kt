package com.hippo.ehviewer.download.source

import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.model.GalleryInfo.Companion.NOT_FAVORITED
import com.ehviewer.core.source.SourceGallery

/**
 * 源侧模型 → `GALLERIES` 表的最小行。
 *
 * 为什么需要它：`DOWNLOADS`、`PROGRESS` 都有指向 `GALLERIES(SITE, GID)` 的外键，
 * 非 E 站的本子不先落一行元数据，建下载任务/写进度都会抛 `SQLiteConstraintException`。
 *
 * 只写渲染列表和 CBZ 需要的字段，其余留空；等真正从网络刷新详情时再补。
 * gid 不是数字的源（比如假数据里的 `fake-recommend-N`）返回 null：这张表的主键是 Long，
 * 这类 id 目前接不了下载，调用方当「暂不支持」处理。
 */
fun sourceGalleryEntity(site: String, gallery: SourceGallery, pages: Int = 0): GalleryEntity? {
    val gid = gallery.id.toLongOrNull() ?: return null
    return GalleryEntity(
        gid = gid,
        token = gallery.id,
        title = gallery.title.ifBlank { "$site #$gid" },
        titleJpn = null,
        thumbKey = null,
        category = 0,
        posted = null,
        uploader = null,
        rating = 0f,
        simpleTags = gallery.tags.map { "${it.namespace}:${it.name}" }.takeIf { it.isNotEmpty() },
        pages = if (pages > 0) pages else gallery.pageCount.coerceAtLeast(0),
        simpleLanguage = null,
        favoriteSlot = NOT_FAVORITED,
        site = site,
    )
}
