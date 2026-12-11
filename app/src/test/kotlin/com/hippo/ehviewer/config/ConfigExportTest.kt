package com.hippo.ehviewer.config

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 配置导出 / 导入的编解码。
 *
 * 为什么值得单测：这是「用户以为备份好了」的路径。序列化丢一个类型、或者把
 * Set 写成数组导回来变成 List，都会在导入后把设置写坏，而且当场看不出来。
 */
class ConfigExportTest {

    @Test
    fun roundTripKeepsEveryValueType() {
        val values = mapOf(
            "theme_2" to 1,
            "reading_mode" to "RTL",
            "auto_updates" to true,
            "read_cache_size" to 16L,
            "zip_threshold" to 2.5f,
            "scale" to 1.5,
            "blocked" to setOf("a", "b"),
            "raw" to byteArrayOf(1, 2, 3, -1),
        )
        val decoded = ConfigExport.decode(ConfigExport.encode(values))

        assertEquals(1, decoded["theme_2"])
        assertEquals("RTL", decoded["reading_mode"])
        assertEquals(true, decoded["auto_updates"])
        assertEquals(16L, decoded["read_cache_size"])
        assertEquals(2.5f, decoded["zip_threshold"])
        assertEquals(1.5, decoded["scale"])
        assertEquals(setOf("a", "b"), decoded["blocked"])
        assertArrayEquals(byteArrayOf(1, 2, 3, -1), decoded["raw"] as ByteArray)
    }

    @Test
    fun rejectsForeignFileWithAReadableMessage() {
        assertThrows(IllegalArgumentException::class.java) {
            // 没有 format 字段的 JSON 不能当成配置文件，否则会静默什么都不做
            ConfigExport.decode("""{"hello":"world"}""")
        }
    }

    @Test
    fun rejectsFileFromNewerFormat() {
        val text = """{"format":99,"settings":{}}"""
        val error = assertThrows(IllegalArgumentException::class.java) { ConfigExport.decode(text) }
        assertTrue("提示里要带上版本号", error.message!!.contains("99"))
    }

    @Test
    fun emptySettingsStillDecodesToEmptyMap() {
        assertEquals(emptyMap<String, Any>(), ConfigExport.decode("""{"format":1,"settings":{}}"""))
    }

    @Test
    fun fileNameIsStableAndDated() {
        val name = ConfigExport.suggestFileName(java.time.LocalDateTime.of(2026, 12, 11, 20, 30, 5))
        assertEquals("hentaiworld-config-20261211-203005.json", name)
    }
}
