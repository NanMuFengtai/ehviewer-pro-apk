package com.hippo.ehviewer.picacg

import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.picacg.PicacgCredentialStore
import com.ehviewer.core.source.picacg.PicacgSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 内存版凭据存储；不碰 AndroidKeyStore，单测里能跑。 */
private class FakeStore(var email: String? = null, var password: String? = null) : PicacgCredentialStore {
    var cleared = false
    override suspend fun email(): String? = email
    override suspend fun password(): String? = password
    override suspend fun save(email: String, password: String) {
        this.email = email
        this.password = password
    }

    override suspend fun clear() {
        email = null
        password = null
        cleared = true
    }
}

/**
 * 登录态：登录、冷启动恢复、401 重登、拉闸。
 *
 * 服务端没有 refresh 接口，重登就是拿存的密码再登一次——所以「失败别反复试」是硬要求，
 * 否则会把账号撞进风控。
 */
class PicacgSessionTest {

    private fun session(
        store: FakeStore,
        signIn: suspend (String, String) -> String,
    ) = PicacgSession(store, signIn)

    @Test
    fun loginStoresTokenAndCredentials() = runBlocking {
        val store = FakeStore()
        val session = session(store) { email, password ->
            assertEquals("a@b.c", email)
            assertEquals("secret", password)
            "jwt-1"
        }
        session.login("a@b.c", "secret")

        assertTrue(session.signedIn)
        assertEquals("jwt-1", session.currentToken())
        assertEquals(mapOf("authorization" to "jwt-1"), session.authHeaders())
        assertEquals("a@b.c", store.email)
        assertEquals("secret", store.password)
        assertEquals("a@b.c", session.email)
        assertNull(session.lastError)
    }

    // 密码错：不落盘、不覆盖本地已存的那份
    @Test
    fun failedLoginDoesNotTouchStoredCredentials() = runBlocking {
        val store = FakeStore(email = "old@x.y", password = "old-pass")
        val session = session(store) { _, _ -> throw SourceException.Unauthorized("账号或密码不正确") }

        val error = runCatching { session.login("new@x.y", "bad") }.exceptionOrNull()
        assertTrue(error is SourceException.Unauthorized)

        assertFalse(session.signedIn)
        assertEquals("old@x.y", store.email)
        assertEquals("old-pass", store.password)
    }

    // 冷启动：存过凭据就自动登一次
    @Test
    fun restoreLogsInFromStoredCredentials() = runBlocking {
        val store = FakeStore(email = "a@b.c", password = "secret")
        val session = session(store) { _, _ -> "jwt-restored" }

        assertTrue(session.restore())
        assertTrue(session.signedIn)
        assertEquals("jwt-restored", session.currentToken())
    }

    @Test
    fun restoreWithoutCredentialsFailsQuietly() = runBlocking {
        val session = session(FakeStore()) { _, _ -> error("不该调用登录") }
        assertFalse(session.restore())
        assertFalse(session.signedIn)
    }

    // 401 后重登：拿到新 token
    @Test
    fun refreshAfterUnauthorizedGetsNewToken() = runBlocking {
        val store = FakeStore(email = "a@b.c", password = "secret")
        var calls = 0
        val session = session(store) { _, _ -> "jwt-${++calls}" }
        session.login("a@b.c", "secret")
        val stale = session.currentToken()

        assertTrue(session.refresh(stale))
        assertEquals("jwt-2", session.currentToken())
    }

    // 重登失败：清 token + 拉闸，之后不再拿同一个密码反复撞
    @Test
    fun failedReloginClearsTokenAndStopsRetrying() = runBlocking {
        val store = FakeStore(email = "a@b.c", password = "secret")
        var signInCalls = 0
        val session = session(store) { _, _ ->
            signInCalls++
            throw SourceException.Unauthorized("登录已失效")
        }
        session.restore() // 第一次就失败
        assertFalse(session.signedIn)
        assertEquals(1, signInCalls)

        // 后续请求再 401，不会第二次去试密码
        assertFalse(session.refresh(null))
        assertEquals(1, signInCalls)
        assertFalse(session.signedIn)
    }

    // 并发：别的协程已经刷过了，手里的旧 token 直接换新的，不再发登录请求
    @Test
    fun refreshSkipsWhenAnotherCoroutineAlreadyRefreshed() = runBlocking {
        val store = FakeStore(email = "a@b.c", password = "secret")
        var calls = 0
        val session = session(store) { _, _ -> "jwt-${++calls}" }
        session.login("a@b.c", "secret")
        val stale = session.currentToken() // jwt-1

        assertTrue(session.refresh(stale)) // jwt-2
        assertEquals(2, calls)
        assertTrue(session.refresh(stale)) // stale 已经不是当前 token，直接 true
        assertEquals(2, calls)
    }

    // 1029（时间不同步）从登录里原样抛出，不吞成「密码错」
    @Test
    fun clockSkewSurfacesFromLogin() = runBlocking {
        val session = session(FakeStore()) { _, _ ->
            throw SourceException.Http(400, "https://picaapi.picacomic.com/auth/sign-in", "设备时间与服务器差太多（1029）")
        }
        val error = runCatching { session.login("a@b.c", "x") }.exceptionOrNull()
        assertTrue(error is SourceException.Http)
        assertTrue((error as SourceException.Http).message!!.contains("1029"))
    }

    @Test
    fun logoutClearsEverything() = runBlocking {
        val store = FakeStore()
        val session = session(store) { _, _ -> "jwt" }
        session.login("a@b.c", "secret")

        session.logout()

        assertFalse(session.signedIn)
        assertNull(session.currentToken())
        assertNull(session.email)
        assertEquals(emptyMap<String, String>(), session.authHeaders())
        assertTrue(store.cleared)
    }
}
