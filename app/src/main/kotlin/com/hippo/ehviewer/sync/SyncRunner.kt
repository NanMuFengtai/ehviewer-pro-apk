package com.hippo.ehviewer.sync

import com.ehviewer.core.sync.SyncConflictFilter
import com.ehviewer.core.sync.SyncEngine
import com.ehviewer.core.sync.SyncOptions
import com.ehviewer.core.sync.SyncReport
import com.hippo.ehviewer.Settings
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
            if (report.restoredOwnLog) append("；补传了本机日志")
            if (pendingConflicts > 0) append("；").append(pendingConflicts).append(" 个冲突待处理")
            if (resolvedCount > 0) append("；已处理 ").append(resolvedCount).append(" 条")
        }
    }

    /**
     * @param transport 只在测量时替换：传一层录制 transport 就能拿到「这一轮发了几个请求、
     *   传了多少字节」。生产调用不传。
     */
    suspend fun run(transport: com.ehviewer.core.sync.DavTransport? = null): SyncReport = withContext(Dispatchers.IO) {
        val snapshot = Settings.snapshot()
        // 地址/密码的校验、重试参数、本机 id 的生成都在 SyncClientFactory 里：
        // 设备管理那边也要用同一套，不能各造各的（两边生成 deviceId 会让列表里多出一台「自己」）
        val deviceId = SyncClientFactory.deviceIdOf()
        val client = if (transport == null) SyncClientFactory.create() else SyncClientFactory.create(transport)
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

        // 压实放在**同步之前**（原来在同步结束后）：
        // 原来的顺序是「先推整份 450 KB → 同步 → 压实 → 再推压缩版 30 KB」，
        // 同一份数据推了两遍，还多一次校验下载。挪到前面以后，同步推上去的就是压缩后那份。
        // 压实自己的安全闸没动：备份 .bak、写盘前重读、逐 slot 校验赢家，失败整份回滚。
        // 独立 try：压实失败绝不能影响这次同步。
        val root = SyncClientFactory.rootOf()
        runCatching {
            LogCompactor.compactIfNeeded(
                deviceId = deviceId,
                client = client,
                remotePath = "$root/devices/$deviceId/ops.jsonl",
            )
        }.onFailure { com.hippo.ehviewer.util.AppLog.e("SYNC", "compact failed: ${it.message}") }

        val report = engine.sync(snapshot[Settings.webDavMaxSeq])
        val resolvedRaw = snapshot[Settings.webDavResolvedConflicts]
        val resolved = if (resolvedRaw.isNullOrBlank()) {
            emptyMap()
        } else {
            runCatching { conflictJson.decodeFromString<Map<String, Long>>(resolvedRaw) }.getOrDefault(emptyMap())
        }
        if (!resolvedRaw.isNullOrBlank() && resolved.isEmpty()) {
            // 存着东西却解不出来：收口全部失效，冲突会全部重现，先把原文打出来
            com.hippo.ehviewer.util.AppLog.e("SYNC", "conflict-resolved decode failed raw=$resolvedRaw")
        }
        // 收口记录对齐到「本机自己写下的赢家」：处理完之后本机又写了一版（seq 从 N 变 N+1），
        // 赢家还是本机的，这条分歧早就处理过了，不该再提示。远端赢了则不动记录。
        val anchored = SyncConflictFilter.reanchor(resolved, report.conflicts, deviceId)
        // 用户处理过的冲突不再提示；赢家 seq 变了算新分歧，会重新出现
        val pending = SyncConflictFilter.pending(report.conflicts, anchored)
        // 诊断：冲突收口对不上的时候，只有把「这次算出来的槽位+赢家 seq」和「记录里的」并排打出来，
        // 才看得出是哪个槽位拼法/seq 漂了（2026-12-07 质检那台就是这个情形）。
        for (conflict in report.conflicts) {
            val slot = SyncConflictFilter.slotOf(conflict)
            val recorded = anchored[slot]
            com.hippo.ehviewer.util.AppLog.i(
                "SYNC",
                buildString {
                    append("conflict slot=").append(slot)
                    append(" winner=").append(conflict.winner.dev).append('@').append(conflict.winner.seq)
                    append(" resolved=").append(recorded)
                    if (recorded == null && anchored.isNotEmpty()) {
                        // 记录里没有这个 slot：打印现有 key，直接看出是不是拼法不一致
                        append(" resolvedKeys=").append(anchored.keys)
                    }
                    append(" pending=").append(pending.any { SyncConflictFilter.slotOf(it) == slot })
                },
            )
        }
        val keptResolved = SyncConflictFilter.prune(anchored, report.conflicts)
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

        // 清掉压实备份和 PUT 残留（7 天前的）。失败不影响同步结果。
        runCatching {
            SyncLogFiles.cleanupOrphans(FileSyncLogStore().dir())
        }.onFailure { com.hippo.ehviewer.util.AppLog.e("SYNC", "cleanup orphans failed: ${it.message}") }

        report
    }
}
