package com.hippo.ehviewer.sync

import com.ehviewer.core.sync.SyncCodec
import com.ehviewer.core.sync.SyncLogStore
import com.ehviewer.core.sync.SyncOp
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import splitties.init.appCtx

/**
 * 本机同步日志落盘：`filesDir/sync/<deviceId>.ops.jsonl` + `.state.json`。
 *
 * 落盘的意义：不落盘等于每次同步都把整库重推一遍、seq 一路涨。
 */
class FileSyncLogStore(private val directory: File = File(appCtx.filesDir, "sync")) : SyncLogStore {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun loadOps(deviceId: String): List<SyncOp> {
        val file = opsFile(deviceId)
        if (!file.isFile) return emptyList()
        return SyncCodec.decodeAll(file.readText()).ops
    }

    override suspend fun saveOps(deviceId: String, ops: List<SyncOp>) {
        ensureDir()
        opsFile(deviceId).writeText(SyncCodec.encodeAll(ops))
    }

    override suspend fun loadState(deviceId: String): Map<String, String> {
        val file = stateFile(deviceId)
        if (!file.isFile) return emptyMap()
        return runCatching {
            json.parseToJsonElement(file.readText()).jsonObject.mapValues { it.value.jsonPrimitive.content }
        }.getOrDefault(emptyMap())
    }

    override suspend fun saveState(deviceId: String, state: Map<String, String>) {
        ensureDir()
        val obj = kotlinx.serialization.json.JsonObject(
            state.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) },
        )
        stateFile(deviceId).writeText(json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), obj))
    }

    private fun opsFile(deviceId: String) = File(directory, "$deviceId.ops.jsonl")

    /** 本机日志文件本身（压实要拿它的大小、做备份、原子替换）。 */
    fun opsFileFor(deviceId: String): File = opsFile(deviceId)

    /** 日志目录（清理孤儿文件用）。 */
    fun dir(): File = directory

    private fun stateFile(deviceId: String) = File(directory, "$deviceId.state.json")

    private fun ensureDir() {
        if (!directory.isDirectory) directory.mkdirs()
    }
}
