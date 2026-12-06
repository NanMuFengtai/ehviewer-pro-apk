package com.hippo.ehviewer.ios.net

import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpMethod
import kotlinx.coroutines.CancellationException

/**
 * iOS 的 [SourceHttp]（core 契约）。
 *
 * core 的 hitomi/绅士漫画/picacg 实现只认这个接口，两端各用各的引擎：
 * Android 是 Ktor OkHttp，这里是 Ktor Darwin（NSURLSession），网络栈和系统一致，
 * 走系统 VPN/分流时行为和 Safari 相同，不需要 App 内自己做代理。
 *
 * 约定（和 core 契约一致）：
 * - 返回的头名统一小写，读取用 [SourceResponse.header]；
 * - 非 2xx 不抛异常，原样把状态码交给 core 去映射（404→NotFound、403→Http）；
 * - 只有连不上/超时/TLS 失败才抛 [SourceException.Network]；
 * - [SourceException] 会带上底层信息，便于在日志里看出来是 DNS 还是 TLS。
 *
 * POST：只有 picacg 的登录/搜索用得到（`SourceHttp.post` 的默认实现是 Unsupported）。
 * body 原样发字节，由 core 负责 JSON。
 */
class DarwinSourceHttp(
    /** 所有请求都会带的头：UA 和 Referer 缺一个就可能 403/404。 */
    private val defaultHeaders: Map<String, String> = DEFAULT_HEADERS,
    private val client: HttpClient = defaultClient(),
) : SourceHttp {

    override suspend fun get(
        url: String,
        headers: Map<String, String>,
        range: LongRange?,
    ): SourceResponse = execute(url, headers, range) {
        method = HttpMethod.Get
    }

    override suspend fun post(
        url: String,
        headers: Map<String, String>,
        body: ByteArray,
    ): SourceResponse = execute(url, headers, range = null) {
        method = HttpMethod.Post
        setBody(body)
    }

    private suspend fun execute(
        url: String,
        headers: Map<String, String>,
        range: LongRange?,
        configure: HttpRequestBuilder.() -> Unit,
    ): SourceResponse {
        val response = try {
            client.request(url) {
                // 默认头只在调用方没给同名头时补。
                // picacg 自己带 `user-agent: okhttp/3.8.1`，追加成两个 UA 会被服务端拒；
                // hitomi 的请求头里没有 UA，这里照旧补 Chrome UA。
                defaultHeaders.forEach { (name, value) ->
                    if (headers.keys.none { it.equals(name, ignoreCase = true) }) header(name, value)
                }
                headers.forEach { (name, value) ->
                    // Host 交给 NSURLSession 按 URL 算，手填容易和实际连接对不上
                    // （Android 的 PicacgHttp 也跳过 host）
                    if (!name.equals("host", ignoreCase = true)) header(name, value)
                }
                if (range != null) {
                    // 契约要求头名小写；这里只在发送时统一，取值仍由 core 用 header() 读
                    header("Range", "bytes=${range.first}-${range.last}")
                    // 关键：带 Range 时必须显式关掉压缩。
                    // NSURLSession 默认会协商 gzip，而服务端对压缩后的字节做区间切片，
                    // 拿回来的是半截 gzip 流 —— 轻则只解出几字节（nozomi 返回 206/5B），
                    // 重则直接 NSURLError -1015「无法解码原始数据」。
                    // OkHttp 是自动在 Range 请求上去掉 Accept-Encoding 的，所以 Android 侧没这个问题。
                    header("Accept-Encoding", "identity")
                }
                configure()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            // Ktor 在 Darwin 上把 NSURLError 包成 Throwable，这里必须全部收掉，
            // 不能让 IOException 一类的东西漏到 core 之外。
            throw SourceException.Network(
                "${if (range != null) "GET" else "请求"} $url 失败：${t.message ?: t::class.simpleName}",
                t,
            )
        }

        val bytes = try {
            response.readRawBytes()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            throw SourceException.Network("读取 $url 响应失败：${t.message ?: t::class.simpleName}", t)
        }

        return SourceResponse(
            status = response.status.value,
            body = bytes,
            headers = buildMap {
                response.headers.entries().forEach { entry ->
                    // 同名头可能有多个值（比如 set-cookie），合并成逗号串，够用了
                    put(entry.key.lowercase(), entry.value.joinToString(", "))
                }
            },
        )
    }

    companion object {
        /**
         * hitomi 对裸 curl/非浏览器 UA 直接 403；图片不带 Referer 一律 404。
         * UA 用桌面 Chrome，和 Android 侧保持一致，免得两边表现不一样。
         */
        const val CHROME_UA: String =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        val DEFAULT_HEADERS: Map<String, String> = mapOf(
            "User-Agent" to CHROME_UA,
            "Referer" to "https://hitomi.la/",
            "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
        )

        /**
         * 超时按 docs/HITOMI.md §4：连接 8s、读 15s。索引 Range 读也吃这一套，
         * Ktor 的 socket 超时是从建立连接到收完包的总时长，够用。
         */
        fun defaultClient(): HttpClient = HttpClient(Darwin) {
            install(HttpTimeout) {
                connectTimeoutMillis = 8_000
                socketTimeoutMillis = 15_000
                requestTimeoutMillis = 20_000
            }
            followRedirects = true
            expectSuccess = false
        }
    }
}
