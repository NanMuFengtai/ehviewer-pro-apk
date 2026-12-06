package com.hippo.ehviewer.ui

import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.source.picacg.PicacgId
import com.hippo.ehviewer.download.source.DownloadChapters
import com.hippo.ehviewer.download.source.DownloadManifest
import com.hippo.ehviewer.download.source.DownloadManifests
import com.hippo.ehviewer.download.source.FileSystemStoreIo
import com.hippo.ehviewer.download.source.ManifestPage
import com.hippo.ehviewer.spider.perFilename
import com.hippo.ehviewer.ui.reader.ReaderScreenArgs
import java.nio.file.Files
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * 下载页章节表「点一话」→ 阅读器参数。
 *
 * 钉住两件事：
 * 1. 章节 id 原样透传（点第 2 话就是 `chapter="2"`，不串成 "1" 或下标 "1"）
 * 2. picacg 的 id 用完整 `gidText`，没有才退回 60 bit 前缀；其它站点行为不变
 */
class ChapterReaderArgsTest {
    private val fs = FileSystem.SYSTEM
    private lateinit var root: Path

    @Before
    fun setUp() {
        root = Files.createTempDirectory("chapter-args").toOkioPath()
        fs.createDirectories(root)
    }

    @After
    fun tearDown() {
        fs.deleteRecursively(root)
    }

    @Test
    fun `picacg 透传章节 id 并用完整 id`() {
        val args = readerArgsForChapter(
            site = SiteKey.PICACG,
            gid = 429990078598931958,
            gidText = "5f7a1b2c3d4e5f6a7b8c9d0e",
            chapterId = "2",
        )
        val picacg = args as ReaderScreenArgs.Picacg
        assertEquals("5f7a1b2c3d4e5f6a7b8c9d0e", picacg.id)
        assertEquals("2", picacg.chapter)
        assertEquals(0, picacg.page)
    }

    @Test
    fun `没有 gidText 时退回前缀`() {
        val gid = 429990078598931958
        val args = readerArgsForChapter(SiteKey.PICACG, gid, null, "1") as ReaderScreenArgs.Picacg
        assertEquals(PicacgId.prefixOf(gid), args.id)
        assertEquals("1", args.chapter)
    }

    @Test
    fun `单话源站点行为不变`() {
        val hitomi = readerArgsForChapter(SiteKey.HITOMI, 4383139, null, "1") as ReaderScreenArgs.Hitomi
        assertEquals("4383139", hitomi.id)
        assertEquals(0, hitomi.page)

        val htmanga = readerArgsForChapter(SiteKey.HTMANGA, 410306, null, "1") as ReaderScreenArgs.Htmanga
        assertEquals("410306", htmanga.id)
    }

    @Test
    fun `章节表第二话点进去就是第二话`() {
        writeChapter(dirName = "01-第一话", chapterId = "1", title = "第一話", pages = 3)
        writeChapter(dirName = "02-第二话", chapterId = "2", title = "第二話", pages = 3)
        val summary = requireNotNull(DownloadChapters.read(root, FileSystemStoreIo(fs)))
        val second = summary.chapters[1]

        val args = readerArgsForChapter(
            site = SiteKey.PICACG,
            gid = 429990078598931958,
            gidText = "5f7a1b2c3d4e5f6a7b8c9d0e",
            chapterId = requireNotNull(second.id),
        ) as ReaderScreenArgs.Picacg

        // 章节名是第二話、id 是清单里的 "2"：不能把第一话的 "1" 带过去
        assertEquals("第二話", second.title)
        assertEquals("2", args.chapter)
    }

    private fun writeChapter(dirName: String, chapterId: String, title: String, pages: Int) {
        val dir = root / dirName
        fs.createDirectories(dir)
        val manifest = DownloadManifest(
            site = "picacg",
            galleryId = "5f7a1b2c3d4e5f6a7b8c9d0e",
            title = title,
            chapterId = chapterId,
            pages = (0 until pages).map { index -> ManifestPage(url = "https://example.invalid/$index.jpg", ext = "jpg") },
            savedAt = 0,
        )
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        fs.write(dir / DownloadManifests.FILE_NAME) {
            writeUtf8(json.encodeToString(DownloadManifest.serializer(), manifest))
        }
        repeat(pages) { index -> fs.write(dir / perFilename(index, "jpg")) { writeUtf8("image-$index") } }
    }
}
