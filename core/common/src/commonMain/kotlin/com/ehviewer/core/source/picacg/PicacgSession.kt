package com.ehviewer.core.source.picacg

import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceSession
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * picacg 的登录态。
 *
 * 服务端没有 refresh 接口，只有「401 → 用邮箱密码重登一次」。所以：
 * - token 只放内存（进程死掉就没了），密码加密落盘，冷启动用 `restore()` 自动登一次；
 * - 401 由 [PicacgAuthedHttp] 捕获，调 [refresh] 重登并重放一次请求；
 * - **重登失败就把 token 清掉并拉闸**（`reloginDisabled`），避免每个请求都去试一次密码、
 *   把账号试到风控；拉闸后要用户重新登录才会解除；
 * - 1029（时间不同步）不是登录问题，原样抛给 UI 提示校准时间，**不重试**。
 *
 * 密码和 token 一律不进日志。
 */
class PicacgSession(
    private val store: PicacgCredentialStore,
    private val signIn: suspend (email: String, password: String) -> String,
) : SourceSession {

    private val mutex = Mutex()

    @Volatile
    private var token: String? = null

    @Volatile
    private var reloginDisabled: Boolean = false

    @Volatile
    var email: String? = null
        private set

    /** 最近一次登录失败的原因，UI 拿来显示；成功后清空。 */
    @Volatile
    var lastError: String? = null
        private set

    override val signedIn: Boolean get() = token != null

    override suspend fun authHeaders(): Map<String, String> = token?.let { mapOf("authorization" to it) } ?: emptyMap()

    fun currentToken(): String? = token

    /** 存过完整的账号密码（冷启动自动恢复用）。 */
    suspend fun hasSavedCredentials(): Boolean = store.hasCredentials()

    /** 冷启动：存过账号就自动登一次。失败不抛，返回 false 让 UI 显示「请重新登录」。 */
    suspend fun restore(): Boolean {
        if (signedIn) return true
        return runCatching { reloginInternal(force = true) }.getOrDefault(false)
    }

    /**
     * 登录并保存凭据；失败抛 [SourceException]，由 UI 决定文案。
     *
     * 密码只在成功后才落盘：输错了不覆盖本地已存的那份。
     */
    suspend fun login(email: String, password: String): Unit = mutex.withLock {
        val fresh = signIn(email.trim(), password)
        token = fresh
        this.email = email.trim()
        reloginDisabled = false
        lastError = null
        store.save(email.trim(), password)
    }

    suspend fun logout() = mutex.withLock {
        token = null
        email = null
        lastError = null
        reloginDisabled = false
        store.clear()
    }

    /**
     * 401 之后重登。返回 true 表示拿到新 token，可以重放请求。
     *
     * [staleToken] 是刚才被拒的那个 token：如果别的协程已经刷过（token 变了），直接用新的。
     */
    suspend fun refresh(staleToken: String?): Boolean = runCatching {
        reloginInternal(force = false, staleToken = staleToken)
    }.getOrElse { e ->
        if (e is CancellationException) throw e
        false
    }

    private suspend fun reloginInternal(force: Boolean, staleToken: String? = null): Boolean = mutex.withLock {
        if (!force) {
            val current = token
            if (current != null && current != staleToken) return@withLock true
            if (reloginDisabled) return@withLock false
        }
        val savedEmail = store.email() ?: email
        val savedPassword = store.password()
        if (savedEmail.isNullOrBlank() || savedPassword.isNullOrBlank()) {
            token = null
            reloginDisabled = true
            return@withLock false
        }
        try {
            val fresh = signIn(savedEmail, savedPassword)
            token = fresh
            email = savedEmail
            lastError = null
            reloginDisabled = false
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // 登录被拒：清 token 并拉闸，别用同一个密码反复撞
            token = null
            reloginDisabled = true
            lastError = e.message
            false
        }
    }
}
