package com.hippo.ehviewer.picacg

import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import com.ehviewer.core.source.picacg.PicacgSession

/**
 * 给 picacg 的请求加「401 → 重登一次 → 重放」。
 *
 * 签名只覆盖 path/time/nonce/method/apiKey，**不含 authorization**，所以重放时可以只换
 * 这一个头，不用重新签名、也不用重算 nonce（仍在服务器的时钟窗口内）。
 *
 * 只在「请求本来带 authorization」时才重登：登录请求自己 401 说明密码错，重登没有意义。
 * 1029（时间不同步）不在这里处理，原样交给 core 映射成「校准时间」。
 */
class PicacgAuthedHttp(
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
