package com.ehviewer.core.download

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 清单格式的兼容性：iOS 以前手写这份 JSON，现在两端都走 core，老文件必须还能读。
 */
class DownloadManifestsTest {

    /** iOS 旧版手写出来的形状（单话本，没有 chapterId、没有 bytes）。 */
    private val legacySingle = """
        {"version":1,"site":"hitomi","galleryId":"4383139","title":"ISH BARBARIA",
         "pages":[{"url":"https://x.invalid/1.webp","headers":{"referer":"https://hitomi.la/"},"ext":"webp"}],
         "savedAt":1796551202000}
    """.trimIndent()

    /** iOS 新版带字节数的形状（多话本，有 chapterId 和 bytes）。 */
    private val legacyMulti = """
        {"version":1,"site":"picacg","galleryId":"000000640000000000000000","title":"测试本 第1話",
         "chapterId":"1",
         "pages":[{"url":"https://x.invalid/p1.webp","headers":{},"ext":"webp","bytes":9712},
                  {"url":"https://x.invalid/p2.webp","headers":{},"ext":"webp"}],
         "savedAt":1796551202000}
    """.trimIndent()

    @Test
    fun legacySingleChapterManifestParses() {
        val manifest = assertNotNull(DownloadManifests.parse(legacySingle))
        assertEquals("hitomi", manifest.site)
        assertEquals("4383139", manifest.galleryId)
        assertNull(manifest.chapterId)
        assertEquals(1, manifest.pages.size)
        assertEquals("https://x.invalid/1.webp", manifest.pages[0].url)
        assertEquals("https://hitomi.la/", manifest.pages[0].headers["referer"])
        assertEquals("webp", manifest.pages[0].ext)
        assertNull(manifest.pages[0].bytes)
    }

    @Test
    fun legacyMultiChapterManifestWithBytesParses() {
        val manifest = assertNotNull(DownloadManifests.parse(legacyMulti))
        assertEquals("1", manifest.chapterId)
        assertEquals(2, manifest.pages.size)
        assertEquals(9712L, manifest.pages[0].bytes)
        // 第二页没有 bytes：老数据/还没下完
        assertNull(manifest.pages[1].bytes)
    }

    @Test
    fun unknownVersionIsRejected() {
        val future = legacySingle.replace("\"version\":1", "\"version\":99")
        assertNull(DownloadManifests.parse(future))
    }

    @Test
    fun roundTripKeepsEveryField() {
        val original = DownloadManifest(
            site = "picacg",
            galleryId = "000000640000000000000000",
            title = "测试本 第2話",
            chapterId = "2",
            pages = listOf(
                ManifestPage("https://x.invalid/a.webp", mapOf("referer" to "https://a/"), "webp", 1234L),
                ManifestPage("https://x.invalid/b.webp", emptyMap(), "jpg", null),
            ),
            savedAt = 42L,
        )
        val text = DownloadManifests.encodeToString(original)
        val parsed = assertNotNull(DownloadManifests.parse(text))
        assertEquals(original, parsed)
    }

    @Test
    fun writtenJsonContainsVersionAndSavedAt() {
        // encodeDefaults 打开这两项才会出现；iOS 以前就是按这个形状读的
        val manifest = DownloadManifest(
            site = "hitomi",
            galleryId = "1",
            title = "t",
            pages = emptyList(),
        )
        val text = DownloadManifests.encodeToString(manifest)
        assertTrue(text.contains("\"version\":1"))
        assertTrue(text.contains("\"savedAt\":0"))
    }

    @Test
    fun nullFieldsAreOmittedInsteadOfWrittenAsNull() {
        // 空 chapterId / 没有 bytes / 没有 ext 时**不写键**：老文件就是没有这些键
        val manifest = DownloadManifest(
            site = "hitomi",
            galleryId = "1",
            title = "t",
            chapterId = null,
            pages = listOf(ManifestPage("https://x.invalid/1.webp")),
        )
        val text = DownloadManifests.encodeToString(manifest)
        assertFalse(text.contains("\"chapterId\""), "空 chapterId 不该写成 null：$text")
        assertFalse(text.contains("\"bytes\""), "没有字节数就不该有这个键：$text")
        assertFalse(text.contains("\"ext\""), "没有扩展名就不该有这个键：$text")
        // 两种形状读端都吃：省略键和显式 null 都能读回 null
        assertNull(assertNotNull(DownloadManifests.parse(text)).chapterId)
        assertNull(
            assertNotNull(
                DownloadManifests.parse(
                    """{"version":1,"site":"hitomi","galleryId":"1",""" +
                        """"title":"t","chapterId":null,"pages":[],"savedAt":0}""",
                ),
            ).chapterId,
        )
    }

    @Test
    fun encodingMatchesLegacySingleChapterFileByteForByte() {
        // 判据：老文件 parse 回来再序列化，必须和当初写出去的一模一样（不多一个键、不改字段顺序）
        val legacyCompact =
            """{"version":1,"site":"hitomi","galleryId":"4383139","title":"ISH BARBARIA",""" +
                """"pages":[{"url":"https://x.invalid/1.webp","headers":{"referer":"https://hitomi.la/"},""" +
                """"ext":"webp"}],"savedAt":1796551202000}"""
        val manifest = assertNotNull(DownloadManifests.parse(legacySingle))
        assertEquals(legacyCompact, DownloadManifests.encodeToString(manifest))
    }
}
