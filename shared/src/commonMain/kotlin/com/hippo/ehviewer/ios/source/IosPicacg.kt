package com.hippo.ehviewer.ios.source

import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourcePage
import com.ehviewer.core.source.picacg.PicacgFakeHttp
import com.ehviewer.core.source.picacg.PicacgFakeSession
import com.ehviewer.core.source.picacg.PicacgSession
import com.ehviewer.core.source.picacg.PicacgSource
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * iOS 的 picacg 装配点：传输层 + 会话 + 源。
 *
 * 和 Android 的 `PicacgRepository` 同构：
 * - 登录请求走**裸**传输层（那时还没有 token）；
 * - 业务请求走 [AuthedPicacgHttp]（401 → 重登一次 → 重放）；
 * - 假数据把源换成 [PicacgFakeHttp] + [PicacgFakeSession]，不需要账号。
 *
 * 凭据：邮箱 + 密码存 **Keychain**（[IosPicacgCredentialStore]），token 只在内存。
 * 选「存密码」而不是「只存 token」的原因：picacg 服务端没有 refresh 接口，token 过期后
 * 唯一的恢复方式就是拿邮箱密码重登一次；只存 token 的话，冷启动和 401 都只能让用户重输。
 * 密码进 Keychain（系统加密、受设备锁保护）而不是 NSUserDefaults 明文。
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

    /** 登录/刷新用的会话；`signIn` 走裸源，避免 401 装饰器在自己身上重试。 */
    val session: PicacgSession = PicacgSession(IosPicacgCredentialStore) { email, password ->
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

    /**
     * 现在是「已登录」吗。
     *
     * 假数据模式看 [PicacgFakeSession]（`PicacgFake.signedOut` 一翻就变），
     * 真源看 Keychain 恢复出来的会话。UI 据此决定网络收藏那一条是能点还是置灰。
     */
    fun signedIn(): Boolean = if (fakeMode) PicacgFakeSession.signedIn else session.signedIn

    // ---------- 网络收藏（哔咔没有夹，就是一个开关） ----------

    /** 加入 / 移出网络收藏；未登录抛 `SourceException.Unauthorized`。 */
    suspend fun setFavorite(id: String, favorite: Boolean) = source().setFavorite(id, favorite)

    /** 当前是否已在网络收藏里；未登录抛 Unauthorized。 */
    suspend fun favoriteState(id: String): Boolean = source().favoriteState(id)

    /** 我的网络收藏（分页，0 基页号）；未登录抛 Unauthorized。 */
    suspend fun favorites(page: Int): SourcePage = source().favorites(page)

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * 冷启动：Keychain 里存过账号就自动登一次（和 Android 的 `restore()` 同一个入口）。
     *
     * 失败不抛、也不弹错误——设置页会显示「未登录」，用户点一下就能重登。
     * 假数据模式跳过（假会话本来就是「已登录」）。
     */
    fun warmUp() {
        if (fakeMode || session.signedIn) return
        ioScope.launch { runCatching { session.restore() } }
    }
}
