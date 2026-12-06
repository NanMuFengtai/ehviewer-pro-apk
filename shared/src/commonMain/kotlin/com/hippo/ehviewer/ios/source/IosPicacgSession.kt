package com.hippo.ehviewer.ios.source

import com.ehviewer.core.source.SourceSession
import com.hippo.ehviewer.ios.store.Prefs

/**
 * iOS 的 picacg 登录态（[SourceSession] 实现）。
 *
 * 和 Android 的 `PicacgSession` 的差别，以及为什么：
 * - **token 落 Prefs**（NSUserDefaults），不只在内存：iOS 没有「进程活着一整天」的常驻服务，
 *   冷启动后如果 token 只在内存里，每次打开 App 都要重新登录一次。
 * - **不存密码**：Android 为了 401 自动重登，把账号密码加密落盘了；iOS 这版没有 Keystore 等价物，
 *   明文存 NSUserDefaults 不合适，所以只存 token，401 时请用户重新登录。
 *   真机批要做「Keychain + 401 自动重登」时，把 `refresh()` 补上即可，调用点不用改。
 * - token 过期由 core 的 `PicacgSource` 在 HTTP 401 时抛 `SourceException.Unauthorized`，
 *   UI 显示「哔咔需要登录」。
 *
 * 登录入口在设置页（`PicacgAccountRow`），登录本身调 `PicacgSource.signIn`，
 * 成功后把 token 交给这里；源自己不做登录态。
 */
object IosPicacgSession : SourceSession {

    private const val KEY_TOKEN = "picacg.token"
    private const val KEY_EMAIL = "picacg.email"

    private var token: String? = Prefs.getString(KEY_TOKEN)?.takeIf { it.isNotBlank() }

    /** 登录用的邮箱（只用来回填输入框，不参与鉴权）。 */
    var email: String? = Prefs.getString(KEY_EMAIL)?.takeIf { it.isNotBlank() }
        private set

    override val signedIn: Boolean get() = token != null

    override suspend fun authHeaders(): Map<String, String> =
        token?.let { mapOf("authorization" to it) } ?: emptyMap()

    /** 登录成功：token 落盘，下次冷启动直接可用。 */
    fun signIn(token: String, email: String?) {
        this.token = token.takeIf { it.isNotBlank() }
        this.email = email?.trim()?.takeIf { it.isNotBlank() }
        this.token?.let { Prefs.putString(KEY_TOKEN, it) } ?: Prefs.remove(KEY_TOKEN)
        this.email?.let { Prefs.putString(KEY_EMAIL, it) } ?: Prefs.remove(KEY_EMAIL)
    }

    fun signOut() {
        token = null
        email = null
        Prefs.remove(KEY_TOKEN)
        Prefs.remove(KEY_EMAIL)
    }
}
