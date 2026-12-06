package com.ehviewer.core.database.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Ignore
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.model.SiteKey
import kotlin.time.Clock

interface AbstractDownloadInfo {
    var state: Int
    var legacy: Int
    var time: Long
    var label: String?
    var speed: Long
    var remaining: Long
    var finished: Int
    var downloaded: Int
    var total: Int
}

@Entity(
    tableName = "DOWNLOADS",
    primaryKeys = ["SITE", "GID"],
    foreignKeys = [
        ForeignKey(
            entity = GalleryEntity::class,
            parentColumns = ["SITE", "GID"],
            childColumns = ["SITE", "GID"],
        ),
        ForeignKey(
            entity = DownloadLabel::class,
            parentColumns = ["LABEL"],
            childColumns = ["LABEL"],
            onDelete = ForeignKey.SET_NULL,
            onUpdate = ForeignKey.CASCADE,
        ),
    ],
)
data class DownloadEntity(
    @ColumnInfo(name = "GID")
    var gid: Long = 0,

    @ColumnInfo(name = "STATE")
    override var state: Int = 0,

    @ColumnInfo(name = "LEGACY")
    override var legacy: Int = 0,

    @ColumnInfo(name = "TIME")
    override var time: Long = Clock.System.now().toEpochMilliseconds(),

    @ColumnInfo(name = "LABEL", index = true)
    override var label: String? = null,

    @ColumnInfo(name = "SITE")
    var site: String = SiteKey.EH,

    /** 同 [GalleryEntity.gidText]：picacg 的完整 id，其它源为 NULL。见 v27 迁移。 */
    @ColumnInfo(name = "GID_TEXT")
    var gidText: String? = null,

    @Ignore
    override var speed: Long = 0,

    @Ignore
    override var remaining: Long = 0,

    @Ignore
    override var finished: Int = 0,

    @Ignore
    override var downloaded: Int = 0,

    @Ignore
    override var total: Int = 0,
) : AbstractDownloadInfo

/**
 * 下载条目 + 画廊元数据 + 目录名 + 画师，给 UI 用的聚合模型。
 *
 * 为什么不用 Room 的 `@Relation`：Room 2.8 的 `@Relation` 只支持**单列**外键
 * （`parentColumn`/`entityColumn` 都是 `String`，没有数组形式）。`GALLERIES` 的主键是
 * `(SITE, GID)`，如果按 `GID` 单列关联，E 站 gid=123 和 hitomi gid=123 会各配出对方的数据——
 * 正是这次迁移要消灭的串站。所以改成「DAO 查扁平行 → 这里按 (site, gid) 组装」。
 */
data class DownloadInfo(
    val galleryInfo: GalleryEntity,

    val dirname: String?,

    var artistInfoList: List<DownloadArtist> = emptyList(),

    val downloadInfo: DownloadEntity = DownloadEntity(
        gid = galleryInfo.gid,
        site = galleryInfo.site,
        // 字符串主键要跟着元数据走：picacg 的完整 id 存在 GALLERIES.GID_TEXT，
        // 下载任务/断点续传/重启后组装都靠它，掉成 null 就会拿 60 bit 前缀当 id 去请求
        gidText = galleryInfo.gidText,
    ),
) : GalleryInfo by galleryInfo, AbstractDownloadInfo by downloadInfo {
    var archiving: Boolean = false

    /** 字符串主键：picacg 的完整 id；其它源为 NULL（用 [gid] 就够了）。 */
    override val gidText: String? get() = galleryInfo.gidText

    val archiveFailed get() = state == STATE_FAILED && legacy == 0

    companion object {
        const val STATE_INVALID = -1
        const val STATE_NONE = 0
        const val STATE_WAIT = 1
        const val STATE_DOWNLOAD = 2
        const val STATE_FINISH = 3
        const val STATE_FAILED = 4
    }
}

/**
 * `DOWNLOADS` + `DOWNLOAD_DIRNAME` 的扁平行，只给 DAO 用。
 *
 * 不用 `@Embedded DownloadEntity` 是为了让这块完全不依赖 Room 的嵌套映射规则，
 * 七个字段手写一遍换取「编译期就能确认对不对」。
 */
data class DownloadRow(
    @ColumnInfo(name = "SITE") val site: String,
    @ColumnInfo(name = "GID") val gid: Long,
    @ColumnInfo(name = "GID_TEXT") val gidText: String?,
    @ColumnInfo(name = "STATE") val state: Int,
    @ColumnInfo(name = "LEGACY") val legacy: Int,
    @ColumnInfo(name = "TIME") val time: Long,
    @ColumnInfo(name = "LABEL") val label: String?,
    @ColumnInfo(name = "DIRNAME") val dirname: String?,
) {
    fun toEntity() = DownloadEntity(
        gid = gid,
        state = state,
        legacy = legacy,
        time = time,
        label = label,
        site = site,
        gidText = gidText,
    )
}

val DownloadInfo.artists: List<String>
    get() = artistInfoList.map { it.artist }
