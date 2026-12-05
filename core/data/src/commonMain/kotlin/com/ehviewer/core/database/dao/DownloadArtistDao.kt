package com.ehviewer.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.ehviewer.core.database.model.DownloadArtist

@Dao
interface DownloadArtistDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnore(downloadArtists: List<DownloadArtist>)

    @Query("DELETE FROM DOWNLOAD_ARTISTS WHERE SITE = :site AND GID = :gid")
    suspend fun deleteByGid(site: String, gid: Long)

    @Query("SELECT * FROM DOWNLOAD_ARTISTS")
    suspend fun list(): List<DownloadArtist>
}
