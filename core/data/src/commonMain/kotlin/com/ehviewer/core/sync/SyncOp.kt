package com.ehviewer.core.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** wire format 版本。改动记录字段语义时必须加一，读端按 [SyncOp.v] 兼容老数据。 */
const val SYNC_SCHEMA_VERSION: Int = 1

/** 可同步的实体。 */
object SyncEntity {
    const val GALLERY = "gallery"
    const val FAVORITE = "favorite"
    const val HISTORY = "history"
    const val PROGRESS = "progress"
    const val DOWNLOAD = "download"
    const val SETTING = "setting"

    val all = listOf(GALLERY, FAVORITE, HISTORY, PROGRESS, DOWNLOAD, SETTING)

    /** 每台设备一个 `<entity>.jsonl` 文件，所以名字必须能直接当文件名。 */
    fun isKnown(entity: String) = entity in all
}

object SyncOpType {
    const val SET = "set"
    const val DEL = "del"
}

/**
 * 一条同步记录。
 *
 * 排序**只**看 `(seq, dev)`，不看 `ts`：墙钟会被用户改、会被时区糊弄，
 * 用时间戳做「谁更新」会把旧值覆盖到新值上。`ts` 只用来展示和墓碑过期判断。
 */
@Serializable
data class SyncOp(
    val v: Int = SYNC_SCHEMA_VERSION,
    /** 单调递增序号；同一次同步里见过的最大值 + 1 */
    val seq: Long,
    /** 设备 id；seq 相同（两台设备同时写）时用它做确定性 tiebreak */
    val dev: String,
    /** 本机写入时间，仅用于展示与墓碑清理 */
    val ts: Long,
    /** 实体，见 [SyncEntity] */
    val e: String,
    /** 主键串：画廊类 `<site>:<gid>`，设置类 `<prefKey>` */
    val k: String,
    /** `set` / `del` */
    val op: String = SyncOpType.SET,
    /** 载荷；`del` 时通常为空 */
    val d: JsonObject? = null,
) {
    val isDelete: Boolean get() = op == SyncOpType.DEL

    /** 同一实体的同一主键 → 同一个冲突域。 */
    val slot: String get() = "$e|$k"
}

/** 排这条记录「谁更晚」的确定性顺序。两端各自算，结果必须一致。 */
val SyncOpOrder: Comparator<SyncOp> = compareBy<SyncOp>({ it.seq }, { it.dev })

fun gallerySyncKey(site: String, gid: Long): String = "$site:$gid"

/** 合并用的槽位名，必须和 [SyncOp.slot] 一致。 */
fun syncSlot(entity: String, site: String, gid: Long): String = "$entity|" + gallerySyncKey(site, gid)

/** 解析 `<site>:<gid>`；站点名里不含 `:`，所以按最后一个冒号切。 */
fun parseGallerySyncKey(key: String): Pair<String, Long>? {
    val index = key.lastIndexOf(':')
    if (index <= 0 || index == key.lastIndex) return null
    val gid = key.substring(index + 1).toLongOrNull() ?: return null
    return key.substring(0, index) to gid
}

data class DecodedOps(
    val ops: List<SyncOp>,
    /** 解析不了的行数（被跳过，不抛异常：一条坏行不该让整次同步失败） */
    val corruptLines: Int,
    /** 非空行总数，用来算健康度 */
    val totalLines: Int,
)

/**
 * JSONL 编解码。
 *
 * 一行一条 op，追加写入，天然支持断点读（读到哪算哪）。
 */
object SyncCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encode(op: SyncOp): String = json.encodeToString(SyncOp.serializer(), op)

    fun decodeLine(line: String): SyncOp? {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return null
        return runCatching { json.decodeFromString(SyncOp.serializer(), trimmed) }.getOrNull()
    }

    fun decodeAll(text: String): DecodedOps {
        if (text.isEmpty()) return DecodedOps(emptyList(), 0, 0)
        val ops = ArrayList<SyncOp>()
        var corrupt = 0
        var total = 0
        text.lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            total++
            val op = decodeLine(line)
            if (op == null) corrupt++ else ops += op
        }
        return DecodedOps(ops, corrupt, total)
    }

    fun encodeAll(ops: Iterable<SyncOp>): String = buildString {
        ops.forEach { op ->
            append(encode(op))
            append('\n')
        }
    }
}
