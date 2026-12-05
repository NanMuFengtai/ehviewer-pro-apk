package com.ehviewer.core.database.model

import androidx.room.Entity
import androidx.room.ForeignKey
import com.ehviewer.core.model.SiteKey
import kotlin.time.Clock

@Entity(
    tableName = "LOCAL_FAVORITES",
    primaryKeys = ["SITE", "GID"],
    foreignKeys = [
        ForeignKey(
            entity = GalleryEntity::class,
            parentColumns = ["SITE", "GID"],
            childColumns = ["SITE", "GID"],
        ),
    ],
)
class LocalFavoriteInfo(
    site: String = SiteKey.EH,
    gid: Long = 0,
    time: Long = Clock.System.now().toEpochMilliseconds(),
) : TimeInfo(site, gid, time)
