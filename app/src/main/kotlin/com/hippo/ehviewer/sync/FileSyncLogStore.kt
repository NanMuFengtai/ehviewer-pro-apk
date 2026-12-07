package com.hippo.ehviewer.sync

import com.ehviewer.core.sync.SyncCodec
import com.ehviewer.core.sync.SyncLogStore
import com.ehviewer.core.sync.SyncOp
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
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
        writeAtomically(opsFile(deviceId), SyncCodec.encodeAll(ops))
    }

    /**
     * 临时文件 + fsync + 原子 rename。
     *
     * 直接 `writeText` 有两个坑：半途被杀留下半份日志（下次同步会把它当「本地丢了尾部」，
     * 又去远端捡一遍），以及写到一半被另一个进程读走（解析出半条 JSON 行）。
     */
    private fun writeAtomically(target: File, text: String) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(text.encodeToByteArray())
            out.flush()
            out.fd.sync()
        }
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            // 少数文件系统（个别 SD 卡、FUSE 挂载）不支持原子 rename，退化成普通替换
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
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
