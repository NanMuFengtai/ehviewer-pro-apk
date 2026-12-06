package com.hippo.ehviewer.sync

import com.ehviewer.core.sync.DavCredentials
import com.ehviewer.core.sync.SyncConflictFilter
import com.ehviewer.core.sync.SyncEngine
import com.ehviewer.core.sync.SyncOptions
import com.ehviewer.core.sync.SyncReport
import com.ehviewer.core.sync.WebDavClient
import com.hippo.ehviewer.Settings
import java.util.UUID
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * 手动同步入口：设置页的「立即同步」和 WorkManager 的一次性任务都走这里。
 *
 * 没有自动同步：M1 只做手动触发，周期同步留到后面（要先解决「后台被系统杀」和「和下载抢网络」）。
 */
object SyncRunner {
    private val conflictJson = Json { ignoreUnknownKeys = true }

    private fun summaryOf(report: SyncReport, pendingConflicts: Int, resolvedCount: Int): String {
        val base = "推 ${report.pushedOps} 条、拉 ${report.pulledOps} 条，应用 ${report.appliedRecords} 条"
        return buildString {
            append(base)
            if (pendingConflicts > 0) append("；").append(pendingConflicts).append(" 个冲突待处理")
            if (resolvedCount > 0) append("；已处理 ").append(resolvedCount).append(" 条")
        }
    }

    suspend fun run(): SyncReport = withContext(Dispatchers.IO) {
        val snapshot = Settings.snapshot()
        val url = snapshot[Settings.webDavUrl].trim()
        if (url.isEmpty()) error("请先填写 WebDAV 服务器地址")
        val user = snapshot[Settings.webDavUser].trim()
        val password = SyncSecretStore.load()
        if (user.isNotEmpty() && password == null) error("密码没有保存成功，请重新填写")

        val deviceId = snapshot[Settings.webDavDeviceId] ?: UUID.randomUUID().toString().also { generated ->
            Settings.withMutableSnapshot { it[Settings.webDavDeviceId] = generated }
        }

        val client = WebDavClient(
            baseUrl = url,
            transport = OkHttpDavTransport(),
            credentials = if (user.isEmpty()) null else DavCredentials(user, password.orEmpty()),
        )
        val store = EhSyncStore(snapshot[Settings.webDavHistoryLimit])
        val engine = SyncEngine(
            client = client,
            source = store,
            sink = store,
            deviceId = deviceId,
            // 冲突处理只写了本机日志：这次先整份推一次，合并才看得见那条新 op
            options = SyncOptions(
                remoteRoot = snapshot[Settings.webDavRoot],
                forcePushOwnLog = snapshot[Settings.webDavOwnLogDirty],
            ),
            now = { Clock.System.now().toEpochMilliseconds() },
            localLog = com.ehviewer.core.sync.SyncLocalLog(FileSyncLogStore()),
        )
        val report = engine.sync(snapshot[Settings.webDavMaxSeq])
        val resolvedRaw = snapshot[Settings.webDavResolvedConflicts]
        val resolved = if (resolvedRaw.isNullOrBlank()) {
            emptyMap()
        } else {
            runCatching { conflictJson.decodeFromString<Map<String, Long>>(resolvedRaw) }.getOrDefault(emptyMap())
        }
        // 用户处理过的冲突不再提示；赢家 seq 变了算新分歧，会重新出现
        val pending = SyncConflictFilter.pending(report.conflicts, resolved)
        // 诊断：冲突收口对不上的时候，只有把「这次算出来的槽位+赢家 seq」和「记录里的」并排打出来，
        // 才看得出是哪个槽位拼法/seq 漂了（2026-12-07 质检那台就是这个情形）。
        for (conflict in report.conflicts) {
            val slot = SyncConflictFilter.slotOf(conflict)
            com.hippo.ehviewer.util.AppLog.i(
                "SYNC",
                "conflict slot=$slot winner=${conflict.winner.dev}@${conflict.winner.seq} resolved=${resolved[slot]} pending=${pending.any { SyncConflictFilter.slotOf(it) == slot }}",
            )
        }
        val keptResolved = SyncConflictFilter.prune(resolved, report.conflicts)
        Settings.withMutableSnapshot {
            it[Settings.webDavMaxSeq] = report.maxSeq
            it[Settings.webDavLastSyncAt] = Clock.System.now().toEpochMilliseconds()
            it[Settings.webDavLastResult] = summaryOf(report, pending.size, keptResolved.size)
            // 冲突只留还没处理的那几条：用户看完处理完就没了，不做历史
            it[Settings.webDavConflicts] = if (pending.isEmpty()) {
                null
            } else {
                conflictJson.encodeToString(pending)
            }
            it[Settings.webDavResolvedConflicts] = if (keptResolved.isEmpty()) {
                null
            } else {
                conflictJson.encodeToString(keptResolved)
            }
            // 本机日志已经带上去了，脏标记收掉
            it[Settings.webDavOwnLogDirty] = false
        }
        report
    }
}
