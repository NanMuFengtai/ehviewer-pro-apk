package com.hippo.ehviewer.htmanga

import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * wnacg 的 [SourceHttp] 实现（OkHttp）。
 *
 * 站点是普通 HTML，不需要 Range；图片没有防盗链，所以不带 Referer。
 * 单独一个 client：列表页偶发慢，超时别和索引类请求互相拖。
 */
object HtmangaHttp : SourceHttp {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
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

    /** 图片下载：非 2xx 抛 IOException，让页加载器统一走失败重试。 */
    suspend fun bytes(url: String): ByteArray {
        val response = get(url, headers = emptyMap(), range = null)
        if (!response.isSuccess) throw IOException("HTTP ${response.status}")
        return response.body
    }
}
