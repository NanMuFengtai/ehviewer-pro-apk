package com.hippo.ehviewer.sync

import com.ehviewer.core.sync.CompactLimits
import com.ehviewer.core.sync.SyncCodec
import com.ehviewer.core.sync.SyncLogCompactor
import com.ehviewer.core.sync.WebDavClient
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.util.AppLog
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 本机同步日志的压实落地（§2.9）。
 *
 * 只动本机文件；写盘走「临时文件 + 原子 rename」，动手前留 `ops.jsonl.bak`。
 * 压实后逐 slot 校验赢家没变，变了整份回滚——安全闸比省空间重要。
 */
object LogCompactor {
    private const val TAG = "SYNC"

    /**
     * 需要的话压一次。返回 null 表示没触发（阈值没到 / 冷却中 / 校验没过）。
     *
     * 压完同一轮把本机日志 PUT 上去，让远端也瘦下来；PUT 失败不算致命——
     * 远端那份只是大一些（内容是全集的超集），下次还有机会。
     */
    suspend fun compactIfNeeded(
        deviceId: String,
        client: WebDavClient,
        remotePath: String,
        limits: CompactLimits = CompactLimits(),
    ): String? = withContext(Dispatchers.IO) {
        val store = FileSyncLogStore()
        val file = store.opsFileFor(deviceId)
        if (!file.isFile) return@withContext null

        val before = store.loadOps(deviceId)
        val beforeBytes = file.length()
        val now = Clock.System.now().toEpochMilliseconds()
        if (!SyncLogCompactor.shouldCompact(before.size, beforeBytes, Settings.webDavLastCompactAt.value, now, limits)) {
            return@withContext null
        }

        val compacted = SyncLogCompactor.compact(before, limits)
        if (compacted.size >= before.size) return@withContext null
        if (!SyncLogCompactor.winnersPreserved(before, compacted)) {
            AppLog.e(TAG, "compact aborted: winners would change (${before.size} -> ${compacted.size})")
            return@withContext null
        }

        // 1. 备份（留最近一份，设置页可以还原）
        val backup = File(file.parentFile, file.name + ".bak")
        runCatching {
            if (backup.exists() && !backup.delete()) error("删不掉旧的 .bak")
            file.copyTo(backup, overwrite = true)
        }.onFailure {
            AppLog.e(TAG, "compact aborted: backup failed: ${it.message}")
            return@withContext null
        }

        // 2. 写盘前再读一次：压实这段时间里外部进程可能追加过 op，
        //    拿旧内容直接 rename 会把它抹掉（压实的整份写比 saveOps 的窗口更长）。
        //    变了就按新全集重压一遍，并重新过赢家校验。
        val latest = store.loadOps(deviceId)
        val outgoing = if (latest.size == before.size) {
            compacted
        } else {
            val fresh = SyncLogCompactor.compact(latest, limits)
            if (!SyncLogCompactor.winnersPreserved(latest, fresh)) {
                AppLog.e(TAG, "compact aborted: log grew during compaction and winners would move")
                return@withContext null
            }
            AppLog.i(TAG, "compact: log grew ${before.size} -> ${latest.size} ops while compacting, recompacted")
            fresh
        }

        // 3. 临时文件 + 原子 rename
        val tmp = File(file.parentFile, file.name + ".tmp")
        runCatching {
            tmp.writeText(SyncCodec.encodeAll(outgoing))
            Files.move(
                tmp.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }.onFailure {
            AppLog.e(TAG, "compact aborted: write failed: ${it.message}")
            tmp.delete()
            return@withContext null
        }

        // 4. 读回来再校验一遍；不对就从 .bak 整份回滚
        val reRead = store.loadOps(deviceId)
        if (!SyncLogCompactor.winnersPreserved(latest, reRead)) {
            runCatching {
                file.delete()
                backup.copyTo(file, overwrite = true)
            }.onFailure { AppLog.e(TAG, "compact rollback failed: ${it.message}") }
            AppLog.e(TAG, "compact rolled back: winners changed after write")
            return@withContext null
        }

        // 5. 远端也瘦下去（推的是真正写下去的那份，不是最初算出来的那份）。
        //    目录得先建：压实现在跑在同步之前，那一刻远端目录可能还不存在（首次同步），
        //    不建的话 PUT 直接 409、白跑一趟。只在真要推的时候建——没触发压实就一个 MKCOL 都不发。
        runCatching {
            client.ensureCollection(remotePath.substringBeforeLast('/'))
            client.put(remotePath, SyncCodec.encodeAll(outgoing).encodeToByteArray(), verify = true)
        }.onFailure { AppLog.e(TAG, "compact: push own log failed: ${it.message}") }

        Settings.withMutableSnapshot { it[Settings.webDavLastCompactAt] = now }

        val afterBytes = file.length()
        val message = "compact: ${before.size} -> ${outgoing.size} ops, $beforeBytes -> $afterBytes bytes"
        AppLog.i(TAG, message)
        message
    }
}
