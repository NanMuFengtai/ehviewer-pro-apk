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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * 下载页的章节信息（只读本地 `pages.json`）。
 *
 * 三条要钉住：
 * 1. 多话目录 → 有几话、每话几页，章节名取清单 title
 * 2. 缺清单 / 没下载目录 → null，页面退化成不显示章节行（不是显示 0 話）
 * 3. 单话源（清单在根目录）→ null，卡片保持原来的「6P」
 */
class DownloadChaptersTest {
    private val fs = FileSystem.SYSTEM
    private lateinit var root: Path

    @Before
    fun setUp() {
        root = Files.createTempDirectory("download-chapters").toOkioPath()
        fs.createDirectories(root)
    }

    @After
    fun tearDown() {
        fs.deleteRecursively(root)
    }

    @Test
    fun `多话本读清单里的章节名和页数`() {
        writeChapter(dirName = "01-第一话", chapterId = "1", title = "第一話", pages = 3)
        writeChapter(dirName = "02-第二话", chapterId = "2", title = "第二話", pages = 2)

        val summary = requireNotNull(DownloadChapters.read(root, FileSystemStoreIo(fs)))
        assertEquals(2, summary.chapterCount)
        assertEquals(5, summary.totalPages)
        assertEquals(listOf("第一話", "第二話"), summary.chapters.map { it.title })
        assertEquals(listOf(3, 2), summary.chapters.map { it.pages })
    }

    @Test
    fun `清单没写标题时退成目录名`() {
        writeChapter(dirName = "03-第三话", chapterId = "3", title = "", pages = 1)
        writeChapter(dirName = "04-第四话", chapterId = "4", title = "第四話", pages = 1)

        val summary = requireNotNull(DownloadChapters.read(root, FileSystemStoreIo(fs)))
        assertEquals(listOf("03-第三话", "第四話"), summary.chapters.map { it.title })
    }

    @Test
    fun `缺清单时退化成不显示`() {
        val dir = root / "01-第一话"
        fs.createDirectories(dir)
        fs.write(dir / perFilename(0, "jpg")) { writeUtf8("image-0") }

        assertNull(DownloadChapters.read(root, FileSystemStoreIo(fs)))
    }

    @Test
    fun `单话源不触发章节行`() {
        writeChapter(dirName = null, chapterId = null, title = "ISH BARBARIA", pages = 6)
        assertNull(DownloadChapters.read(root, FileSystemStoreIo(fs)))
    }

    /** 清单里的 `url` 可以是空串：下载页显示只用页数和章节名，不解析地址。 */
    @Test
    fun `url 为空串也能读出章节`() {
        writeChapter(dirName = "01-第一话", chapterId = "1", title = "第一話", pages = 2, url = "")
        val summary = requireNotNull(DownloadChapters.read(root, FileSystemStoreIo(fs)))
        assertEquals(1, summary.chapterCount)
        assertEquals(2, summary.totalPages)
    }

    /** `chapterId` 必须是**字符串**：写成数字会让整份清单解析失败，卡片就退化成「2P」。 */
    @Test
    fun `chapterId 写成数字时清单解析失败`() {
        val dir = root / "01-第一话"
        fs.createDirectories(dir)
        fs.write(dir / DownloadManifests.FILE_NAME) {
            writeUtf8(
                """{"version":1,"site":"picacg","galleryId":"5f7a1b2c3d4e5f6a7b8c9d0e","title":"第一話","chapterId":1,"pages":[{"url":"","ext":"jpg"}]}""",
            )
        }
        assertNull(DownloadChapters.read(root, FileSystemStoreIo(fs)))
    }

    @Test
    fun `目录不存在时返回 null`() {
        assertNull(DownloadChapters.read(root / "不存在", FileSystemStoreIo(fs)))
    }

    private fun writeChapter(dirName: String?, chapterId: String?, title: String, pages: Int, ext: String = "jpg", url: String? = null) {
        val dir = if (dirName == null) root else root / dirName
        fs.createDirectories(dir)
        val manifest = DownloadManifest(
            site = "picacg",
            galleryId = "5f7a1b2c3d4e5f6a7b8c9d0e",
            title = title,
            chapterId = chapterId,
            pages = (0 until pages).map { index ->
                ManifestPage(url = url ?: "https://example.invalid/${dirName ?: "root"}/$index.$ext", ext = ext)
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
        repeat(pages) { index -> fs.write(dir / perFilename(index, ext)) { writeUtf8("image-$index") } }
    }
}
