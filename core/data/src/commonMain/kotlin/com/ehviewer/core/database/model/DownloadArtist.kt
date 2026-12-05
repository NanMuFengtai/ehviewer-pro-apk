package com.ehviewer.core.database.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import com.ehviewer.core.model.SiteKey

@Entity(
    tableName = "DOWNLOAD_ARTISTS",
    primaryKeys = ["SITE", "GID", "ARTIST"],
    foreignKeys = [
        ForeignKey(
            entity = DownloadEntity::class,
            parentColumns = ["SITE", "GID"],
            childColumns = ["SITE", "GID"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class DownloadArtist(
    @ColumnInfo(name = "SITE")
    val site: String = SiteKey.EH,

    @ColumnInfo(name = "GID")
    val gid: Long,

    @ColumnInfo(name = "ARTIST")
    val artist: String,
) {
    companion object {
        fun from(site: String, gid: Long, artists: Iterable<String>) = artists.map { DownloadArtist(site = site, gid = gid, artist = it) }
    }
}
