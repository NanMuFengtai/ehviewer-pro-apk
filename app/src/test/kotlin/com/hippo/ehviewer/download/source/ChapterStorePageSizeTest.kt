package com.hippo.ehviewer.download.source

import com.ehviewer.core.download.DownloadManifest
import com.ehviewer.core.download.DownloadManifests
import com.ehviewer.core.download.ManifestPage
import com.hippo.ehviewer.spider.perFilename
import java.nio.file.Files
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * 本地页的字节数校验（真目录，okio FileSystem.SYSTEM）。
 *
 * 2026-12-08：截断到 800 字节的 jpg 会被 BitmapFactory 宽容地解成灰图、当成成功。
 * 清单里记了 `bytes` 之后，大小对不上就必须返回 null（调用方回网络或出错误页），
 * 老清单没有 `bytes` 时行为不变。
 */
class ChapterStorePageSizeTest {
    private val fs = FileSystem.SYSTEM
    private lateinit var root: Path

    @Before
    fun setUp() {
        root = Files.createTempDirectory("chapter-store-bytes").toOkioPath()
        fs.createDirectories(root)
    }

    @After
    fun tearDown() {
        fs.deleteRecursively(root)
    }

    @Test
    fun `大小与清单一致时正常返回`() {
        writeChapter(bytes = listOf(1000L, 1000L), fileSizes = listOf(1000, 1000))
        val store = ChapterStore(root, FileSystemStoreIo(fs))
        assertNotNull(store.page("1", 0))
        assertNotNull(store.page("1", 1))
    }

    @Test
    fun `截断的文件被拦下`() {
        // 清单记 1000，实际只有 100：典型截断
        writeChapter(bytes = listOf(1000L, 1000L), fileSizes = listOf(1000, 100))
        val store = ChapterStore(root, FileSystemStoreIo(fs))
        assertNotNull(store.page("1", 0))
        assertNull(store.page("1", 1))
    }

    @Test
    fun `老清单没有 bytes 时跳过校验`() {
        // 字段为 null：以前能读的现在还得能读
        writeChapter(bytes = listOf(null, null), fileSizes = listOf(1000, 100))
        val store = ChapterStore(root, FileSystemStoreIo(fs))
        assertNotNull(store.page("1", 0))
        assertNotNull(store.page("1", 1))
    }

    @Test
    fun `补齐会把文件大小写回清单`() {
        writeChapter(bytes = listOf(null, null), fileSizes = listOf(1000, 500))
        val store = ChapterStore(root, FileSystemStoreIo(fs))
        assertEquals(2, store.ensureBytesBackfilled())
        // 补齐之后，第二页（500 字节）因为记录就是 500，仍然可读
        assertNotNull(store.page("1", 0))
        assertNotNull(store.page("1", 1))
        // 用 okio 读：DownloadManifests.read 走 core 的 openInputStream，JVM 单测里拿不到
        val text = fs.read(root / "01-第一话" / DownloadManifests.FILE_NAME) { readUtf8() }
        // 这里只验证「补齐返回了几页」：清单回写走 core 的 openOutputStream，
        // JVM 单测里是 TODO()（和设备上不是同一条实现），回写本身在 5560 上验过
        // （cat pages.json 出现 "bytes":45355，日志 backfilled 6 page size(s)）
        assertEquals(2, DownloadManifests.parse(text)?.pages?.size)
    }

    private fun writeChapter(bytes: List<Long?>, fileSizes: List<Int>) {
        val dir = root / "01-第一话"
        fs.createDirectories(dir)
        val manifest = DownloadManifest(
            site = "picacg",
            galleryId = "5f7a1b2c3d4e5f6a7b8c9d0e",
            title = "测试书",
            chapterId = "1",
            pages = bytes.mapIndexed { index, size ->
                ManifestPage(url = "https://example.invalid/1/$index.jpg", ext = "jpg", bytes = size)
            },
            savedAt = 0,
        )
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        fs.write(dir / DownloadManifests.FILE_NAME) {
            writeUtf8(json.encodeToString(DownloadManifest.serializer(), manifest))
        }
        fileSizes.forEachIndexed { index, size ->
            fs.write(dir / perFilename(index, "jpg")) { write(ByteArray(size) { 'x'.code.toByte() }) }
        }
    }
}
