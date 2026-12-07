package com.hippo.ehviewer.ios.source

import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import com.ehviewer.core.source.picacg.PicacgSession

/**
 * 401 → 重登一次 → 重放（和 Android 的 `PicacgAuthedHttp` 同语义，43 行）。
 *
 * 签名只覆盖 path/time/nonce/method/apiKey，**不含 authorization**，所以重放时只换
 * 这一个头，不用重新签名、也不用重算 nonce。
 *
 * 三条边界：
 * - 只在请求本来带 `authorization` 时才重登：登录请求自己 401 说明密码错，重登没意义；
 * - **只重放一次**：重放后仍是 401 就原样返回，不死循环（否则拿错密码会反复撞服务端）；
 * - 1029（时间不同步）不是登录问题，原样交给 core 映射成「校准时间」。
 */
internal class AuthedPicacgHttp(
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
