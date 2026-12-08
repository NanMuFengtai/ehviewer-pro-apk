package com.hippo.ehviewer.sync

import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.sync.SyncEntity
import com.ehviewer.core.sync.SyncOp
import com.ehviewer.core.sync.SyncSink
import com.ehviewer.core.sync.SyncSource
import com.ehviewer.core.sync.parseGallerySyncKey
import com.ehviewer.core.sync.syncSlot
import com.hippo.ehviewer.EhDB

/**
 * 把库里的数据变成同步记录，再把合并结果写回库。
 *
 * 每个实体只带「跨设备真正需要」的字段：画廊要标题/页数/标签（另一台设备不联网也能显示收藏列表），
 * 收藏/历史只带时间，进度只带页码。
 */
class EhSyncStore(private val historyLimit: Int) : SyncSource, SyncSink {

    override suspend fun snapshot(entity: String): Map<String, Map<String, Any?>> = when (entity) {
        SyncEntity.GALLERY -> EhDB.syncGalleryRows().associate { gallery ->
            syncSlot(entity, gallery.site, gallery.gid) to galleryPayload(gallery)
        }
        SyncEntity.FAVORITE -> EhDB.syncFavoriteRows().associate { fav ->
            syncSlot(entity, fav.site, fav.gid) to mapOf("time" to fav.time)
        }
        SyncEntity.HISTORY -> EhDB.syncHistoryRows()
            .sortedByDescending { it.time }
            .take(historyLimit)
            .associate { item -> syncSlot(entity, item.site, item.gid) to mapOf("time" to item.time) }
        SyncEntity.PROGRESS -> EhDB.syncProgressRows().associate { item ->
            syncSlot(entity, item.site, item.gid) to mapOf("page" to item.page)
        }
        else -> emptyMap()
    }

    override suspend fun apply(entity: String, live: Map<String, SyncOp>, tombstones: Map<String, SyncOp>) {
        when (entity) {
            SyncEntity.GALLERY -> {
                live.values.forEach { op ->
                    val (site, gid) = parseGallerySyncKey(op.k) ?: return@forEach
                    EhDB.syncUpsertGallery(galleryFromPayload(site, gid, op.d))
                }
                // 画廊不做墓碑删除：删一条画廊会连带删掉别处的收藏/历史/进度外键，
                // 而用户真正会删的是收藏，不是元数据。元数据留着不占什么空间。
            }
            SyncEntity.FAVORITE -> {
                live.values.forEach { op ->
                    val (site, gid) = parseGallerySyncKey(op.k) ?: return@forEach
                    if (!EhDB.syncGalleryExists(site, gid)) return@forEach
                    EhDB.syncPutFavorite(site, gid, op.d.longOf("time"))
                }
                tombstones.values.forEach { op ->
                    val (site, gid) = parseGallerySyncKey(op.k) ?: return@forEach
                    EhDB.syncDeleteFavorite(site, gid)
                }
            }
            SyncEntity.HISTORY -> {
                live.values.forEach { op ->
                    val (site, gid) = parseGallerySyncKey(op.k) ?: return@forEach
                    if (!EhDB.syncGalleryExists(site, gid)) return@forEach
                    EhDB.syncPutHistory(site, gid, op.d.longOf("time"))
                }
                tombstones.values.forEach { op ->
                    val (site, gid) = parseGallerySyncKey(op.k) ?: return@forEach
                    EhDB.syncDeleteHistory(site, gid)
                }
            }
            SyncEntity.PROGRESS -> {
                live.values.forEach { op ->
                    val (site, gid) = parseGallerySyncKey(op.k) ?: return@forEach
                    if (!EhDB.syncGalleryExists(site, gid)) return@forEach
                    EhDB.syncPutProgress(site, gid, op.d.longOf("page").toInt())
                }
                tombstones.values.forEach { op ->
                    val (site, gid) = parseGallerySyncKey(op.k) ?: return@forEach
                    EhDB.syncDeleteProgress(site, gid)
                }
            }
        }
    }

    private fun galleryPayload(gallery: GalleryEntity): Map<String, Any?> = mapOf(
        "token" to gallery.token,
        "title" to gallery.title,
        "titleJpn" to gallery.titleJpn,
        "thumb" to gallery.thumbKey,
        "category" to gallery.category,
        "posted" to gallery.posted,
        "uploader" to gallery.uploader,
        "rating" to gallery.rating,
        "tags" to gallery.simpleTags?.joinToString("\n"),
        "pages" to gallery.pages,
        "language" to gallery.simpleLanguage,
        "favSlot" to gallery.favoriteSlot,
        // picacg 的完整 id：不带的话换设备后拿 60 bit 前缀当 id 去请求，必然 404
        "gidText" to gallery.gidText,
    )

    private fun galleryFromPayload(site: String, gid: Long, payload: kotlinx.serialization.json.JsonObject?) = GalleryEntity(
        gid = gid,
        token = payload.stringOf("token").orEmpty(),
        title = payload.stringOf("title"),
        titleJpn = payload.stringOf("titleJpn"),
        thumbKey = payload.stringOf("thumb"),
        category = payload.longOf("category").toInt(),
        posted = payload.stringOf("posted"),
        uploader = payload.stringOf("uploader"),
        rating = payload.longOf("rating").toFloat(),
        simpleTags = payload.stringOf("tags")?.split("\n")?.filter { it.isNotEmpty() },
        pages = payload.longOf("pages").toInt(),
        simpleLanguage = payload.stringOf("language"),
        favoriteSlot = payload.longOf("favSlot", -2L).toInt(),
        site = site,
        gidText = payload.stringOf("gidText"),
    )
}

/**
 * 从同步 payload 里取字符串。
 *
 * **必须用 `jsonPrimitive.content`**：它负责把 JSON 转义还原（`\"` → `"`、`\\` → `\`）。
 * 这里原来写的是 `toString().trim('"')`——只剥掉外层引号，转义原样留着；下一轮同步把
 * 这个「还带转义」的值再编码一次就又多一层，于是含反斜杠的标签/标题每同步一轮翻一倍，
 * 最终单行 `SIMPLE_TAGS` 涨到 2.35 MB（设备上真实数据），`SELECT * FROM GALLERIES`
 * 撞 CursorWindow 2 MB 上限，整个同步崩死。
 *
 * 修法不是加转义，而是**别自己解码 JSON**：交给序列化库。
 */
internal fun kotlinx.serialization.json.JsonObject?.stringOf(key: String): String? = this?.get(key)?.let {
    when {
        it is kotlinx.serialization.json.JsonNull -> null
        it is kotlinx.serialization.json.JsonPrimitive -> it.content
        else -> it.toString()
    }
}

internal fun kotlinx.serialization.json.JsonObject?.longOf(key: String, default: Long = 0L): Long = this?.get(key)?.let {
    (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() ?: default
} ?: default
