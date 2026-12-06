package com.ehviewer.core.source.picacg

import com.ehviewer.core.source.PopularPeriod
import com.ehviewer.core.source.QueryMode
import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceQuery
import com.ehviewer.core.source.SourceResponse
import com.ehviewer.core.source.SourceSession
import com.ehviewer.core.source.SourceTag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 记录请求、按 URL 返回假响应的传输层。 */
private class FakeHttp(
    private val handler: (url: String, method: String, headers: Map<String, String>, body: String) -> SourceResponse,
) : SourceHttp {
    val calls = mutableListOf<Triple<String, String, Map<String, String>>>()
    val bodies = mutableListOf<String>()

    override suspend fun get(url: String, headers: Map<String, String>, range: LongRange?): SourceResponse {
        calls += Triple(url, "GET", headers)
        return handler(url, "GET", headers, "")
    }

    override suspend fun post(url: String, headers: Map<String, String>, body: ByteArray): SourceResponse {
        val text = body.decodeToString()
        calls += Triple(url, "POST", headers)
        bodies += text
        return handler(url, "POST", headers, text)
    }
}

private class FakeSession(override val signedIn: Boolean, private val token: String = "jwt") : SourceSession {
    override suspend fun authHeaders(): Map<String, String> = if (token.isBlank()) emptyMap() else mapOf("authorization" to token)
}

private fun response(body: String, status: Int = 200): SourceResponse = SourceResponse(status = status, body = body.encodeToByteArray())

private fun comicJson(id: String, title: String, author: String = "fei"): String = """{"_id":"$id","title":"$title","author":"$author","pagesCount":20,""" +
    """"thumb":{"fileServer":"https://s1.picacomic.com","path":"t/$id.jpg"}, """ +
    """"tags":["巨乳"],"categories":["女裝"]}"""

private fun comicsBody(docs: List<String>, pages: Int): String = """{"code":200,"message":"success","data":{"comics":{"docs":[${docs.joinToString(",")}],""" +
    """"total":${docs.size},"limit":20,"page":1,"pages":$pages}}}"""

private fun epsBody(titles: List<String>, pages: Int): String = """{"code":200,"message":"success","data":{"eps":{"docs":[""" +
    titles.joinToString(",") { """{"title":"$it"}""" } +
    """],"total":${titles.size},"page":1,"pages":$pages}}}"""

private fun pagesBody(count: Int, pages: Int = 1): String = """{"code":200,"message":"success","data":{"pages":{"docs":[""" +
    (1..count).joinToString(",") {
        """{"media":{"fileServer":"https://s1.picacomic.com","path":"p/$it.jpg"}}"""
    } +
    """],"total":$count,"page":1,"pages":$pages}}}"""

private const val FIXED_NOW_MS = 1_700_000_000_000L

private fun source(http: SourceHttp, session: SourceSession = FakeSession(true), sort: String = "dd") = PicacgSource(http = http, session = session, sort = sort, clock = { FIXED_NOW_MS })

class PicacgSourceTest {

    @Test
    fun latestPageMapsCardsAndPaging() = runPicacgTest {
        val http = FakeHttp { url, _, _, _ ->
            when {
                url.contains("page=1") -> response(comicsBody(listOf(comicJson("a1", "第一本"), comicJson("a2", "第二本")), pages = 2))
                url.contains("page=2") -> response(comicsBody(listOf(comicJson("a3", "第三本")), pages = 2))
                else -> error("unexpected url: $url")
            }
        }
        val api = source(http)

        val first = api.list(SourceQuery(mode = QueryMode.LATEST, page = 0))
        assertEquals(2, first.galleries.size)
        assertEquals("第一本", first.galleries.first().title)
        assertTrue(first.hasMore)
        // 请求带齐签名头，且 time 来自注入的 clock
        val (url, method, headers) = http.calls.first()
        assertTrue(url.startsWith(PicacgEndpoints.BASE))
        assertEquals("GET", method)
        assertEquals("1700000000", headers["time"])
        assertEquals(64, headers["signature"]!!.length)
        assertEquals("jwt", headers["authorization"])

        val second = api.list(SourceQuery(mode = QueryMode.LATEST, page = 1))
        assertEquals(1, second.galleries.size)
        assertEquals(false, second.hasMore)
    }

    @Test
    fun searchGoesThroughPostWithJsonBody() = runPicacgTest {
        val http = FakeHttp { url, _, _, _ ->
            assertTrue(url.contains("/comics/advanced-search?page=1"))
            response(comicsBody(listOf(comicJson("s1", "搜索结果")), pages = 1))
        }
        val page = source(http).list(SourceQuery(mode = QueryMode.SEARCH, text = "big breasts", pageSize = 20))
        assertEquals(1, page.galleries.size)
        assertEquals("POST", http.calls.single().second)
        // body 不参与签名，但服务端要 keyword/sort
        assertTrue(http.bodies.single().contains("\"keyword\":\"big breasts\""))
        assertTrue(http.bodies.single().contains("\"sort\":\"dd\""))
    }

    @Test
    fun blankSearchReturnsEmptyWithoutRequest() = runPicacgTest {
        val http = FakeHttp { _, _, _, _ -> error("不该发请求") }
        val page = source(http).list(SourceQuery(mode = QueryMode.SEARCH, text = "   "))
        assertEquals(0, page.galleries.size)
        assertEquals(0, http.calls.size)
    }

    @Test
    fun popularPeriodsMapToLeaderboardWindows() = runPicacgTest {
        val seen = mutableListOf<String>()
        val http = FakeHttp { url, _, _, _ ->
            seen += url
            response("""{"code":200,"message":"success","data":{"comics":[${comicJson("p1", "排行")}]}}""")
        }
        val api = source(http)
        api.list(SourceQuery(mode = QueryMode.POPULAR, period = PopularPeriod.TODAY))
        api.list(SourceQuery(mode = QueryMode.POPULAR, period = PopularPeriod.WEEK))
        api.list(SourceQuery(mode = QueryMode.POPULAR, period = PopularPeriod.MONTH))
        assertTrue(seen[0].contains("tt=H24"))
        assertTrue(seen[1].contains("tt=D7"))
        assertTrue(seen[2].contains("tt=D30"))
        // 站点没有全年榜，别静默当 30 天
        assertFailsWith<SourceException.Unsupported> {
            api.list(SourceQuery(mode = QueryMode.POPULAR, period = PopularPeriod.YEAR))
        }
    }

    @Test
    fun tagBrowseUsesCategoryRoute() = runPicacgTest {
        val http = FakeHttp { url, _, _, _ ->
            assertTrue(url.contains("c=%E5%A5%B3%E8%A3%9D"), "分类名要 URL 编码：$url")
            response(comicsBody(listOf(comicJson("c1", "分类结果")), pages = 1))
        }
        val page = source(http).list(
            SourceQuery(mode = QueryMode.TAGS, tags = listOf(SourceTag("category", "女裝"))),
        )
        assertEquals(1, page.galleries.size)
    }

    @Test
    fun relatedAndRandomAreSinglePage() = runPicacgTest {
        val http = FakeHttp { url, _, _, _ ->
            when {
                url.endsWith("/recommendation") ->
                    response("""{"code":200,"message":"success","data":{"comics":[${comicJson("r1", "相关")}]}}""")
                url.endsWith("/comics/random") ->
                    response("""{"code":200,"message":"success","data":{"comics":[${comicJson("z1", "随机")}]}}""")
                else -> error("unexpected url: $url")
            }
        }
        val api = source(http)
        val related = api.list(SourceQuery(mode = QueryMode.RELATED, relatedTo = "a1"))
        assertEquals("相关", related.galleries.single().title)
        assertEquals(false, related.hasMore)

        val random = api.list(SourceQuery(mode = QueryMode.RANDOM))
        assertEquals("随机", random.galleries.single().title)
    }

    // 接口给的话是「新 → 旧」，chapters 要按阅读顺序（旧 → 新）
    @Test
    fun detailWithoutChapterLoadsFirstEpisode() = runPicacgTest {
        val http = FakeHttp { url, _, _, _ ->
            when {
                url.endsWith("/comics/c1") -> response("""{"code":200,"message":"success","data":{"comic":${comicJson("c1", "本子")}}}""")
                url.contains("/eps?page=1") -> response(epsBody(listOf("第2话", "第1话"), pages = 1))
                url.contains("/order/1/pages?page=1") -> response(pagesBody(2))
                url.endsWith("/recommendation") ->
                    response("""{"code":200,"message":"success","data":{"comics":[${comicJson("r9", "相关")}]}}""")
                else -> error("unexpected url: $url")
            }
        }
        val detail = source(http).detail("c1")
        assertEquals("本子", detail.gallery.title)
        assertEquals(listOf("第1话", "第2话"), detail.chapters.map { it.title })
        assertEquals(listOf("1", "2"), detail.chapters.map { it.id })
        assertEquals(2, detail.pages.size)
        assertTrue(detail.pages.first().primaryUrl.endsWith("/static/p/1.jpg"))
        assertEquals(listOf("r9"), detail.relatedIds)
        // 默认取第一话（order=1）
        assertTrue(http.calls.any { it.first.contains("/order/1/pages") })
    }

    @Test
    fun detailWithChapterLoadsThatEpisode() = runPicacgTest {
        val http = FakeHttp { url, _, _, _ ->
            when {
                url.endsWith("/comics/c1") -> response("""{"code":200,"message":"success","data":{"comic":${comicJson("c1", "本子")}}}""")
                url.contains("/eps?page=1") -> response(epsBody(listOf("第2话", "第1话"), pages = 1))
                url.contains("/order/2/pages?page=1") -> response(pagesBody(3))
                url.endsWith("/recommendation") -> response("""{"code":200,"message":"success","data":{"comics":[]}}""")
                else -> error("unexpected url: $url")
            }
        }
        val detail = source(http).detail("c1", chapter = "2")
        assertEquals(3, detail.pages.size)
        assertTrue(http.calls.any { it.first.contains("/order/2/pages") })
    }

    @Test
    fun chapterOutOfRangeIsParseError() = runPicacgTest {
        val http = FakeHttp { url, _, _, _ ->
            when {
                url.endsWith("/comics/c1") -> response("""{"code":200,"message":"success","data":{"comic":${comicJson("c1", "本子")}}}""")
                url.contains("/eps?page=1") -> response(epsBody(listOf("第1话"), pages = 1))
                else -> error("unexpected url: $url")
            }
        }
        assertFailsWith<SourceException.Parse> { source(http).detail("c1", chapter = "9") }
    }

    // 章节列表要翻页
    @Test
    fun episodeTitlesPageThroughAllPages() = runPicacgTest {
        val requested = mutableListOf<String>()
        val http = FakeHttp { url, _, _, _ ->
            requested += url
            when {
                url.contains("/eps?page=1") -> response(epsBody(listOf("3", "2"), pages = 2))
                url.contains("/eps?page=2") -> response(epsBody(listOf("1"), pages = 2))
                else -> error("unexpected url: $url")
            }
        }
        val titles = source(http).api.episodeTitles("c1")
        // 接口顺序 [3,2] + [1]，整体反转 → [1,2,3]
        assertEquals(listOf("1", "2", "3"), titles)
        assertEquals(2, requested.size)
    }

    // 一话的页表也要翻页，且按顺序拼
    @Test
    fun episodePagesConcatenateAllPages() = runPicacgTest {
        val http = FakeHttp { url, _, _, _ ->
            when {
                url.contains("page=1") -> response(pagesBody(2, pages = 2))
                url.contains("page=2") -> response(
                    """{"code":200,"message":"success","data":{"pages":{"docs":[{"media":{"fileServer":"https://s1.picacomic.com","path":"p/3.jpg"}}],"total":3,"page":2,"pages":2}}}""",
                )
                else -> error("unexpected url: $url")
            }
        }
        val pages = source(http).api.episodePages("c1", 1)
        assertEquals(3, pages.size)
        assertTrue(pages.last().path.endsWith("p/3.jpg"))
    }

    // 没登录：直接说清楚，别发请求、也别显示成「没结果」
    @Test
    fun signedOutFailsFastWithoutRequest() = runPicacgTest {
        val http = FakeHttp { _, _, _, _ -> error("不该发请求") }
        val error = assertFailsWith<SourceException.Unauthorized> {
            source(http, session = FakeSession(false, "")).list(SourceQuery(mode = QueryMode.LATEST))
        }
        assertTrue(error.message!!.contains("登录"))
        assertEquals(0, http.calls.size)
    }

    @Test
    fun unauthorizedResponseBecomesUnauthorized() = runPicacgTest {
        val http = FakeHttp { _, _, _, _ -> response("""{"code":401,"error":"1005","message":"unauthorized"}""", status = 401) }
        assertFailsWith<SourceException.Unauthorized> {
            source(http).list(SourceQuery(mode = QueryMode.LATEST))
        }
    }

    // 签名不对时服务端回 200 + 无 data，必须当错误
    @Test
    fun successWithoutDataIsError() = runPicacgTest {
        val http = FakeHttp { _, _, _, _ -> response("""{"code":200,"message":"success"}""") }
        val error = assertFailsWith<SourceException.Parse> {
            source(http).list(SourceQuery(mode = QueryMode.LATEST))
        }
        assertTrue(error.message!!.contains("签名"))
    }

    // 登录：不带 authorization，body 带邮箱密码，成功拿 token
    @Test
    fun signInReturnsTokenWithoutAuthHeader() = runPicacgTest {
        val http = FakeHttp { url, method, headers, body ->
            assertEquals("POST", method)
            assertTrue(url.endsWith("/auth/sign-in"))
            assertTrue(!headers.containsKey("authorization"), "登录请求不该带旧 token")
            assertTrue(body.contains("\"email\":\"a@b.c\""))
            response("""{"code":200,"message":"success","data":{"token":"jwt-abc"}}""")
        }
        val token = source(http).signIn("a@b.c", "secret")
        assertEquals("jwt-abc", token)
    }

    // 密码错是 1004 → Unauthorized（不是笼统的 HTTP 400）
    @Test
    fun signInWithWrongPasswordIsUnauthorized() = runPicacgTest {
        val http = FakeHttp { _, _, _, _ ->
            response("""{"code":400,"error":"1004","message":"invalid email or password"}""", status = 400)
        }
        assertFailsWith<SourceException.Unauthorized> { source(http).signIn("a@b.c", "bad") }
    }

    // 时钟偏差：登录也会 1029，要能原样冒给 UI 提示校准
    @Test
    fun signInSurfacesClockSkew() = runPicacgTest {
        val http = FakeHttp { _, _, _, _ ->
            response("""{"code":400,"error":"1029","message":"time is not sync"}""", status = 400)
        }
        val error = assertFailsWith<SourceException.Http> { source(http).signIn("a@b.c", "x") }
        assertTrue(error.message!!.contains("1029"))
    }
}
