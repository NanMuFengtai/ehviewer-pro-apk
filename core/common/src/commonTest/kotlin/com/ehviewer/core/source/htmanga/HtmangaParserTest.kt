package com.ehviewer.core.source.htmanga

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HtmangaParserTest {
    // ---------- 列表页 ----------

    @Test
    fun listParsesComicCards() {
        val page = HtmangaParser.parseList(LIST_HTML)
        assertEquals(2, page.comics.size)

        val first = page.comics[0]
        assertEquals("410062", first.id)
        assertEquals("(C93) [まりも屋 (もりまりも)] 聖女ジャンヌメイドでご奉仕 (Fate／Grand Order) [中国翻訳]", first.title)
        assertEquals(26, first.pages)
        assertEquals("2026-12-06", first.postedAt)
        assertEquals("/photos-index-aid-410062.html", first.path)
        // 封面是协议相对地址，必须补成 https
        assertEquals("https://t4.qy0.ru/data/t/4100/62/17964921136819586.webp", first.coverUrl)

        assertEquals("410061", page.comics[1].id)
        assertEquals(52, page.comics[1].pages)
    }

    @Test
    fun listParsesPagination() {
        val page = HtmangaParser.parseList(LIST_HTML)
        assertEquals(2, page.currentPage)
        assertEquals(15396, page.lastPage)
    }

    @Test
    fun emptyListPageGivesNoComics() {
        val page = HtmangaParser.parseList(EMPTY_HTML)
        assertTrue(page.comics.isEmpty())
        assertEquals(1, page.currentPage)
        assertNull(page.lastPage)
    }

    @Test
    fun captchaPageDoesNotCrashAndGivesNothing() {
        val page = HtmangaParser.parseList(CAPTCHA_HTML)
        assertTrue(page.comics.isEmpty())
        assertNull(page.lastPage)
    }

    // ---------- 详情页 ----------

    @Test
    fun detailParsesMetadata() {
        val detail = HtmangaParser.parseDetail(DETAIL_HTML)
        assertEquals("410084", detail.id)
        assertEquals("[BANANA☆COMIC(プラウドバナナ)]ゴブリン性畜3", detail.title)
        assertEquals("https://t4.qy0.ru/data/t/4100/84/17964943351584273.webp", detail.coverUrl)
        assertEquals("同人誌／漢化", detail.category)
        assertEquals(62, detail.pageCount)
        assertEquals("HonkakuNTR", detail.uploader)
        assertTrue("プラウドバナナ" in detail.tags)
        assertTrue(detail.tags.size >= 5)
    }

    @Test
    fun detailParsesThumbnailsAndTheirPagination() {
        val detail = HtmangaParser.parseDetail(DETAIL_HTML)
        assertEquals(2, detail.thumbnails.size)
        assertEquals("https://t4.qy0.ru/data/t/4100/84/17964943351584273.webp", detail.thumbnails[0])
        assertEquals(1, detail.thumbPage)
        assertEquals(6, detail.thumbLastPage)
    }

    @Test
    fun detailOnBrokenHtmlReturnsDefaultsInsteadOfThrowing() {
        val detail = HtmangaParser.parseDetail("<html><body><div class=\"userwrap\"><h2>只有标题")
        assertEquals("只有标题", detail.title)
        assertNull(detail.coverUrl)
        assertEquals(0, detail.pageCount)
        assertTrue(detail.tags.isEmpty())
        assertTrue(detail.thumbnails.isEmpty())
    }

    // ---------- 阅读页（图片表） ----------

    @Test
    fun galleryParsesSignedImageUrls() {
        val images = HtmangaParser.parseGalleryImages(GALLERY_HTML)
        assertEquals(8, images.size)
        assertTrue(images.all { it.startsWith("https://img") })
        assertTrue(images.all { it.contains("?verify=") })
        // 顺序必须和页面一致（001、002、003…），阅读器靠它排页
        assertTrue(images[0].endsWith("001.webp?verify=1796515200-icC5F4UWRQoqlFfadQ573MI-2CXiwSwIp85U1jyPRXE"))
        assertTrue(images[1].contains("/002.webp"))
    }

    @Test
    fun galleryWithoutImagesGivesEmptyList() {
        assertTrue(HtmangaParser.parseGalleryImages(CAPTCHA_HTML).isEmpty())
        assertTrue(HtmangaParser.parseGalleryImages("").isEmpty())
    }

    // ---------- 地址归一化 ----------

    @Test
    fun resolveUrlHandlesProtocolRelativeAndPath() {
        // 详情页封面是四个斜杠
        assertEquals("https://t4.qy0.ru/a.webp", HtmangaParser.resolveUrl("////t4.qy0.ru/a.webp"))
        assertEquals("https://t4.qy0.ru/a.webp", HtmangaParser.resolveUrl("//t4.qy0.ru/a.webp"))
        assertEquals("https://www.wnacg.com/photos-index-aid-1.html", HtmangaParser.resolveUrl("/photos-index-aid-1.html"))
        assertEquals("http://x.test/a.jpg", HtmangaParser.resolveUrl("http://x.test/a.jpg"))
        assertNull(HtmangaParser.resolveUrl(null))
        assertNull(HtmangaParser.resolveUrl("   "))
    }

    // ---------- 实体与坏标记 ----------

    @Test
    fun entitiesAreDecoded() {
        val html = """
            <li class="li gallary_item">
              <div class="pic_box"><a href="/photos-index-aid-7.html"><img src="//h.test/data/t/1/2/3.webp"></a></div>
              <div class="info">
                <div class="title"><a title="A &amp; B &#39;C&#39;">A &amp; B</a></div>
                <div class="info_col">3張圖片，創建於2026-12-06</div>
              </div>
            </li>
        """.trimIndent()
        val comic = HtmangaParser.parseList(html).comics.single()
        assertEquals("A & B 'C'", comic.title)
        assertEquals(3, comic.pages)
    }

    @Test
    fun unclosedTagsStillParseTheList() {
        val html = "<ul><li class=\"li gallary_item\"><div class=\"pic_box\">" +
            "<a href=\"/photos-index-aid-9.html\"><img src=\"//h.test/data/t/1/2/9.webp\"></a>" +
            "<div class=\"info\"><div class=\"info_col\">5張圖片，創建於2026-12-05</div>"
        val page = HtmangaParser.parseList(html)
        assertEquals(1, page.comics.size)
        assertEquals("9", page.comics.single().id)
        assertEquals(5, page.comics.single().pages)
    }
}
