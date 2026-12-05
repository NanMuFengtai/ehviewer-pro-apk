package com.ehviewer.core.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import com.ehviewer.core.database.model.GalleryEntity

@Dao
interface GalleryDao {
    @Query("SELECT * FROM GALLERIES WHERE SITE = :site AND GID = :gid")
    suspend fun load(site: String, gid: Long): GalleryEntity?

    @Query("SELECT * FROM GALLERIES")
    suspend fun list(): List<GalleryEntity>

    /** 批量取：同一个站内按 gid 集合查，给下载列表组装用。跨站请分别调用。 */
    @Query("SELECT * FROM GALLERIES WHERE SITE = :site AND GID IN (:gids)")
    suspend fun listByGids(site: String, gids: List<Long>): List<GalleryEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnore(galleryInfoList: List<GalleryEntity>)

    @Update
    suspend fun update(galleryInfo: GalleryEntity)

    @Update
    suspend fun update(galleryInfoList: List<GalleryEntity>)

    @Query("UPDATE GALLERIES SET LOCAL_FAVORITED = :localFavorited WHERE SITE = :site AND GID = :gid")
    suspend fun markLocalFavorited(site: String, gid: Long, localFavorited: Boolean)

    @Query("UPDATE GALLERIES SET PAGES = :pages WHERE SITE = :site AND GID = :gid")
    suspend fun updatePageCount(site: String, gid: Long, pages: Int)

    @Upsert
    suspend fun upsert(galleryInfo: GalleryEntity)

    @Delete
    suspend fun delete(galleryInfo: GalleryEntity)

    @Query("DELETE FROM GALLERIES WHERE SITE = :site AND GID = :gid")
    suspend fun deleteByKey(site: String, gid: Long)
}
