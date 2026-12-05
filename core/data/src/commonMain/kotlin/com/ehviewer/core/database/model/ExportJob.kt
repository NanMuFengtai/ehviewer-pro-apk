package com.ehviewer.core.database.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 一次批量导出任务。
 *
 * 队列状态整体塞进 [itemsJson]（[com.ehviewer.core.export.ExportSnapshots] 的 JSON）而不是
 * 一条目一行表：导出的条目生命周期极短、只在任务期间被读写，拆表除了多一次 join 没别的好处，
 * 还得多写一个迁移。任务结束后这行就是「导出记录」，留着给用户重试与回看。
 */
@Entity(tableName = "EXPORT_JOB")
data class ExportJobEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "_id")
    val id: Long = 0,

    /** 目标目录的 SAF tree URI（已 takePersistableUriPermission） */
    @ColumnInfo(name = "TARGET_URI")
    val targetUri: String,

    /** 同名冲突策略，见 [com.ehviewer.core.export.ConflictPolicy] */
    @ColumnInfo(name = "POLICY")
    val policy: Int,

    /** [ExportJobState] */
    @ColumnInfo(name = "STATE")
    val state: Int,

    /** 队列快照 JSON */
    @ColumnInfo(name = "ITEMS_JSON")
    val itemsJson: String,

    @ColumnInfo(name = "CREATED_AT")
    val createdAt: Long,

    @ColumnInfo(name = "UPDATED_AT")
    val updatedAt: Long,
)

object ExportJobState {
    const val RUNNING = 0
    const val FINISHED = 1
    const val CANCELLED = 2
}
