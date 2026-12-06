package com.ehviewer.core.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.MapColumn
import androidx.room.Query
import androidx.room.RoomWarnings
import androidx.room.Update
import androidx.room.Upsert
import com.ehviewer.core.database.model.DownloadArtist
import com.ehviewer.core.database.model.DownloadEntity
import com.ehviewer.core.database.model.DownloadRow
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadsDao {
    // https://issuetracker.google.com/327583152
    @Suppress("ktlint:standard:annotation", RoomWarnings.UNNECESSARY_NULLABILITY_IN_DAO_RETURN_TYPE)
    @Query("SELECT LABEL, COUNT(*) AS COUNT FROM DOWNLOADS LEFT JOIN DOWNLOAD_LABELS USING(LABEL) GROUP BY LABEL")
    fun countByLabel(): Flow<Map<@MapColumn("LABEL") String?, @MapColumn("COUNT") Int>>

    @Suppress("ktlint:standard:annotation", RoomWarnings.UNNECESSARY_NULLABILITY_IN_DAO_RETURN_TYPE)
    @Query("SELECT ARTIST, COUNT(*) AS COUNT FROM DOWNLOADS LEFT JOIN DOWNLOAD_ARTISTS USING(SITE, GID) GROUP BY ARTIST ORDER BY COUNT DESC, ARTIST")
    fun countByArtist(): Flow<Map<@MapColumn("ARTIST") String?, @MapColumn("COUNT") Int>>

    @Query("SELECT * FROM DOWNLOADS ORDER BY TIME")
    suspend fun list(): List<DownloadEntity>

    /**
     * 扁平行：DOWNLOADS 的全部列 + 目录名。
     *
     * 这里刻意不做成 Room 的 `@Relation`（它只支持单列关联，见 DownloadInfo 的注释），
     * 组装成 [com.ehviewer.core.database.model.DownloadInfo] 由 EhDB 负责。
     */
    @Query(
        """SELECT DOWNLOADS.SITE AS SITE, DOWNLOADS.GID AS GID, DOWNLOADS.GID_TEXT AS GID_TEXT,
        DOWNLOADS.STATE AS STATE,
        DOWNLOADS.LEGACY AS LEGACY, DOWNLOADS.TIME AS TIME, DOWNLOADS.LABEL AS LABEL,
        DOWNLOAD_DIRNAME.DIRNAME AS DIRNAME
        FROM DOWNLOADS
        LEFT JOIN DOWNLOAD_DIRNAME ON DOWNLOAD_DIRNAME.SITE = DOWNLOADS.SITE AND DOWNLOAD_DIRNAME.GID = DOWNLOADS.GID
        ORDER BY DOWNLOADS.TIME DESC""",
    )
    suspend fun rows(): List<DownloadRow>

    @Query("SELECT * FROM DOWNLOAD_ARTISTS")
    suspend fun allArtists(): List<DownloadArtist>

    @Update
    suspend fun update(downloadInfo: List<DownloadEntity>)

    @Insert
    suspend fun insert(downloadInfo: List<DownloadEntity>)

    @Upsert
    suspend fun upsert(t: DownloadEntity)

    @Delete
    suspend fun delete(downloadInfo: DownloadEntity)

    @Delete
    suspend fun delete(downloadInfo: List<DownloadEntity>)
}
