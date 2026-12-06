package com.ehviewer.core.source.picacg

import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

/**
 * JSON → 契约模型的映射。样本按真机响应形状手写（账号到位后可以换成真实录制的 json），
 * 不联网。
 */
class PicacgMapperTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private fun thumb(server: String = "https://storage1.picacomic.com", path: String = "thumbnails/abc.jpg") = PicacgThumb(fileServer = server, path = path)

    @Test
    fun joinsStaticUrl() {
        assertEquals(
            "https://storage1.picacomic.com/static/thumbnails/abc.jpg",
            PicacgMapper.staticUrl(thumb()),
        )
        // 服务端两种写法都见过：fileServer 带尾斜杠、path 带头斜杠
        assertEquals(
            "https://storage1.picacomic.com/static/thumbnails/abc.jpg",
            PicacgMapper.staticUrl(PicacgThumb("https://storage1.picacomic.com/", "/thumbnails/abc.jpg")),
        )
        // 缺一半就别拼出半截 URL
        assertNull(PicacgMapper.staticUrl(PicacgThumb("", "x.jpg")))
        assertNull(PicacgMapper.staticUrl(PicacgThumb("https://a", "")))
        assertNull(PicacgMapper.staticUrl(null))
    }

    // 画质必须进缓存 key，否则换档位命中旧图
    @Test
    fun cacheKeyCarriesImageQuality() {
        val url = "https://storage1.picacomic.com/static/x.jpg"
        assertTrue(PicacgMapper.imageCacheKey(url, "original") != PicacgMapper.imageCacheKey(url, "low"))
        assertTrue(PicacgMapper.imageCacheKey(url, "original").contains(url))
    }

    @Test
    fun mapsComicToGalleryCard() {
        val comic = json.decodeFromString<PicacgComic>(
            """
            {
              "_id": "5f1e2d3c4b5a6978",
              "title": "テスト本",
              "author": "fei",
              "chineseTeam": "汉化组",
              "tags": ["巨乳", "中出"],
              "categories": ["女裝"],
              "likesCount": 1234,
              "pagesCount": 42,
              "epsCount": 2,
              "updated_at": "2026-12-01T10:00:00.000Z",
              "thumb": {"fileServer": "https://storage1.picacomic.com", "path": "thumbnails/abc.jpg"}
            }
            """,
        )
        val card = PicacgMapper.gallery(comic)
        assertEquals(SourceId.PICACG, card.source)
        assertEquals("5f1e2d3c4b5a6978", card.id)
        assertEquals("テスト本", card.title)
        assertEquals("fei", card.subtitle)
        assertEquals(42, card.pageCount)
        assertEquals(
            "https://storage1.picacomic.com/static/thumbnails/abc.jpg",
            card.cover?.primaryUrl,
        )
        // 标签和分类都进 SourceTag，namespace 分开
        assertEquals(3, card.tags.size)
        assertEquals(listOf("tag", "tag", "category"), card.tags.map { it.namespace })
        assertEquals("女裝", card.tags.last().name)
    }

    // 官方接口里 likesCount 有时是字符串（PicaComic 用 int.parse(toString()) 兜的就是这个）
    @Test
    fun acceptsNumericFieldsAsStrings() {
        val comic = json.decodeFromString<PicacgComic>(
            """{"_id":"x","title":"t","likesCount":"987","pagesCount":"12","epsCount":"3"}""",
        )
        assertEquals(987, comic.likes)
        assertEquals(12, comic.pages)
        assertEquals(3, comic.episodes)
    }

    @Test
    fun buildsChaptersInReadingOrder() {
        val chapters = PicacgMapper.episodes(listOf("第1话", "第2话", "第3话"))
        assertEquals(3, chapters.size)
        assertEquals(listOf("1", "2", "3"), chapters.map { it.id })
        assertEquals(listOf(0, 1, 2), chapters.map { it.index })
        assertEquals("第2话", chapters[1].title)
    }

    @Test
    fun chapterOrderDefaultsToFirst() {
        assertEquals(1, PicacgMapper.chapterOrder(null))
        assertEquals(1, PicacgMapper.chapterOrder("  "))
        assertEquals(3, PicacgMapper.chapterOrder("3"))
        // 不是数字就报错，别悄悄从头读
        assertFailsWith<SourceException.Parse> { PicacgMapper.chapterOrder("abc") }
        assertFailsWith<SourceException.Parse> { PicacgMapper.chapterOrder("0") }
    }

    @Test
    fun mapsPageThumbsAndSkipsBrokenOnes() {
        val pages = PicacgMapper.pages(
            listOf(
                thumb(path = "a.jpg"),
                PicacgThumb("", "broken.jpg"),
                thumb(path = "c.jpg"),
            ),
        )
        assertEquals(2, pages.size)
        assertTrue(pages[0].primaryUrl.endsWith("/static/a.jpg"))
        assertTrue(pages[1].primaryUrl.endsWith("/static/c.jpg"))
    }

    @Test
    fun buildsDetailWithChaptersAndMeta() {
        val comic = json.decodeFromString<PicacgComic>(
            """{"_id":"c1","title":"t","author":"fei","chineseTeam":"组","_creator":{"name":"投稿人"}}""",
        )
        val detail = PicacgMapper.detail(
            comic = comic,
            pageThumbs = listOf(thumb(path = "1.jpg"), thumb(path = "2.jpg")),
            chapters = PicacgMapper.episodes(listOf("第1话", "第2话")),
        )
        assertEquals("c1", detail.gallery.id)
        assertEquals(2, detail.pages.size)
        assertEquals(listOf("fei"), detail.artists)
        assertEquals(listOf("组"), detail.groups)
        assertEquals("投稿人", detail.uploader)
        assertEquals(2, detail.chapters.size)
    }

    // 空的作者/汉化组不要变成 [""]，浏览器和详情页会显示一个空白项
    @Test
    fun blankMetaBecomesEmptyList() {
        val detail = PicacgMapper.detail(
            comic = PicacgComic(id = "c", title = "t", author = "", chineseTeam = ""),
            pageThumbs = emptyList(),
            chapters = emptyList(),
        )
        assertEquals(emptyList(), detail.artists)
        assertEquals(emptyList(), detail.groups)
        assertNull(detail.uploader)
    }
}
