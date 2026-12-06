package com.hippo.ehviewer.ios.source

import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import com.ehviewer.core.source.picacg.PicacgCredentialStore
import com.ehviewer.core.source.picacg.PicacgFakeHttp
import com.ehviewer.core.source.picacg.PicacgFakeSession
import com.ehviewer.core.source.picacg.PicacgSession
import com.ehviewer.core.source.picacg.PicacgSource
import com.hippo.ehviewer.ios.store.Prefs
import kotlin.concurrent.Volatile

/**
 * iOS 的 picacg 装配点：传输层 + 会话 + 源。
 *
 * 和 Android 的 `PicacgRepository` 同构：
 * - 登录请求走**裸**传输层（那时还没有 token）；
 * - 业务请求走 [AuthedPicacgHttp]（401 → 重登一次 → 重放）；
 * - 假数据把源换成 [PicacgFakeHttp] + [PicacgFakeSession]，不需要账号。
 *
 * **不存密码**：iOS 这版没有 Keychain 封装，`PicacgCredentialStore.password()` 恒为 null，
 * 所以 `restore()` 不会自动登录、401 也不会自动重登——请用户在设置里重新登录。
 * 真机批补 Keychain 后，只要让 `password()` 返回真实密码，重登/恢复会自动生效，别处不用改。
 */
object IosPicacg {

    /**
     * 传输层由平台注入（`IosSources` 在 iosMain 里建 Darwin 客户端）。
     *
     * 这个对象在 commonMain（设置页要用会话），不能直接引用 iosMain 的 `IosSources`，
     * 所以启动时先 [bind] 再取源。
     */
    @Volatile
    private var httpRef: SourceHttp? = null

    fun bind(http: SourceHttp) {
        httpRef = http
    }

    private val http: SourceHttp
        get() = httpRef ?: error("IosPicacg.bind(http) 没有调用")

    private val store = IosPicacgCredentialStore

    /** 登录/刷新用的会话；`signIn` 走裸源，避免 401 装饰器在自己身上重试。 */
    val session: PicacgSession = PicacgSession(store) { email, password ->
        rawSource.signIn(email, password)
    }

    private val rawSource: PicacgSource by lazy {
        PicacgSource(http = http, session = session)
    }

    private val authedHttp: SourceHttp by lazy { AuthedPicacgHttp(http, session) }

    private val realSource: PicacgSource by lazy {
        PicacgSource(http = authedHttp, session = session)
    }

    private val fakeSource: PicacgSource by lazy {
        PicacgSource(http = PicacgFakeHttp, session = PicacgFakeSession)
    }

    /**
     * 假数据模式：只在冒烟里为 true（路由以 `picacg` 开头时自动打开），
     * 正式包没有开关，免得用户以为没登录也能用真站点。
     */
    var fakeMode: Boolean = false

    /** 浏览用的源。切换 [fakeMode] 后要重装进 [CoreSources]。 */
    fun source(): PicacgSource = if (fakeMode) fakeSource else realSource
}

/**
 * 凭证：只记邮箱，不记密码（见 [IosPicacg] 的说明）。
 *
 * `hasCredentials()` 是接口默认实现（邮箱和密码都非空才算），这里 password 恒 null，
 * 所以冷启动不会自动恢复会话——这是刻意的，不是漏了。
 */
private object IosPicacgCredentialStore : PicacgCredentialStore {

    private const val KEY_EMAIL = "picacg.email"

    override suspend fun email(): String? = Prefs.getString(KEY_EMAIL)?.takeIf { it.isNotBlank() }

    override suspend fun password(): String? = null

    override suspend fun save(email: String, password: String) {
        Prefs.putString(KEY_EMAIL, email.trim())
    }

    override suspend fun clear() {
        Prefs.remove(KEY_EMAIL)
    }
}

/**
 * 401 → 重登一次 → 重放（和 Android 的 `PicacgAuthedHttp` 同一套逻辑）。
 *
 * 签名不含 authorization，所以重放只换这一个头。只在请求本来带 authorization 时才重登；
 * 登录请求自己 401 说明密码错，重登没有意义。
 */
private class AuthedPicacgHttp(
    private val delegate: SourceHttp,
    private val session: PicacgSession,
) : SourceHttp {

    override suspend fun get(
        url: String,
        headers: Map<String, String>,
        range: LongRange?,
    ): SourceResponse = withRelogin(headers) { fresh -> delegate.get(url, fresh, range) }

    override suspend fun post(
        url: String,
        headers: Map<String, String>,
        body: ByteArray,
    ): SourceResponse = withRelogin(headers) { fresh -> delegate.post(url, fresh, body) }

    private suspend fun withRelogin(
        headers: Map<String, String>,
        call: suspend (Map<String, String>) -> SourceResponse,
    ): SourceResponse {
        val first = call(headers)
        if (first.status != 401) return first
        val usedToken = headers["authorization"] ?: return first
        if (!session.refresh(usedToken)) return first
        val freshToken = session.currentToken() ?: return first
        return call(headers + ("authorization" to freshToken))
    }
}
