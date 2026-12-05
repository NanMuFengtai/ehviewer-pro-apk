package com.ehviewer.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import com.ehviewer.core.database.model.ExportJobEntity

@Dao
interface ExportJobDao {
    @Insert
    suspend fun insert(job: ExportJobEntity): Long

    @Upsert
    suspend fun upsert(job: ExportJobEntity)

    @Query("SELECT * FROM EXPORT_JOB WHERE _id = :id")
    suspend fun load(id: Long): ExportJobEntity?

    @Query("SELECT * FROM EXPORT_JOB ORDER BY UPDATED_AT DESC LIMIT :limit")
    suspend fun recent(limit: Int = 5): List<ExportJobEntity>

    @Query("SELECT * FROM EXPORT_JOB")
    suspend fun list(): List<ExportJobEntity>

    @Query("DELETE FROM EXPORT_JOB WHERE _id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM EXPORT_JOB")
    suspend fun deleteAll()
}
