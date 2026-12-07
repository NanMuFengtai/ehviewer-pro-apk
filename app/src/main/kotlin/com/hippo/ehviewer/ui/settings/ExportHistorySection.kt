package com.hippo.ehviewer.ui.settings

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.ehviewer.core.database.model.ExportJobEntity
import com.ehviewer.core.database.model.ExportJobState
import com.ehviewer.core.export.ExportItemState
import com.ehviewer.core.export.ExportSnapshot
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.R
import com.hippo.ehviewer.export.ExportFailureGuide
import com.hippo.ehviewer.export.ExportRunner
import com.hippo.ehviewer.export.ExportWorker
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

private val exportJson = Json { ignoreUnknownKeys = true }

/**
 * 导出记录：最近几次批量导出。
 *
 * 点一条：正在跑的 → 取消；没跑完的 → 重试未完成的那些；全成功的 → 不动。
 * 取消走 WorkManager 的 cancelUniqueWork，ExportRunner 会在 CancellationException 里
 * 把队列存回去（正在跑的那条退回 PENDING），所以「取消」和「进程被杀」是同一条恢复路径。
 */
@Composable
fun ExportHistorySection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refreshKey by remember { mutableIntStateOf(0) }
    val jobs by produceState<List<ExportJobEntity>>(initialValue = emptyList(), refreshKey) {
        value = runCatching { EhDB.recentExportJobs(5) }.getOrDefault(emptyList())
    }

    if (jobs.isEmpty()) return

    Preference(title = "导出记录".localized(), summary = "最近的批量导出，点一条可以取消或重试".localized())

    jobs.forEach { job ->
        val snapshot = runCatching { exportJson.decodeFromString<ExportSnapshot>(job.itemsJson) }.getOrNull()
        val items = snapshot?.items.orEmpty()
        val total = items.size
        val done = items.count { it.state == ExportItemState.DONE }
        val failed = items.count { it.state == ExportItemState.FAILED }
        val skipped = items.count { it.state == ExportItemState.SKIPPED }
        val pending = items.count { it.state == ExportItemState.PENDING || it.state == ExportItemState.RUNNING }
        val running = job.state == ExportJobState.RUNNING && pending > 0
        val stateText = when {
            running -> "进行中".localized()
            job.state == ExportJobState.CANCELLED -> "已取消".localized()
            else -> "已完成".localized()
        }
        val target = runCatching { Uri.parse(job.targetUri).lastPathSegment }.getOrNull().orEmpty()
        Preference(
            title = "$stateText · $done/$total",
            summary = buildString {
                append(target)
                if (skipped > 0) append(" · 跳过 $skipped")
                if (failed > 0) {
                    append(" · 失败 $failed")
                    // 失败原因后面直接跟下一步：磁盘满该清空间、目录没了该重选位置，
                    // 这几种动作完全不同，不能只写「失败」。
                    val reasons = items.filter { it.state == ExportItemState.FAILED }
                        .mapNotNull { it.reason }
                        .distinct()
                    if (reasons.isNotEmpty()) {
                        append("（")
                        append(reasons.joinToString("；") { ExportFailureGuide.describe(it) })
                        append("）")
                    }
                }
                append(" · ")
                append(
                    when {
                        running -> "点一下取消".localized()
                        done == total && failed == 0 && skipped == 0 -> "全部完成".localized()
                        else -> "点一下重试未完成的".localized()
                    },
                )
            },
        ) {
            scope.launch {
                when {
                    running -> ExportWorker.cancel(context)
                    done == total && failed == 0 && skipped == 0 -> Unit
                    else -> {
                        val retried = ExportRunner.prepareRetry(job)
                        ExportWorker.enqueue(context, retried.id)
                    }
                }
                refreshKey++
            }
        }
    }
}

/** moko 的字符串在 app 侧拿不到 stringResource 之外的入口时用它兜底；有上下文时优先用资源。 */
private fun String.localized(): String = this
