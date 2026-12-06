package com.ehviewer.core.source.htmanga

import com.ehviewer.core.source.QueryMode
import com.ehviewer.core.source.SourceCapability
import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceQuery
import com.ehviewer.core.source.SourceResponse
import com.ehviewer.core.source.SourceTag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.datetime.Instant

/** 记录 URL、按地址返回假 HTML 的 SourceHttp。 */
private class FakeHttp(private val handler: suspend (url: String) -> SourceResponse) : SourceHttp {
    val urls = mutableListOf<String>()

    override suspend fun get(url: String, headers: Map<String, String>, range: LongRange?): SourceResponse {
        urls += url
        return handler(url)
    }
}

private fun htmlResponse(
    text: String,
    status: Int = 200,
): SourceResponse = SourceResponse(
    status = status,
    body = text.encodeToByteArray(),
    headers = mapOf("content-type" to "text/html; charset=utf-8"),
)

private const val BASE = "https://www.wnacg.com"

class HtmangaSourceTest {
    private fun source(handler: suspend (url: String) -> SourceResponse) = HtmangaSource(FakeHttp(handler).also { http = it }, BASE)

    private lateinit var http: FakeHttp

    // ---------- 列表：最新 ----------

    @Test
    fun latestPageParsesGalleriesAndPaging() = runHtmangaTest {
        val source = source { htmlResponse(LIST_HTML) }
        val page = source.list(SourceQuery(mode = QueryMode.LATEST))
        assertEquals(listOf("$BASE/albums-index-page-1.html"), http.urls)
        assertEquals(2, page.galleries.size)
        val first = page.galleries[0]
        assertEquals("410062", first.id)
        assertEquals("(C93) [まりも屋 (もりまりも)] 聖女ジャンヌメイドでご奉仕 (Fate／Grand Order) [中国翻訳]", first.title)
        assertEquals("https://t4.qy0.ru/data/t/4100/62/17964921136819586.webp", first.cover?.primaryUrl)
        assertEquals(26, first.pageCount)
        assertEquals(Instant.parse("2026-12-06T00:00:00Z"), first.publishedAt)
        assertTrue(page.hasMore)
    }

    @Test
    fun latestNextPageUsesPageNumber() = runHtmangaTest {
        val source = source { htmlResponse(LIST_HTML) }
        source.list(SourceQuery(mode = QueryMode.LATEST, page = 1))
        assertEquals(listOf("$BASE/albums-index-page-2.html"), http.urls)
    }

    // ---------- 搜索 ----------

    @Test
    fun searchEncodesKeywordAndUsesSearchPath() = runHtmangaTest {
        val source = source { htmlResponse(LIST_HTML) }
        val page = source.list(SourceQuery(mode = QueryMode.SEARCH, text = "漢化 test"))
        assertEquals(
            listOf("$BASE/search/?q=%E6%BC%A2%E5%8C%96%20test&f=_all&s=create_time_DESC&syn=yes"),
            http.urls,
        )
        assertEquals(2, page.galleries.size)
    }

    @Test
    fun searchSecondPageUsesIndexPhpWithP() = runHtmangaTest {
        val source = source { htmlResponse(LIST_HTML) }
        source.list(SourceQuery(mode = QueryMode.SEARCH, text = "abc", page = 1))
        assertEquals(
            listOf("$BASE/search/index.php?q=abc&m=&syn=yes&f=_all&s=create_time_DESC&p=2"),
            http.urls,
        )
    }

    @Test
    fun blankSearchDoesNotRequest() = runHtmangaTest {
        val source = source { htmlResponse(LIST_HTML) }
        val page = source.list(SourceQuery(mode = QueryMode.SEARCH, text = "   "))
        assertTrue(page.galleries.isEmpty())
        assertTrue(http.urls.isEmpty())
    }

    // ---------- 分类 ----------

    @Test
    fun categoryFirstPageUsesCatePath() = runHtmangaTest {
        val source = source { htmlResponse(LIST_HTML) }
        source.list(SourceQuery(mode = QueryMode.TAGS, tags = listOf(SourceTag("cate", "1"))))
        assertEquals(listOf("$BASE/albums-index-cate-1.html"), http.urls)
    }

    @Test
    fun categoryNextPageUsesPageCate() = runHtmangaTest {
        val source = source { htmlResponse(LIST_HTML) }
        source.list(SourceQuery(mode = QueryMode.TAGS, tags = listOf(SourceTag("cate", "1")), page = 1))
        assertEquals(listOf("$BASE/albums-index-page-2-cate-1.html"), http.urls)
    }

    @Test
    fun unknownCategoryReturnsEmptyWithoutRequest() = runHtmangaTest {
        val source = source { htmlResponse(LIST_HTML) }
        val page = source.list(SourceQuery(mode = QueryMode.TAGS, tags = listOf(SourceTag("cate", "不存在的分类"))))
        assertTrue(page.galleries.isEmpty())
        assertTrue(http.urls.isEmpty())
    }

    // ---------- 详情 ----------

    @Test
    fun detailMergesDetailMetadataWithImageList() = runHtmangaTest {
        val source = source { url ->
            if (url.contains("photos-gallery-aid-")) htmlResponse(GALLERY_HTML) else htmlResponse(DETAIL_HTML)
        }
        val detail = source.detail("410084")
        assertEquals(
            listOf(
                "$BASE/photos-index-page-1-aid-410084.html",
                "$BASE/photos-gallery-aid-410084.html",
            ),
            http.urls,
        )
        assertEquals("410084", detail.gallery.id)
        assertEquals("[BANANA☆COMIC(プラウドバナナ)]ゴブリン性畜3", detail.gallery.title)
        assertEquals("同人誌／漢化", detail.gallery.kind)
        assertEquals("HonkakuNTR", detail.uploader)
        // 页数以图片表为准
        assertEquals(8, detail.gallery.pageCount)
        assertEquals(8, detail.pages.size)
        assertTrue(detail.pages.all { it.primaryUrl.startsWith("https://img5.qy0.ru/") })
        // 没有防盗链，别给阅读器塞 Referer
        assertTrue(detail.pages.all { it.headers.isEmpty() })
        assertTrue(detail.gallery.tags.any { it.name == "プラウドバナナ" })
    }

    @Test
    fun detailPicksUpRelatedIds() = runHtmangaTest {
        val relatedBlock = """
            <div class="ar_wrap">
              <a class="ar_item" href="/photos-index-aid-410067.html">A</a>
              <a class="ar_item" href="/photos-index-aid-410069.html">B</a>
              <a class="ar_item" href="/photos-index-aid-410067.html">A dup</a>
            </div>
        """.trimIndent()
        val source = source { url ->
            when {
                url.contains("photos-gallery-aid-") -> htmlResponse(GALLERY_HTML)
                else -> htmlResponse(DETAIL_HTML + relatedBlock)
            }
        }
        val detail = source.detail("410084")
        assertEquals(listOf("410067", "410069"), detail.relatedIds)
    }

    @Test
    fun detailWithoutImagesRaisesParse() = runHtmangaTest {
        val source = source { url ->
            if (url.contains("photos-gallery-aid-")) htmlResponse(CAPTCHA_HTML) else htmlResponse(DETAIL_HTML)
        }
        assertFailsWith<SourceException.Parse> { source.detail("410084") }
    }

    // ---------- 失败路径 ----------

    @Test
    fun captchaPageRaisesParse() = runHtmangaTest {
        val source = source { htmlResponse(CAPTCHA_HTML) }
        assertFailsWith<SourceException.Parse> {
            source.list(SourceQuery(mode = QueryMode.LATEST))
        }
    }

    @Test
    fun emptyListPageIsNotAnError() = runHtmangaTest {
        val source = source { htmlResponse(EMPTY_HTML) }
        val page = source.list(SourceQuery(mode = QueryMode.LATEST))
        assertTrue(page.galleries.isEmpty())
        assertFalse(page.hasMore)
    }

    @Test
    fun notFoundRaisesNotFound() = runHtmangaTest {
        val source = source { htmlResponse("not found", status = 404) }
        assertFailsWith<SourceException.NotFound> {
            source.list(SourceQuery(mode = QueryMode.LATEST))
        }
    }

    @Test
    fun unsupportedModeRaisesUnsupported() = runHtmangaTest {
        val source = source { htmlResponse(LIST_HTML) }
        val error = assertFailsWith<SourceException.Unsupported> {
            source.list(SourceQuery(mode = QueryMode.POPULAR))
        }
        assertEquals(SourceCapability.SEARCH, error.capability)
    }
}
