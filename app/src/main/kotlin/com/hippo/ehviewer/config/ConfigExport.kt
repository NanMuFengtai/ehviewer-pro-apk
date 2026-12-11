package com.hippo.ehviewer.config

import com.hippo.ehviewer.Settings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * 设置的一键导出 / 导入（用户要的「导出配置」）。
 *
 * 只带**设置**：主题、站点、阅读器、下载、筛选这类开关与参数。收藏 / 历史 / 下载记录
 * 属于数据，走「导出数据库」，两边分开——配置文件要能随手发出去、也能随手删掉。
 *
 * 格式（v1）：
 * ```json
 * { "format": 1, "exportedAt": 1730000000000,
 *   "settings": { "theme_2": 1, "reading_mode": { "type": "stringSet", "value": ["RTL"] } } }
 * ```
 * 普通类型直接写成 JSON 原生值；`Set<String>` 与 `ByteArray` 包成 `{type,value}`，
 * 否则导回来会被当成数组/字符串。
 */
object ConfigExport {
    const val FORMAT_VERSION = 1

    private val json = Json { prettyPrint = true }

    suspend fun exportJson(): String = encode(Settings.transferValues())

    /** 纯函数：值表 → JSON 文本（单测直接打这个）。 */
    internal fun encode(values: Map<String, Any>, exportedAt: Long = System.currentTimeMillis()): String {
        val root = buildJsonObject {
            put("format", FORMAT_VERSION)
            put("exportedAt", exportedAt)
            put(
                "settings",
                buildJsonObject {
                    values.forEach { (key, value) -> encodeValue(value)?.let { put(key, it) } }
                },
            )
        }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    /** 返回真正写进去的键数量；文件损坏或格式不认识会抛异常，调用方负责提示。 */
    suspend fun importJson(text: String, clearFirst: Boolean = false): Int {
        val values = decode(text)
        Settings.applyTransferValues(values, clearFirst = clearFirst)
        return values.size
    }

    /** 纯函数：JSON 文本 → 值表（单测直接打这个）。 */
    internal fun decode(text: String): Map<String, Any> {
        val root = json.parseToJsonElement(text).jsonObject
        val format = root["format"]?.jsonPrimitive?.intOrNull
            ?: throw IllegalArgumentException("这不是 HentaiWorld 的配置文件")
        require(format <= FORMAT_VERSION) { "配置文件来自更新的版本（format $format）" }
        val settings = root["settings"]?.jsonObject ?: throw IllegalArgumentException("配置文件里没有设置项")
        return buildMap {
            settings.forEach { (key, element) -> decodeValue(element)?.let { put(key, it) } }
        }
    }

    // 每种类型都带 type 标签：JSON 的数字不分 Int/Long/Float/Double，
    // 不标注的话导回来 16L 会变成 Int、2.5f 会变成 Double，写回设置就是错类型。
    private fun encodeValue(value: Any): JsonElement? = when (value) {
        is Boolean -> typed("bool", JsonPrimitive(value))
        is Int -> typed("int", JsonPrimitive(value))
        is Long -> typed("long", JsonPrimitive(value))
        is Float -> typed("float", JsonPrimitive(value))
        is Double -> typed("double", JsonPrimitive(value))
        is String -> typed("string", JsonPrimitive(value))
        is Set<*> -> typed(
            "stringSet",
            buildJsonArray { value.filterIsInstance<String>().forEach { add(JsonPrimitive(it)) } },
        )
        is ByteArray -> typed("bytes", JsonPrimitive(base64(value)))
        else -> null
    }

    private fun typed(type: String, value: JsonElement) = buildJsonObject {
        put("type", type)
        put("value", value)
    }

    private fun decodeValue(element: JsonElement): Any? {
        val obj = element as? JsonObject ?: return null
        val value = obj["value"] ?: return null
        return when (obj["type"]?.jsonPrimitive?.content) {
            "bool" -> value.jsonPrimitive.booleanOrNull
            "int" -> value.jsonPrimitive.intOrNull
            "long" -> value.jsonPrimitive.longOrNull
            "float" -> value.jsonPrimitive.floatOrNull
            "double" -> value.jsonPrimitive.doubleOrNull
            "string" -> value.jsonPrimitive.contentOrNull()
            "stringSet" -> (value as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull() }?.toSet()
            "bytes" -> value.jsonPrimitive.contentOrNull()?.let(::unBase64)
            else -> null
        }
    }

    private fun JsonPrimitive.contentOrNull(): String? = if (isString) content else content

    // commonMain 里没有 java.util.Base64，也不想为这一处引依赖，手写一份最小的。
    private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    private fun base64(bytes: ByteArray): String {
        val out = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else -1
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else -1
            out.append(B64[b0 shr 2])
            out.append(B64[((b0 and 0x03) shl 4) or (if (b1 >= 0) b1 shr 4 else 0)])
            out.append(if (b1 >= 0) B64[((b1 and 0x0F) shl 2) or (if (b2 >= 0) b2 shr 6 else 0)] else '=')
            out.append(if (b2 >= 0) B64[b2 and 0x3F] else '=')
            i += 3
        }
        return out.toString()
    }

    private fun unBase64(text: String): ByteArray? {
        val clean = text.filter { it in B64 }
        if (clean.length % 4 == 1) return null
        val out = ArrayList<Byte>(clean.length / 4 * 3)
        var buffer = 0
        var bits = 0
        clean.forEach { ch ->
            buffer = (buffer shl 6) or B64.indexOf(ch)
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.add(((buffer shr bits) and 0xFF).toByte())
            }
        }
        return out.toByteArray()
    }

    /** 导出文件名，带去重的时间戳。 */
    fun suggestFileName(now: java.time.LocalDateTime = java.time.LocalDateTime.now()): String = "hentaiworld-config-${now.format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}.json"
}
