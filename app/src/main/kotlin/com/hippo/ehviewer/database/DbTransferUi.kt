package com.hippo.ehviewer.database

import com.ehviewer.core.database.DbImportGuard
import java.time.LocalDateTime

/**
 * 导出数据库时用的文件名：`ehviewer-20261207-205908.db`。
 *
 * 带秒是因为同一分钟内点两次不该互相覆盖；不带路径，路径由调用方决定。
 */
fun databaseExportFileName(at: LocalDateTime): String = buildString {
    append("ehviewer-")
    append("%04d%02d%02d".format(at.year, at.monthValue, at.dayOfMonth))
    append("-")
    append("%02d%02d%02d".format(at.hour, at.minute, at.second))
    append(".db")
}

/** 选中的备份文件里读出来的东西，给用户看、给闸门判。 */
data class ImportCandidateInfo(
    val schemaVersion: Int,
    val rows: Int,
    val tables: Map<String, Int>,
)

/** 确认页要显示的两行：能不能用，以及为什么。 */
data class ImportCandidateVerdict(
    val allowed: Boolean,
    val title: String,
    val detail: String,
)

/**
 * 把候选库信息翻成给用户看的一句话。
 *
 * 两件事必须说清楚：**这是哪个版本导出来的**（旧 App 导新库会丢数据），
 * 以及**里面有多少条记录**（让用户在覆盖前有个数量上的概念）。
 * 空库要额外提醒一句——导入空库等于清空。
 */
fun evaluateImportCandidate(info: ImportCandidateInfo, currentVersion: Int): ImportCandidateVerdict {
    val decision = DbImportGuard.check(info.schemaVersion, currentVersion)
    if (!decision.allowed) {
        // 「不能用」之后必须跟一句「那该怎么办」：读不出版本该换文件，
        // 版本过新该先升级 App——两件事用户做的动作完全不同。
        val nextStep = when {
            info.schemaVersion <= 0 -> "换一个由本 App 导出的 .db 文件"
            info.schemaVersion > currentVersion -> "先把 App 更新到 v${info.schemaVersion} 或更高版本，再导入"
            else -> "换一个备份文件"
        }
        return ImportCandidateVerdict(
            allowed = false,
            title = "这个备份不能用",
            detail = "${decision.reason ?: "备份文件不可导入"}；$nextStep",
        )
    }
    return ImportCandidateVerdict(
        allowed = true,
        title = "来自 v${info.schemaVersion} 的备份",
        detail = buildString {
            append("共 ")
            append(info.rows)
            append(" 条记录")
            if (info.rows == 0) {
                append("；这是一份空库，导入后当前数据会全部消失")
            }
        },
    )
}
