package com.ehviewer.core.sync

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

interface SyncLogStore {
    suspend fun loadOps(deviceId: String): List<SyncOp>
    suspend fun saveOps(deviceId: String, ops: List<SyncOp>)
    suspend fun loadState(deviceId: String): Map<String, String>
    suspend fun saveState(deviceId: String, state: Map<String, String>)
}

class InMemorySyncLogStore : SyncLogStore {
    private val ops = mutableMapOf<String, List<SyncOp>>()
    private val state = mutableMapOf<String, Map<String, String>>()
    override suspend fun loadOps(deviceId: String): List<SyncOp> = ops[deviceId].orEmpty()
    override suspend fun saveOps(deviceId: String, ops: List<SyncOp>) {
        this.ops[deviceId] = ops
    }
    override suspend fun loadState(deviceId: String): Map<String, String> = state[deviceId].orEmpty()
    override suspend fun saveState(deviceId: String, state: Map<String, String>) {
        this.state[deviceId] = state
    }
}

/**
 * 本机 op 日志 + 「上次同步时的本地状态」。
 *
 * 为什么不直接监听每个写库点、事后再记 op：改动点太散（收藏、历史、进度、下载、设置各自写），
 * 漏一处就永久不同步。这里改成**每次同步时比对当前库与上次快照**，
 * 任何路径改出来的数据都能被捡到，也不会重复推同样的内容。
 *
 * 纯内存实现：进程重启就重新全量比对（seq 从 knownMaxSeq 继续），正确性不受影响，只是会多推一轮。
 * 持久化留给 Android 侧（文件），这里只保证语义。
 */
class SyncLocalLog(private val store: SyncLogStore = InMemorySyncLogStore()) {
    private val pushed = mutableMapOf<String, MutableList<SyncOp>>()
    private val lastSynced = mutableMapOf<String, Map<String, String>>()

    suspend fun allOps(deviceId: String): List<SyncOp> = opsOf(deviceId)

    private suspend fun opsOf(deviceId: String): MutableList<SyncOp> {
        pushed[deviceId]?.let { return it }
        val loaded = store.loadOps(deviceId).toMutableList()
        pushed[deviceId] = loaded
        return loaded
    }

    private suspend fun stateOf(deviceId: String): Map<String, String> {
        lastSynced[deviceId]?.let { return it }
        val loaded = store.loadState(deviceId)
        lastSynced[deviceId] = loaded
        return loaded
    }

    suspend fun collectLocalChanges(
        source: SyncSource,
        options: SyncOptions,
        deviceId: String,
        knownMaxSeq: Long,
        now: Long,
    ): List<SyncOp> {
        val ops = opsOf(deviceId)
        var seq = maxOf(knownMaxSeq, ops.maxOfOrNull { it.seq } ?: 0L) + 1
        val previous = stateOf(deviceId)
        val current = LinkedHashMap<String, String>()
        val newOps = ArrayList<SyncOp>()

        options.entities.forEach { entity ->
            source.snapshot(entity).forEach { (slot, payload) ->
                val canonical = canonicalPayload(payload)
                current[slot] = canonical
                if (previous[slot] != canonical) {
                    newOps += SyncOp(
                        seq = seq++,
                        dev = deviceId,
                        ts = now,
                        e = entity,
                        k = slot.substringAfter('|'),
                        op = SyncOpType.SET,
                        d = toJsonObject(payload),
                    )
                }
            }
        }

        // 上次有、这次没有 → 本机删了，写墓碑
        previous.keys.filter { it !in current }.forEach { slot ->
            val entity = slot.substringBefore('|')
            if (entity !in options.entities) return@forEach
            newOps += SyncOp(
                seq = seq++,
                dev = deviceId,
                ts = now,
                e = entity,
                k = slot.substringAfter('|'),
                op = SyncOpType.DEL,
                d = null,
            )
        }

        ops += newOps
        if (newOps.isNotEmpty()) store.saveOps(deviceId, ops)
        lastSynced[deviceId] = current
        store.saveState(deviceId, current)
        return newOps
    }

    /** 合并结果落库之后调用：本地状态就是合并后的 live 集合。 */
    suspend fun remember(deviceId: String, merged: MergeResult) {
        val state = merged.live.mapValues { (_, op) -> canonicalPayload(op.d) }
        lastSynced[deviceId] = state
        store.saveState(deviceId, state)
    }

    companion object {
        /** 只比内容，不比格式：键排序后拼起来，用来判断「这条真的变了没」。 */
        fun canonicalPayload(payload: Map<String, Any?>?): String {
            if (payload == null) return ""
            return payload.entries
                .sortedBy { it.key }
                .joinToString("&") { "${it.key}=${it.value}" }
        }

        fun canonicalPayload(json: JsonObject?): String {
            if (json == null) return ""
            return json.entries
                .sortedBy { it.key }
                .joinToString("&") { "${it.key}=${it.value}" }
        }

        fun toJsonObject(payload: Map<String, Any?>): JsonObject {
            val content = LinkedHashMap<String, JsonPrimitive>()
            payload.forEach { (key, value) ->
                when (value) {
                    null -> Unit
                    is String -> content[key] = JsonPrimitive(value)
                    is Int -> content[key] = JsonPrimitive(value)
                    is Long -> content[key] = JsonPrimitive(value)
                    is Boolean -> content[key] = JsonPrimitive(value)
                    is Float -> content[key] = JsonPrimitive(value)
                    is Double -> content[key] = JsonPrimitive(value)
                    else -> content[key] = JsonPrimitive(value.toString())
                }
            }
            return JsonObject(content)
        }
    }
}
