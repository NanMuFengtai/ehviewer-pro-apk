package com.ehviewer.core.database.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import com.ehviewer.core.model.SiteKey

@Entity(
    tableName = "PROGRESS",
    primaryKeys = ["SITE", "GID"],
    foreignKeys = [
        ForeignKey(
            entity = GalleryEntity::class,
            parentColumns = ["SITE", "GID"],
            childColumns = ["SITE", "GID"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
class ProgressInfo(
    @ColumnInfo(name = "SITE")
    val site: String = SiteKey.EH,

    @ColumnInfo(name = "GID")
    val gid: Long,

    @ColumnInfo(name = "PAGE")
    val page: Int,

    /** 同 [GalleryEntity.gidText]：picacg 的完整 id，其它源为 NULL。见 v27 迁移。 */
    @ColumnInfo(name = "GID_TEXT")
    val gidText: String? = null,
)
