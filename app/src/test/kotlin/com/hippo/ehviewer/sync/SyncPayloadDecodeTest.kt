package com.hippo.ehviewer.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 同步 payload 的字符串解码。
 *
 * 这里曾经是一个指数级 bug：`stringOf` 用 `toString().trim('"')` 解 JSON，
 * 只剥掉外层引号，`\"` / `\\` 这类转义原样留在字符串里；下一轮同步把它再编码一次，
 * 就又多一层转义。含反斜杠的标签/标题每同步一轮长度翻一倍，最后设备上真出现了一行
 * **2.35 MB 的 `SIMPLE_TAGS`**，`SELECT * FROM GALLERIES` 撞 SQLite CursorWindow
 * 的 2 MB 上限，整个同步崩死（`SQLiteBlobTooBigException`）。
 *
 * 这组测试钉两件事：正确的解码在任意多轮之后都不变；错误写法确实会膨胀（把病根留在测试里，
 * 免得以后有人「优化」回 `toString().trim('"')`）。
 */
class SyncPayloadDecodeTest {

    private val json = Json

    /** 走一遍「编码 → 上云 → 拉回 → 解码」，模拟一轮同步。 */
    private fun roundTrip(stored: String): String {
        val obj = JsonObject(mapOf("tags" to JsonPrimitive(stored)))
        val wire = json.encodeToString(JsonObject.serializer(), obj)
        val parsed = json.parseToJsonElement(wire).jsonObject
        return requireNotNull(parsed.stringOf("tags"))
    }

    /** 老写法：只剥外层引号，转义留在字符串里。 */
    private fun oldRoundTrip(stored: String): String {
        val obj = JsonObject(mapOf("tags" to JsonPrimitive(stored)))
        val wire = json.encodeToString(JsonObject.serializer(), obj)
        val parsed = json.parseToJsonElement(wire).jsonObject
        return parsed["tags"]!!.toString().trim('"')
    }

    @Test
    fun `普通字符串往返稳定`() {
        assertEquals("native:shota", roundTrip("native:shota"))
    }

    @Test
    fun `引号被还原而不是留着转义`() {
        val tag = """artist:"alice""""
        assertEquals(tag, roundTrip(tag))
    }

    @Test
    fun `反斜杠标签连过 25 轮同步长度不变`() {
        val tag = """artist:a\b\c"""
        var value = tag
        repeat(25) { value = roundTrip(value) }
        // 同一个值、同样长度：这才是「往返一次稳定」
        assertEquals(tag, value)
        assertEquals(tag.length, value.length)
    }

    @Test
    fun `老写法会指数膨胀`() {
        // 病根留在测试里：同一份输入走五轮旧解码，反斜杠翻到 32 个、长度至少翻一倍
        val tag = """artist:a\b"""
        var bad = tag
        repeat(5) { bad = oldRoundTrip(bad) }
        assertTrue("旧写法应当膨胀，实际 ${bad.length} 字节", bad.length > tag.length * 2)
        assertEquals("反斜杠应当每轮翻倍", 32, bad.count { it == '\\' })
        // 新写法同一份输入五轮后仍是原样
        var good = tag
        repeat(5) { good = roundTrip(good) }
        assertEquals(tag, good)
    }

    @Test
    fun `标题里的反斜杠和引号一起往返`() {
        val title = """[C99] a\b "c" \d"""
        assertEquals(title, roundTrip(title))
    }

    @Test
    fun `数字字段照常解析`() {
        val obj = JsonObject(mapOf("pages" to JsonPrimitive(24), "favSlot" to JsonPrimitive(-1)))
        assertEquals(24L, obj.longOf("pages"))
        assertEquals(-1L, obj.longOf("favSlot"))
        // 缺字段走默认值，不能崩
        assertEquals(-2L, obj.longOf("missing", -2L))
    }

    @Test
    fun `JsonNull 当没有该字段`() {
        val obj = JsonObject(mapOf("tags" to kotlinx.serialization.json.JsonNull))
        assertEquals(null, obj.stringOf("tags"))
    }
}
