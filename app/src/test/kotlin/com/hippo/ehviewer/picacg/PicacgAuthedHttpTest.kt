package com.hippo.ehviewer.picacg

import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import com.ehviewer.core.source.picacg.PicacgCredentialStore
import com.ehviewer.core.source.picacg.PicacgSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 记录请求；返回预设的状态码序列。 */
private class RecordingHttp(private val statuses: MutableList<Int>) : SourceHttp {
    val calls = mutableListOf<Map<String, String>>()
    val methods = mutableListOf<String>()

    private fun next(): Int = if (statuses.isEmpty()) 200 else statuses.removeAt(0)

    override suspend fun get(url: String, headers: Map<String, String>, range: LongRange?): SourceResponse {
        calls += headers
        methods += "GET"
        return SourceResponse(status = next(), body = "{}".encodeToByteArray())
    }

    override suspend fun post(url: String, headers: Map<String, String>, body: ByteArray): SourceResponse {
        calls += headers
        methods += "POST"
        return SourceResponse(status = next(), body = "{}".encodeToByteArray())
    }
}

private class Store(var email: String? = "a@b.c", var password: String? = "secret") : PicacgCredentialStore {
    override suspend fun email(): String? = email
    override suspend fun password(): String? = password
    override suspend fun save(email: String, password: String) {
        this.email = email
        this.password = password
    }

    override suspend fun clear() {
        email = null
        password = null
    }
}

/**
 * 401 → 重登一次 → 重放。只重放一次，失败就交给 core 映射成 Unauthorized。
 */
class PicacgAuthedHttpTest {

    private fun session(
        store: Store = Store(),
        signIn: suspend (String, String) -> String = { _, _ -> "jwt-new" },
    ) = PicacgSession(store, signIn)

    private val authed = mapOf("authorization" to "jwt-old", "signature" to "sig")

    @Test
    fun successPassesThroughWithoutRelogin() = runBlocking {
        val http = RecordingHttp(mutableListOf(200))
        var signInCalls = 0
        val session = session { _, _ ->
            signInCalls++
            "jwt-new"
        }
        val client = PicacgAuthedHttp(http, session)

        val response = client.get("https://p.example/comics", authed, null)

        assertEquals(200, response.status)
        assertEquals(1, http.calls.size)
        assertEquals(0, signInCalls)
    }

    // 401：重登一次，重放时只换 authorization，签名不用重算
    @Test
    fun unauthorizedTriggersOneReloginAndReplaysWithNewToken() = runBlocking {
        val http = RecordingHttp(mutableListOf(401, 200))
        var signInCalls = 0
        val session = session { _, _ ->
            signInCalls++
            "jwt-new"
        }
        val client = PicacgAuthedHttp(http, session)

        val response = client.get("https://p.example/comics", authed, null)

        assertEquals(200, response.status)
        assertEquals(2, http.calls.size)
        assertEquals(1, signInCalls)
        assertEquals("jwt-new", http.calls[1]["authorization"])
        assertEquals("sig", http.calls[1]["signature"])
    }

    // 登录请求本身没有 authorization：401 不重放（密码错重放也没用）
    @Test
    fun unauthorizedWithoutAuthorizationIsNotRetried() = runBlocking {
        val http = RecordingHttp(mutableListOf(401))
        var signInCalls = 0
        val session = session { _, _ ->
            signInCalls++
            "jwt-new"
        }
        val client = PicacgAuthedHttp(http, session)

        val response = client.post(
            "https://p.example/auth/sign-in",
            mapOf("signature" to "sig"),
            "{}".encodeToByteArray(),
        )

        assertEquals(401, response.status)
        assertEquals(1, http.calls.size)
        assertEquals(0, signInCalls)
    }

    // 重登失败：保留第一次的 401，交给 core 报 Unauthorized
    @Test
    fun failedReloginKeepsOriginalUnauthorized() = runBlocking {
        val http = RecordingHttp(mutableListOf(401))
        val session = session { _, _ -> throw SourceException.Unauthorized("登录失效") }
        val client = PicacgAuthedHttp(http, session)

        val response = client.get("https://p.example/comics", authed, null)

        assertEquals(401, response.status)
        assertEquals(1, http.calls.size)
    }

    // 重放还是 401：只重放一次，不循环
    @Test
    fun replayStopsAfterSecondUnauthorized() = runBlocking {
        val http = RecordingHttp(mutableListOf(401, 401))
        var signInCalls = 0
        val session = session { _, _ ->
            signInCalls++
            "jwt-new"
        }
        val client = PicacgAuthedHttp(http, session)

        val response = client.get("https://p.example/comics", authed, null)

        assertEquals(401, response.status)
        assertEquals(2, http.calls.size)
        assertEquals(1, signInCalls)
    }

    // POST 也要走重登（搜索是 POST）
    @Test
    fun postAlsoRelogins() = runBlocking {
        val http = RecordingHttp(mutableListOf(401, 200))
        val session = session { _, _ -> "jwt-new" }
        val client = PicacgAuthedHttp(http, session)

        val response = client.post("https://p.example/comics/advanced-search?page=1", authed, "{}".encodeToByteArray())

        assertEquals(200, response.status)
        assertEquals(listOf("POST", "POST"), http.methods)
        assertTrue(http.calls[1].containsKey("authorization"))
    }
}
