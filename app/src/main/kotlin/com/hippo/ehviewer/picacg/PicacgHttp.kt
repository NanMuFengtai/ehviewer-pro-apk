package com.hippo.ehviewer.picacg

import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * picacg 的 [SourceHttp] 实现（OkHttp）。
 *
 * 单独一套 client：api 需要 GET 和 POST，超时按「一次列表 20s、一次登录 15s」给，
 * 别跟 E 站的全局 client 混（那边有 Cookie、重定向、图片隧道）。
 * 不往日志里打 header/body——里面有 authorization 和密码。
 */
object PicacgHttp : SourceHttp {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val jsonMediaType = "application/json; charset=UTF-8".toMediaType()

    override suspend fun get(
        url: String,
        headers: Map<String, String>,
        range: LongRange?,
    ): SourceResponse = execute(
        Request.Builder().url(url).get(),
        headers,
        range,
        body = null,
    )

    override suspend fun post(
        url: String,
        headers: Map<String, String>,
        body: ByteArray,
    ): SourceResponse = execute(
        Request.Builder().url(url).post(body.toRequestBody(jsonMediaType)),
        headers,
        range = null,
        body = body,
    )

    private suspend fun execute(
        builder: Request.Builder,
        headers: Map<String, String>,
        range: LongRange?,
        @Suppress("UNUSED_PARAMETER") body: ByteArray?,
    ): SourceResponse = withContext(Dispatchers.IO) {
        headers.forEach { (key, value) ->
            // Host 交给 OkHttp 按 URL 算，手填容易和实际连接对不上
            if (!key.equals("host", ignoreCase = true)) builder.header(key, value)
        }
        if (range != null) builder.header("Range", "bytes=${range.first}-${range.last}")
        try {
            client.newCall(builder.build()).execute().use { response ->
                val mapped = buildMap {
                    response.headers.names().forEach { name ->
                        put(name.lowercase(), response.header(name).orEmpty())
                    }
                }
                SourceResponse(status = response.code, body = response.body.bytes(), headers = mapped)
            }
        } catch (e: IOException) {
            // 传输层只负责「连不上」；业务错误由 core 按状态码映射
            throw e
        }
    }

    /** 图片字节（正文页/封面用；picacg 的图不需要 Referer/token）。 */
    suspend fun bytes(url: String, headers: Map<String, String> = emptyMap()): ByteArray {
        val response = get(url, headers, null)
        // 401/403 用专门的异常类型抛：直链令牌过期时上层要换 URL 重放一次，
        // 其它 4xx/5xx 重放没意义，两者的区别就在这里
        if (!response.isSuccess) throw PicacgImageHttpException(response.status, url)
        return response.body
    }
}
