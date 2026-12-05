package com.ehviewer.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class SyncCodecTest {
    private fun op(seq: Long, title: String = "标题") = SyncOp(
        seq = seq,
        dev = "devA",
        ts = 1_700_000_000_000,
        e = SyncEntity.GALLERY,
        k = gallerySyncKey("eh", 100),
        d = buildJsonObject { put("title", title) },
    )

    @Test
    fun `一行一解码往返不丢字段`() {
        val original = op(42, "中文标题 テスト")
        val decoded = SyncCodec.decodeLine(SyncCodec.encode(original))
        assertEquals(original, decoded)
    }

    @Test
    fun `空文本解出零条而不是报错`() {
        val decoded = SyncCodec.decodeAll("")
        assertEquals(0, decoded.ops.size)
        assertEquals(0, decoded.corruptLines)
        assertEquals(0, decoded.totalLines)
    }

    @Test
    fun `坏行跳过并计数`() {
        val text = buildString {
            appendLine(SyncCodec.encode(op(1)))
            appendLine("{这不是 json")
            appendLine(SyncCodec.encode(op(2)))
            appendLine("")
            appendLine("null")
        }
        val decoded = SyncCodec.decodeAll(text)
        assertEquals(2, decoded.ops.size)
        assertEquals(2, decoded.corruptLines)
        assertEquals(4, decoded.totalLines)
    }

    @Test
    fun `未知字段不炸`() {
        val line = """{"v":1,"seq":3,"dev":"d","ts":1,"e":"gallery","k":"eh:1","op":"set","futureField":123}"""
        val decoded = SyncCodec.decodeLine(line)
        assertNotNull(decoded)
        assertEquals(3, decoded.seq)
    }

    @Test
    fun `缺必填字段当坏行`() {
        assertNull(SyncCodec.decodeLine("""{"v":1,"dev":"d","e":"gallery"}"""))
    }

    @Test
    fun `解码器不依赖字段顺序`() {
        val a = """{"seq":5,"dev":"d","ts":9,"e":"favorite","k":"eh:2","op":"del"}"""
        val b = """{"op":"del","k":"eh:2","e":"favorite","ts":9,"dev":"d","seq":5}"""
        assertEquals(SyncCodec.decodeLine(a), SyncCodec.decodeLine(b))
    }

    @Test
    fun `编码每行一条且以换行结尾`() {
        val text = SyncCodec.encodeAll(listOf(op(1), op(2)))
        assertEquals(2, text.trimEnd().lines().size)
        assertTrue(text.endsWith("\n"))
    }

    @Test
    fun `画廊主键能拆回去`() {
        assertEquals("eh" to 123L, parseGallerySyncKey(gallerySyncKey("eh", 123)))
        assertEquals("hitomi" to 45L, parseGallerySyncKey(gallerySyncKey("hitomi", 45)))
        assertNull(parseGallerySyncKey("eh:"))
        assertNull(parseGallerySyncKey(":123"))
        assertNull(parseGallerySyncKey("没有任何冒号"))
        assertNull(parseGallerySyncKey("eh:abc"))
    }
}
