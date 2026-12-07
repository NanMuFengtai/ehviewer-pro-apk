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
 * 没有真账号，所以「字段名、方法、成功/失败码」全靠这份假传输层钉住。
 * 重点不是「能收藏」，而是：
 * - 加入和移出走**两个不同路径**（`/favorite`、`/unfavorite`）；
 * - 未登录时**不发请求**，直接 Unauthorized（UI 据此把菜单项置灰）；
 * - 服务端 200 但信封 code != 0 也是失败，不能当成功。
 */
private class RecordingHttp(
    private val reply: (url: String, method: String) -> SourceResponse,
) : SourceHttp {
    data class Call(val url: String, val method: String, val headers: Map<String, String>, val body: String)

    val calls = mutableListOf<Call>()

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

    @Test
    fun addFavoritePostsToFavoritePath() = runBlocking {
        val http = RecordingHttp { _, _ -> ok() }
        picacg(http).setFavorite(id, true)

        val call = http.calls.single()
        assertEquals("POST", call.method)
        assertTrue(call.url.endsWith("/comics/$id/favorite"), call.url)
        // 签名头必须在（picacg 所有业务请求都要），token 由会话给
        assertEquals("jwt-token", call.headers["authorization"])
        assertTrue(call.headers.containsKey("signature"), call.headers.toString())
    }

    @Test
    fun removeFavoriteUsesUnfavoritePath() = runBlocking {
        val http = RecordingHttp { _, _ -> ok() }
        picacg(http).setFavorite(id, false)

        val call = http.calls.single()
        assertEquals("POST", call.method)
        assertTrue(call.url.endsWith("/comics/$id/unfavorite"), call.url)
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
        // 服务端 200 但信封里是 401：这条不处理，界面就会「显示收藏成功、其实没收藏」
        val http = RecordingHttp {
                _,
                _,
            ->
            ok("""{"code":1005,"message":"unauthorized","error":1005,"data":{}}""")
        }
        assertFailsWith<SourceException.Unauthorized> {
            picacg(http).setFavorite(id, true)
        }
    }

    @Test
    fun httpErrorBecomesSourceException(): Unit = runBlocking {
        val http = RecordingHttp { _, _ -> ok("""{"error":"boom"}""", status = 500) }
        assertFailsWith<SourceException.Http> {
            picacg(http).setFavorite(id, true)
        }
    }

    @Test
    fun favoriteStateReadsIsFavourite(): Unit = runBlocking {
        val http = RecordingHttp { _, _ ->
            ok(
                """{"code":200,"message":"success","data":{"comic":{"_id":"$id","title":"t","author":"a",""" +
                    """"pagesCount":12,"isFavourite":true,"tags":[],"categories":[]}}}""",
            )
        }
        val state = picacg(http).favoriteState(id)
        assertTrue(state)
        assertTrue(http.calls.single().url.endsWith("/comics/$id"))
    }

    @Test
    fun favoritesListIsPaged(): Unit = runBlocking {
        val http = RecordingHttp { url, _ ->
            if (url.startsWith("https://picaapi.picacomic.com/users/favorites")) {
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
        assertTrue(http.calls.single().url.contains("/users/favorites?page=1"), http.calls.single().url)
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
