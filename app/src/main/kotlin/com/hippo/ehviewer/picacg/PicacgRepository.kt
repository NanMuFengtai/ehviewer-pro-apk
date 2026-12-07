package com.hippo.ehviewer.picacg

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.picacg.PicacgFake
import com.ehviewer.core.source.picacg.PicacgFakeHttp
import com.ehviewer.core.source.picacg.PicacgFakeSession
import com.ehviewer.core.source.picacg.PicacgSession
import com.ehviewer.core.source.picacg.PicacgSource
import com.hippo.ehviewer.BuildConfig
import com.hippo.ehviewer.Settings

/** 账号页要显示的状态。 */
data class PicacgAccountState(
    val signedIn: Boolean = false,
    val email: String? = null,
    val error: String? = null,
    val checking: Boolean = false,
    val fake: Boolean = false,
)

/**
 * picacg 的装配点：传输层 + 会话 + 源。
 *
 * 两个源实例：登录本身没有 token，走不带 401 重试的裸传输层；
 * 业务请求走 [PicacgAuthedHttp]（401 会重登一次）。签名、错误映射是同一套。
 *
 * **内测假数据**：debug 包打开 `Settings.picacgFake` 后，源换成 [PicacgFakeHttp] +
 * 一个「已登录」的假会话，图片也在本地生成，不联网就能把 UI 走通。
 */
object PicacgRepository {

    private val realHttp: SourceHttp = PicacgHttp

    val session: PicacgSession = PicacgSession(AndroidPicacgCredentialStore) { email, password ->
        realRawSource.signIn(email, password)
    }

    private val realRawSource by lazy { PicacgSource(http = realHttp, session = session) }

    private val authedHttp by lazy { PicacgAuthedHttp(realHttp, session) }

    @Volatile
    private var cachedFake: PicacgSource? = null

    @Volatile
    private var cachedReal: PicacgSource? = null

    /** 内测假数据只在 debug 包生效。 */
    fun fakeMode(): Boolean = BuildConfig.DEBUG && Settings.picacgFake.value

    /** 浏览用的源；开关/设置变了要 [resetSource] 重建。 */
    fun source(): PicacgSource = if (fakeMode()) {
        cachedFake ?: PicacgSource(http = PicacgFakeHttp, session = PicacgFakeSession).also { cachedFake = it }
    } else {
        cachedReal ?: PicacgSource(
            http = authedHttp,
            session = session,
            sort = Settings.picacgSort.value,
            channel = Settings.picacgChannel.value,
            imageQuality = Settings.picacgImageQuality.value,
        ).also { cachedReal = it }
    }

    /** 分流/画质/排序改了以后调用，下一次请求用新参数。 */
    fun resetSource() {
        cachedReal = null
        cachedFake = null
    }

    /**
     * 内测假数据下不恒为 true：`PicacgFake.signedOut` 打开时按「未登录」处理，
     * 这样「网络收藏项置灰」这种只有未登录才出现的界面在设备上才验得到。
     */
    fun signedIn(): Boolean = if (fakeMode()) !PicacgFake.signedOut else session.signedIn

    fun accountEmail(): String? = if (fakeMode()) "内测假数据" else session.email

    var state by mutableStateOf(PicacgAccountState())
        private set

    private var restored = false

    /**
     * 进源/冷启动时恢复会话。
     *
     * 不是只有账号页才需要：冷启动直接点进哔咔列表时，token 只在内存里，
     * 不恢复就会显示「需要登录」。有存过账号密码才自动登一次，没有就老实显示去登录。
     */
    suspend fun restoreIfNeeded() {
        if (fakeMode()) {
            restored = true
            state = PicacgAccountState(signedIn = true, email = "内测假数据", fake = true)
            return
        }
        if (session.signedIn) {
            syncState()
            return
        }
        if (restored) return
        restored = true
        if (!session.hasSavedCredentials()) {
            syncState()
            return
        }
        state = state.copy(checking = true)
        session.restore()
        syncState()
    }

    /** 账号页用：和 [restoreIfNeeded] 同一套逻辑。 */
    suspend fun ensureRestored() = restoreIfNeeded()

    suspend fun login(email: String, password: String) {
        state = state.copy(checking = true, error = null)
        try {
            session.login(email, password)
            resetSource()
            syncState()
        } catch (e: Throwable) {
            state = state.copy(checking = false, error = picacgErrorText(e))
        }
    }

    suspend fun logout() {
        session.logout()
        resetSource()
        syncState()
    }

    fun syncState() {
        state = PicacgAccountState(
            signedIn = signedIn(),
            email = accountEmail() ?: Settings.picacgEmail.value.takeIf { it.isNotBlank() },
            error = session.lastError?.let { picacgErrorText(IllegalStateException(it)) },
            fake = fakeMode(),
        )
    }
}

/** picacg 的错误文案：网络、401、时间不同步要能分清。 */
fun picacgErrorText(error: Throwable): String = when (error) {
    is SourceException.Network -> "连不上哔咔，检查网络或代理"
    is SourceException.Unauthorized -> error.message ?: "哔咔登录已失效，请重新登录"
    is SourceException.RateLimited -> "请求太频繁，等一会儿再试"
    is SourceException.Parse -> "哔咔数据解析失败，可能改版了"
    is SourceException.Http -> when {
        error.message?.contains("1029") == true -> "设备时间与哔咔服务器差太多，先校准系统时间"
        error.status == 403 -> "被哔咔拒绝了（403），可能需要代理"
        error.status >= 500 -> "哔咔服务器出错了（HTTP ${error.status}）"
        else -> error.message ?: "哔咔请求失败（HTTP ${error.status}）"
    }
    else -> error.message ?: error.javaClass.simpleName
}
