package com.hippo.ehviewer.sync

import com.ehviewer.core.sync.DavCredentials
import com.ehviewer.core.sync.SyncCodec
import com.ehviewer.core.sync.SyncConflict
import com.ehviewer.core.sync.SyncConflictFilter
import com.ehviewer.core.sync.SyncLocalLog
import com.ehviewer.core.sync.SyncOp
import com.ehviewer.core.sync.SyncOpType
import com.ehviewer.core.sync.WebDavClient
import com.hippo.ehviewer.Settings
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * 冲突的手动处理。
 *
 * 合并策略是「较新的那条赢」，冲突本身只是提示；用户看完原委后可以反悔：
 * - [keepRemote]：把远端赢家写回本地库（本地改动丢弃）
 * - [keepLocal]：把本地当前值打成一条**新的** set op，seq 比上次见过的大，
 *   下次同步它就成了赢家。不用改远端历史，只追加。
 */
object SyncConflictAction {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 赢家是不是本机写的。是的话「保留本地」等于什么都不用做，只清掉提示。
     *
     * 抽成带 deviceId 参数是为了能单测：真实现只从 Settings 读一次。
     */
    fun isLocalSide(conflict: SyncConflict, deviceId: String?): Boolean = deviceId != null && deviceId.isNotEmpty() && conflict.winner.dev == deviceId

    fun isLocalSide(conflict: SyncConflict): Boolean = isLocalSide(conflict, Settings.webDavDeviceId.value)

    suspend fun keepRemote(conflict: SyncConflict): Long = withContext(Dispatchers.IO) {
        val store = EhSyncStore(Settings.webDavHistoryLimit.value)
        store.apply(conflict.entity, mapOf(conflict.key to conflict.winner), emptyMap())
        // 没推新 op，这个 slot 的赢家还是远端那条，直接用它收口
        conflict.winner.seq
    }

    /**
     * 保留本地：把本地当前值打成一条**新的** op 推上去，seq 比见过的都大，下次同步它成为赢家。
     *
     * @return 新推 op 的 seq。调用方必须拿它去 [markResolved]——用冲突里的旧 seq 收口，
     *   下次同步赢家就变成这条新 op，冲突会原样再来一次。
     */
    suspend fun keepLocal(conflict: SyncConflict): Long = withContext(Dispatchers.IO) {
        val deviceId = Settings.webDavDeviceId.value ?: error("还没有本机设备 ID，先同步一次")
        val store = EhSyncStore(Settings.webDavHistoryLimit.value)

        // 本地这边当前的值（如果本地已经删了，就推一条 del）。
        // 必须按**槽位**查：snapshot 的 key 是 `gallery|eh:900001`，不是 `eh:900001`。
        val local = SyncConflictFilter.localValueOf(store.snapshot(conflict.entity), conflict)
        val nextSeq = Settings.webDavMaxSeq.value + 1
        val op = if (local == null) {
            SyncOp(
                seq = nextSeq,
                dev = deviceId,
                ts = Clock.System.now().toEpochMilliseconds(),
                e = conflict.entity,
                k = conflict.key,
                op = SyncOpType.DEL,
            )
        } else {
            SyncOp(
                seq = nextSeq,
                dev = deviceId,
                ts = Clock.System.now().toEpochMilliseconds(),
                e = conflict.entity,
                k = conflict.key,
                op = SyncOpType.SET,
                d = SyncLocalLog.toJsonObject(local),
            )
        }
        appendToOwnLog(deviceId, op)
        Settings.withMutableSnapshot { it[Settings.webDavMaxSeq] = op.seq }
        op.seq
    }

    /**
     * 处理一条冲突并记下收口 seq，两件事绑在一起做。
     *
     * 分开调用过一次，就是在那次漏掉了「本地赢时该记新 op 的 seq」。
     *
     * @return 收口用的 seq
     */
    suspend fun apply(conflict: SyncConflict, keepLocalSide: Boolean): Long {
        val seq = if (keepLocalSide) keepLocal(conflict) else keepRemote(conflict)
        markResolved(conflict, seq)
        return seq
    }

    /**
     * 记下「这条冲突已经处理过」。同一 slot、同一个 seq 之后不再提示；
     * 这个位置又有新写入（seq 变了）会重新出现。
     *
     * @param seq [apply] 返回的收口 seq
     */
    suspend fun markResolved(conflict: SyncConflict, seq: Long) = withContext(Dispatchers.IO) {
        val raw = Settings.webDavResolvedConflicts.value
        val resolved = if (raw.isNullOrBlank()) {
            emptyMap()
        } else {
            runCatching { json.decodeFromString<Map<String, Long>>(raw) }.getOrDefault(emptyMap())
        }
        val updated = SyncConflictFilter.markResolved(resolved, conflict, seq)
        Settings.withMutableSnapshot { it[Settings.webDavResolvedConflicts] = json.encodeToString(updated) }
    }

    /**
     * 本机 ops.jsonl 追加一条：本地文件和远端那份都要加。
     *
     * 只写远端会丢：下一次同步只要检测到本地变更，`SyncEngine` 就拿本地日志整体覆盖
     * 远端本机文件，这条 op 会被抹掉，冲突又回到处理前的样子。先写本地再写远端，
     * 远端失败时这条至少还在本地，下一轮同步会把它推上去。
     */
    private suspend fun appendToOwnLog(deviceId: String, op: SyncOp) {
        val logStore = FileSyncLogStore()
        logStore.saveOps(deviceId, logStore.loadOps(deviceId) + op)

        val url = Settings.webDavUrl.value.trim()
        if (url.isEmpty()) error("请先填写 WebDAV 服务器地址")
        val user = Settings.webDavUser.value.trim()
        val password = SyncSecretStore.load()
        val client = WebDavClient(
            baseUrl = url,
            transport = OkHttpDavTransport(),
            credentials = if (user.isEmpty()) null else DavCredentials(user, password.orEmpty()),
        )
        val root = Settings.webDavRoot.value.trim('/').ifEmpty { "ehviewer-pro" }
        val path = "$root/devices/$deviceId/ops.jsonl"
        val existing = client.get(path).decodeToString()
        client.put(path, (existing.trimEnd('\n') + "\n" + SyncCodec.encode(op) + "\n").encodeToByteArray())
    }
}
