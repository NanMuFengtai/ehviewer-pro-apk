package com.hippo.ehviewer.picacg

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.picacg.PicacgSource
import com.hippo.ehviewer.Settings

/** 账号页要显示的状态。 */
data class PicacgAccountState(
    val signedIn: Boolean = false,
    val email: String? = null,
    val error: String? = null,
    val checking: Boolean = false,
)

/**
 * picacg 的装配点：传输层 + 会话 + 源。
 *
 * 为什么有两个源实例：登录本身没有 token，走不带 401 重试的裸传输层；
 * 业务请求走 [PicacgAuthedHttp]（401 会重登一次）。两者的签名、错误映射是同一套。
 */
object PicacgRepository {

    private val rawHttp: SourceHttp = PicacgHttp

    val session: PicacgSession = PicacgSession(AndroidPicacgCredentialStore) { email, password ->
        // 登录请求 sendAuth=false，走裸传输层就够
        rawSource.signIn(email, password)
    }

    private val rawSource by lazy { PicacgSource(http = rawHttp, session = session) }

    private val authedHttp by lazy { PicacgAuthedHttp(rawHttp, session) }

    /** 浏览用的源：401 会自动重登一次。 */
    val source: PicacgSource by lazy {
        PicacgSource(
            http = authedHttp,
            session = session,
            // 排序/分流/画质先用默认值；等契约加 sort 字段再让 UI 改
            sort = Settings.picacgSort.value,
            channel = Settings.picacgChannel.value,
            imageQuality = Settings.picacgImageQuality.value,
        )
    }

    var state by mutableStateOf(PicacgAccountState())
        private set

    private var restored = false

    /** 冷启动自动登一次；失败不打断界面，只把状态标成未登录。 */
    suspend fun ensureRestored() {
        if (restored) return
        restored = true
        state = state.copy(checking = true)
        session.restore()
        syncState()
    }

    suspend fun login(email: String, password: String) {
        state = state.copy(checking = true, error = null)
        try {
            session.login(email, password)
            syncState()
        } catch (e: Throwable) {
            state = state.copy(checking = false, error = picacgErrorText(e))
        }
    }

    suspend fun logout() {
        session.logout()
        syncState()
    }

    fun syncState() {
        state = PicacgAccountState(
            signedIn = session.signedIn,
            email = session.email ?: Settings.picacgEmail.value.takeIf { it.isNotBlank() },
            error = session.lastError?.let { picacgErrorText(IllegalStateException(it)) },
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
