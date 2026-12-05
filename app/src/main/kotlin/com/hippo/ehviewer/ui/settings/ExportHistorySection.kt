package com.hippo.ehviewer.ui.settings

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.ehviewer.core.database.model.ExportJobEntity
import com.ehviewer.core.database.model.ExportJobState
import com.ehviewer.core.export.ExportSnapshot
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.export.ExportRunner
import com.hippo.ehviewer.export.ExportWorker
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/**
 * 导出记录：最近几次批量导出，能看结果、能重试没成功的那些。
 *
 * 放在下载设置里而不是做成独立页面：一屏放得下，也不值得为它加一条导航。
 */
@Composable
fun ExportHistorySection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val json = Json { ignoreUnknownKeys = true }
    val jobs by produceState<List<ExportJobEntity>>(initialValue = emptyList()) {
        value = runCatching { EhDB.recentExportJobs(5) }.getOrDefault(emptyList())
    }

    if (jobs.isEmpty()) return

    Preference(title = "导出记录", summary = "最近 ${jobs.size} 次批量导出，点一条可以重试没成功的")

    jobs.forEach { job ->
        val snapshot = runCatching { json.decodeFromString<ExportSnapshot>(job.itemsJson) }.getOrNull()
        val total = snapshot?.items?.size ?: 0
        val done = snapshot?.items?.count { it.state == com.ehviewer.core.export.ExportItemState.DONE } ?: 0
        val failed = snapshot?.items?.count { it.state == com.ehviewer.core.export.ExportItemState.FAILED } ?: 0
        val skipped = snapshot?.items?.count { it.state == com.ehviewer.core.export.ExportItemState.SKIPPED } ?: 0
        val stateText = when (job.state) {
            ExportJobState.RUNNING -> "进行中"
            ExportJobState.CANCELLED -> "已取消"
            else -> "已完成"
        }
        val target = runCatching { Uri.parse(job.targetUri).lastPathSegment }.getOrNull().orEmpty()
        Preference(
            title = "$stateText · $done/$total 本",
            summary = buildString {
                append(target)
                if (skipped > 0) append(" · 跳过 $skipped")
                if (failed > 0) append(" · 失败 $failed")
            },
        ) {
            if (done == total && failed == 0) return@Preference
            scope.launch {
                val retried = ExportRunner.prepareRetry(job)
                ExportWorker.enqueue(context, retried.id)
            }
        }
    }
}
