package com.ehviewer.core.source.picacg

import com.ehviewer.core.source.SourceException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * picacg 的错误码 → [SourceException]。
 *
 * 服务端两套错误通道混用：HTTP 状态码 + body 里的 `error` 业务码。
 * 实测口径（docs/PICACG.md §1.3）：
 *
 * | 情况 | HTTP | error | 含义 |
 * | --- | --- | --- | --- |
 * | 未登录 / token 失效 | 401 | 1005 | 要重新登录 |
 * | 邮箱或密码不对 | 400 | 1004 | 登录失败 |
 * | time 与服务器差太多 | 400 | 1029 | 校准时间 |
 * | 参数缺失 | 400 | 1002 | 请求写错了 |
 * | 签名算错 | **200** | —— | 没有 data，容易被当成空列表 |
 */
internal object PicacgErrors {

    const val CODE_OK = 200
    const val CODE_UNAUTHORIZED = 1005
    const val CODE_BAD_CREDENTIALS = 1004
    const val CODE_TIME_NOT_SYNC = 1029
    const val CODE_VALIDATION = 1002

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** 非 2xx 先过这里；抛 [SourceException]。 */
    fun check(status: Int, body: String, url: String) {
        if (status in 200..299) return
        val error = runCatching {
            json.parseToJsonElement(body).jsonObject
        }.getOrNull()
        val code = error?.get("error")?.jsonPrimitive?.content?.toIntOrNull()
        val message = error?.get("message")?.jsonPrimitive?.content
        if (status == 401 || code == CODE_UNAUTHORIZED) {
            throw SourceException.Unauthorized("picacg 登录已失效，请重新登录")
        }
        if (status == 429) throw SourceException.RateLimited()
        throw envelopeError(code ?: status, message, url)
    }

    /** body 里 `code` / `error` 非 200 的情况（HTTP 200 也会出现）。 */
    fun envelopeError(code: Int, message: String?, url: String): SourceException = when (code) {
        CODE_UNAUTHORIZED -> SourceException.Unauthorized("picacg 登录已失效，请重新登录")
        CODE_BAD_CREDENTIALS -> SourceException.Unauthorized("哔咔账号或密码不正确")
        CODE_TIME_NOT_SYNC -> SourceException.Http(
            status = 400,
            url = url,
            message = "设备时间与哔咔服务器差太多（1029），校准系统时间后重试",
        )
        CODE_VALIDATION -> SourceException.Parse("哔咔拒绝了请求参数（1002）：${message ?: "无说明"}")
        else -> SourceException.Http(status = code, url = url, message = message ?: "哔咔返回错误码 $code")
    }

    /** 200 但没有 data：签名/版本被服务端拒（它不报错，只给一个空 success）。 */
    fun missingData(url: String): SourceException = SourceException.Parse("哔咔返回 200 但没有 data（$url）：签名或 app 版本被拒，检查 api-key/版本号/签名算法")
}
