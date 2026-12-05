package com.hippo.ehviewer.hitomi

import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * hitomi 的 [SourceHttp] 实现（OkHttp）。
 *
 * 不跟应用全局的 ktor/Cronet 混用：索引要精确的 Range 语义，
 * 图片要带 Referer，OkHttp 的行为最好预期，也不用担心代理下 Content-Length 对不上。
 * 超时按 docs/HITOMI.md：连接 8s、读 15s；索引 Range 单列 10s 由 core 的协程超时兜。
 */
object HitomiHttp : SourceHttp {
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        // 单条命名空间查询已改成按页 Range（一页 100 字节），但多词/排除仍可能拉整份
        // index（chinese 约 800KB），慢链路 + 代理下 30s 会顶到 callTimeout，放到 45s。
        .callTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    override suspend fun get(
        url: String,
        headers: Map<String, String>,
        range: LongRange?,
    ): SourceResponse = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(url)
        headers.forEach { (key, value) -> builder.header(key, value) }
        if (range != null) builder.header("Range", "bytes=${range.first}-${range.last}")
        client.newCall(builder.build()).execute().use { response ->
            val mapped = buildMap {
                response.headers.names().forEach { name ->
                    put(name.lowercase(), response.header(name).orEmpty())
                }
            }
            SourceResponse(status = response.code, body = response.body.bytes(), headers = mapped)
        }
    }

    /** 直接要字节，非 2xx 抛 IOException（图片下载用，让调用方统一走失败重试）。 */
    suspend fun bytes(url: String, headers: Map<String, String>): ByteArray {
        val response = get(url, headers, null)
        if (!response.isSuccess) throw IOException("HTTP ${response.status}")
        return response.body
    }
}
