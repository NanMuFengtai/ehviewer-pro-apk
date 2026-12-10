package com.ehviewer.core.source.picacg

import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import com.ehviewer.core.source.SourceSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * picacg 网络收藏：请求形状 + 错误映射。
 *
 * 2026-12-10 用真账号把真接口打通了，结论和原来的假设**不一样**：
 * - 列表是 `users/favourite`（英式），美式 `users/favorites` 是 404；
 * - 收藏是**一个开关**：`POST comics/<id>/favourite` 把当前状态取反，
 *   回包 `data.action` 是 `favourite` / `un_favourite`，没有 `/favorite`、`/unfavorite` 两条路径。
 *
 * 所以「要收藏」必须先读详情里的 `isFavourite`：已经一致就不发请求，不一致才切一刀。
 * 不读直接切，界面状态过期时会把用户的意图反过来执行。
 */
private class RecordingHttp(
    private val reply: (url: String, method: String) -> SourceResponse,
) : SourceHttp {
    data class Call(val url: String, val method: String, val headers: Map<String, String>, val body: String)

    val calls = mutableListOf<Call>()
    val posts get() = calls.filter { it.method == "POST" }

    override suspend fun get(url: String, headers: Map<String, String>, range: LongRange?): SourceResponse {
        calls += Call(url, "GET", headers, "")
        return reply(url, "GET")
    }

    override suspend fun post(url: String, headers: Map<String, String>, body: ByteArray): SourceResponse {
        val text = body.decodeToString()
        calls += Call(url, "POST", headers, text)
        return reply(url, "POST")
    }
}

private class Session(override val signedIn: Boolean) : SourceSession {
    override suspend fun authHeaders(): Map<String, String> = if (signedIn) mapOf("authorization" to "jwt-token") else emptyMap()
}

private fun ok(body: String = """{"code":200,"message":"success","data":{}}""", status: Int = 200) = SourceResponse(status = status, body = body.encodeToByteArray())

private fun picacg(http: SourceHttp, signedIn: Boolean = true) = PicacgSource(http = http, session = Session(signedIn))

class PicacgFavoritesTest {

    private val id = "5f7a1b2c3d4e5f6a7b8c9d0e"

    /** 详情回包：收藏状态由参数决定，其余字段够解析就行。 */
    private fun detail(favourite: Boolean) = ok(
        """{"code":200,"message":"success","data":{"comic":{"_id":"$id","title":"t","author":"a",""" +
            """"pagesCount":12,"isFavourite":$favourite,"tags":[],"categories":[]}}}""",
    )

    private val toggleOk = ok("""{"code":200,"message":"success","data":{"action":"favourite"}}""")

    @Test
    fun favouriteWhenNotFavouritedTogglesOnce() = runBlocking {
        val http = RecordingHttp { url, method ->
            if (method == "GET") {
                detail(false)
            } else if (url.endsWith("/favourite")) {
                toggleOk
            } else {
                ok()
            }
        }
        picacg(http).setFavorite(id, true)

        // 先读状态（GET 详情），再 POST 一次开关
        assertEquals(2, http.calls.size, http.calls.joinToString { "${it.method} ${it.url}" })
        assertEquals("GET", http.calls[0].method)
        assertTrue(http.calls[0].url.endsWith("/comics/$id"), http.calls[0].url)
        assertEquals("POST", http.calls[1].method)
        assertTrue(http.calls[1].url.endsWith("/comics/$id/favourite"), "真接口是英式 favourite：${http.calls[1].url}")
        // 签名头必须在（picacg 所有业务请求都要），token 由会话给
        assertEquals("jwt-token", http.calls[1].headers["authorization"])
        assertTrue(http.calls[1].headers.containsKey("signature"), http.calls[1].headers.toString())
    }

    @Test
    fun unfavouriteWhenFavouritedTogglesTheSamePath() = runBlocking {
        val http = RecordingHttp { _, method -> if (method == "GET") detail(true) else toggleOk }
        picacg(http).setFavorite(id, false)

        assertEquals(2, http.calls.size)
        assertTrue(http.posts.single().url.endsWith("/comics/$id/favourite"), http.posts.single().url)
    }

    @Test
    fun noPostWhenAlreadyInDesiredState() = runBlocking {
        // 状态已经一致：不能白切一刀，否则界面显示「已收藏」、服务端却被切走
        val http = RecordingHttp { _, _ -> detail(true) }
        picacg(http).setFavorite(id, true)

        assertEquals(1, http.calls.size)
        assertTrue(http.posts.isEmpty(), "只该读一次详情，不该 POST")
    }

    @Test
    fun noPostWhenAlreadyNotFavourited() = runBlocking {
        val http = RecordingHttp { _, _ -> detail(false) }
        picacg(http).setFavorite(id, false)

        assertEquals(1, http.calls.size)
        assertTrue(http.posts.isEmpty())
    }

    @Test
    fun signedOutDoesNotSendRequest() = runBlocking {
        // 未登录时 UI 要能立刻说「先登录」，而不是发一次注定 401 的请求
        val http = RecordingHttp { _, _ -> ok() }
        assertFailsWith<SourceException.Unauthorized> {
            picacg(http, signedIn = false).setFavorite(id, true)
        }
        assertTrue(http.calls.isEmpty())
    }

    @Test
    fun envelopeErrorIsNotSuccess(): Unit = runBlocking {
        // 服务端 200 但信封里是 1005：这条不处理，界面就会「显示收藏成功、其实没收藏」
        val http = RecordingHttp { _, method ->
            if (method == "GET") detail(false) else ok("""{"code":1005,"message":"unauthorized","error":1005,"data":{}}""")
        }
        assertFailsWith<SourceException.Unauthorized> {
            picacg(http).setFavorite(id, true)
        }
    }

    @Test
    fun httpErrorBecomesSourceException(): Unit = runBlocking {
        val http = RecordingHttp { _, method ->
            if (method == "GET") detail(false) else ok("""{"error":"boom"}""", status = 500)
        }
        assertFailsWith<SourceException.Http> {
            picacg(http).setFavorite(id, true)
        }
    }

    @Test
    fun favoriteStateReadsIsFavourite(): Unit = runBlocking {
        val http = RecordingHttp { _, _ -> detail(true) }
        val state = picacg(http).favoriteState(id)
        assertTrue(state)
        assertTrue(http.calls.single().url.endsWith("/comics/$id"))
    }

    @Test
    fun favoritesListUsesBritishSpellingAndIsPaged(): Unit = runBlocking {
        val http = RecordingHttp { url, _ ->
            if (url.contains("/users/favourite")) {
                ok(
                    """{"code":200,"message":"success","data":{"comics":{"docs":[""" +
                        """{"_id":"$id","title":"收藏的","author":"a","pagesCount":12,"tags":[],"categories":[]}""" +
                        """],"total":1,"limit":20,"page":1,"pages":2}}}""",
                )
            } else {
                ok()
            }
        }
        val page = picacg(http).favorites(0)

        assertEquals(1, page.galleries.size)
        assertEquals("收藏的", page.galleries.first().title)
        assertTrue(page.hasMore, "pages=2 时第一页后面还有")
        // 真接口是 users/favourite；美式 /favorites 实测 404
        assertTrue(http.calls.single().url.contains("/users/favourite?page=1"), http.calls.single().url)
        assertTrue(http.calls.single().url.contains("s=dd"), http.calls.single().url)
    }

    @Test
    fun favoritesEmptyPageIsNotAnError(): Unit = runBlocking {
        // 一本收藏都没有是正常状态，不是失败：界面据此显示空态而不是「重试」
        val http = RecordingHttp { _, _ ->
            ok(
                """{"code":200,"message":"success","data":{"comics":{"docs":[],""" +
                    """"total":0,"limit":20,"page":1,"pages":0}}}""",
            )
        }
        val page = picacg(http).favorites(0)
        assertTrue(page.galleries.isEmpty())
        assertEquals(false, page.hasMore)
    }

    @Test
    fun favoritesRequiresLoginWithoutRequest(): Unit = runBlocking {
        val http = RecordingHttp { _, _ -> ok() }
        assertFailsWith<SourceException.Unauthorized> {
            picacg(http, signedIn = false).favorites(0)
        }
        assertTrue(http.calls.isEmpty())
    }
}
