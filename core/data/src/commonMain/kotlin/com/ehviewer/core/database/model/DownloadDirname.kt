package com.ehviewer.core.database.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import com.ehviewer.core.model.SiteKey

@Entity(tableName = "DOWNLOAD_DIRNAME", primaryKeys = ["SITE", "GID"])
data class DownloadDirname(
    @ColumnInfo(name = "SITE")
    val site: String = SiteKey.EH,

    @ColumnInfo(name = "GID")
    val gid: Long,

    @ColumnInfo(name = "DIRNAME")
    val dirname: String,
)
