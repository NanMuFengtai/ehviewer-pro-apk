package com.ehviewer.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.ehviewer.core.database.model.ProgressInfo
import kotlinx.coroutines.flow.Flow

@Dao
interface ProgressDao {
    @Query("SELECT IFNULL(PAGE, 0) FROM PROGRESS WHERE SITE = :site AND GID = :gid")
    suspend fun getPage(site: String, gid: Long): Int

    @Query("SELECT IFNULL(PAGE, 0) FROM PROGRESS WHERE SITE = :site AND GID = :gid")
    fun getPageFlow(site: String, gid: Long): Flow<Int>

    @Query("SELECT * FROM PROGRESS")
    suspend fun list(): List<ProgressInfo>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnore(progress: List<ProgressInfo>)

    @Upsert
    suspend fun upsert(progress: ProgressInfo)

    @Query("DELETE FROM PROGRESS")
    suspend fun deleteAll()

    @Query("DELETE FROM PROGRESS WHERE SITE = :site AND GID = :gid")
    suspend fun delete(site: String, gid: Long)
}
