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
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * 多话本离线阅读的查找规则（真目录，okio FileSystem.SYSTEM）。
 *
 * 三条要钉住的：
 * 1. 有话目录就读那话的清单（本地优先）
 * 2. 缺清单 / 目录里没页 → 返回 null（调用方回网络），不拿别的话凑数
 * 3. 话与话之间不串页：两话的 `00000001.jpg` 是不同文件
 */
class ChapterStoreTest {
    private val fs = FileSystem.SYSTEM
    private lateinit var root: Path

    @Before
    fun setUp() {
        root = Files.createTempDirectory("chapter-store").toOkioPath()
        fs.createDirectories(root)
    }

    @After
    fun tearDown() {
        fs.deleteRecursively(root)
    }

    @Test
    fun `有话目录时优先本地`() {
        writeChapter(dirName = "01-第一话", chapterId = "1", pages = 3)
        writeChapter(dirName = "02-第二话", chapterId = "2", pages = 2)
        val store = ChapterStore(root, FileSystemStoreIo(fs))

        val first = requireNotNull(store.find("1"))
        assertEquals("01-第一话", first.dir.name)
        assertEquals(3, first.manifest.pages.size)

        val page = requireNotNull(store.page("1", 0))
        assertEquals("00000001.jpg", page.name)
        assertEquals("01-第一话", page.parent?.name)
    }

    @Test
    fun `缺 pages json 时回网络`() {
        // 目录和页文件都在，但没有清单：不知道每页该是什么扩展名/顺序，只能回网络
        val dir = root / "03-第三话"
        fs.createDirectories(dir)
        fs.write(dir / perFilename(0, "jpg")) { writeUtf8("x") }

        val store = ChapterStore(root, FileSystemStoreIo(fs))
        assertNull(store.find("3"))
        assertNull(store.page("3", 0))
        assertEquals(0, store.completePages("3"))
        // 目录里没有清单就不算「本地有这一话」
        assertEquals(emptyList<LocalChapter>(), store.chapters())
    }

    @Test
    fun `两话切换不串页`() {
        writeChapter(dirName = "01-第一话", chapterId = "1", pages = 3)
        writeChapter(dirName = "02-第二话", chapterId = "2", pages = 3)
        val store = ChapterStore(root, FileSystemStoreIo(fs))

        val firstPageOfChapter1 = requireNotNull(store.page("1", 0))
        val firstPageOfChapter2 = requireNotNull(store.page("2", 0))
        // 文件名一样，但目录不同 → 不是同一个文件
        assertEquals("00000001.jpg", firstPageOfChapter1.name)
        assertEquals("00000001.jpg", firstPageOfChapter2.name)
        assertEquals("01-第一话", firstPageOfChapter1.parent?.name)
        assertEquals("02-第二话", firstPageOfChapter2.parent?.name)

        // 第 2 话缺一页：只影响第 2 话，第 1 话同一页号照样在
        fs.delete(root / "02-第二话" / "00000002.jpg")
        assertNull(store.page("2", 1))
        assertNotNull(store.page("1", 1))
        assertEquals(2, store.completePages("2"))
        assertEquals(3, store.completePages("1"))
    }

    @Test
    fun `单话源仍按根目录读`() {
        // hitomi / 绅士漫画：清单在书名目录根上，没有子目录
        writeChapter(dirName = null, chapterId = null, pages = 2, ext = "webp")
        val store = ChapterStore(root, FileSystemStoreIo(fs))

        val chapter = requireNotNull(store.find(null))
        assertEquals(root, chapter.dir)
        assertNotNull(store.page(null, 0))
        // 传了章节 id 也回落到根目录（单话本被上层当成一章时）
        assertNotNull(store.page("1", 1))
        assertEquals(2, store.completePages(null))
    }

    @Test
    fun `老文件没写 chapterId 时按目录名前缀兜底`() {
        // v1 早先的清单只有 site/galleryId/title/pages
        writeChapter(dirName = "02-第二话", chapterId = null, pages = 1)
        val store = ChapterStore(root, FileSystemStoreIo(fs))

        val found = requireNotNull(store.find("2"))
        assertEquals("02-第二话", found.dir.name)
        assertNotNull(store.page("2", 0))
        // 没有对应目录的话不硬凑：只有一个话目录也不许把第 5 话对到第 2 话
        assertNull(store.find("5"))
        assertNull(store.page("5", 0))
    }

    @Test
    fun `拿到 LocalChapter 后计数和按 id 查一致`() {
        writeChapter(dirName = "01-第一话", chapterId = "1", pages = 3)
        writeChapter(dirName = "02-第二话", chapterId = "2", pages = 3)
        fs.delete(root / "02-第二话" / "00000002.jpg")
        val store = ChapterStore(root, FileSystemStoreIo(fs))

        // 详情页一次扫完各话再用重载，不能和按 id 查出来的数不一样（否则章节行会飘）
        val chapters = store.chapters()
        assertEquals(2, chapters.size)
        chapters.forEach { assertEquals(store.completePages(it.id), store.completePages(it)) }
        assertEquals(3, store.completePages(requireNotNull(store.find("1"))))
        assertEquals(2, store.completePages(requireNotNull(store.find("2"))))
    }

    private fun writeChapter(dirName: String?, chapterId: String?, pages: Int, ext: String = "jpg") {
        val dir = if (dirName == null) root else root / dirName
        fs.createDirectories(dir)
        val manifest = DownloadManifest(
            site = "picacg",
            galleryId = "5f7a1b2c3d4e5f6a7b8c9d0e",
            title = "测试书 ${dirName ?: "单话"}",
            chapterId = chapterId,
            pages = (0 until pages).map { index ->
                ManifestPage(url = "https://example.invalid/${dirName ?: "root"}/$index.$ext", ext = ext)
            },
            savedAt = 0,
        )
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val text = json.encodeToString(DownloadManifest.serializer(), manifest)
        fs.write(dir / DownloadManifests.FILE_NAME) { writeUtf8(text) }
        repeat(pages) { index -> fs.write(dir / perFilename(index, ext)) { writeUtf8("image-$index") } }
    }

    @Suppress("unused")
    private fun Path.readText(): String = fs.source(this).buffer().use { it.readUtf8() }
}
