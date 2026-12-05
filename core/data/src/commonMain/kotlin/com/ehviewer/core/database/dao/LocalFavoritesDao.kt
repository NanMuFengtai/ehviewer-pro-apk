package com.ehviewer.core.database.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.database.model.LocalFavoriteInfo
import kotlinx.coroutines.flow.Flow

@Dao
interface LocalFavoritesDao {
    @Query("SELECT COUNT(*) FROM LOCAL_FAVORITES")
    fun count(): Flow<Int>

    @Query("SELECT COUNT(*) FROM LOCAL_FAVORITES WHERE SITE = :site")
    fun count(site: String): Flow<Int>

    @Query("SELECT LOCAL_FAVORITES.* FROM LOCAL_FAVORITES JOIN GALLERIES USING(SITE, GID) ORDER BY TIME")
    suspend fun list(): List<LocalFavoriteInfo>

    @Query("SELECT GALLERIES.* FROM LOCAL_FAVORITES JOIN GALLERIES USING(SITE, GID) WHERE GALLERIES.SITE = :site ORDER BY TIME DESC")
    fun joinListLazy(site: String): PagingSource<Int, GalleryEntity>

    @Query(
        """SELECT GALLERIES.* FROM LOCAL_FAVORITES JOIN GALLERIES USING(SITE, GID)
        JOIN GALLERIES_FTS ON GALLERIES.rowid = docid
        WHERE GALLERIES.SITE = :site AND GALLERIES_FTS MATCH :title ORDER BY TIME DESC""",
    )
    fun joinListLazy(site: String, title: String): PagingSource<Int, GalleryEntity>

    @Query("SELECT GALLERIES.* FROM LOCAL_FAVORITES JOIN GALLERIES USING(SITE, GID) WHERE GALLERIES.SITE = :site ORDER BY RANDOM() LIMIT 1")
    suspend fun random(site: String): GalleryEntity?

    @Query("SELECT EXISTS(SELECT * FROM LOCAL_FAVORITES WHERE SITE = :site AND GID = :gid)")
    suspend fun contains(site: String, gid: Long): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnore(localFavorites: List<LocalFavoriteInfo>)

    @Upsert
    suspend fun upsert(t: LocalFavoriteInfo)

    @Query("DELETE FROM LOCAL_FAVORITES WHERE SITE = :site AND GID = :gid")
    suspend fun deleteByKey(site: String, gid: Long)
}
