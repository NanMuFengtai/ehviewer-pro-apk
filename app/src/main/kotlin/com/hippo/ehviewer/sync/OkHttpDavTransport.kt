package com.hippo.ehviewer.sync

import com.ehviewer.core.sync.DavRequest
import com.ehviewer.core.sync.DavResponse
import com.ehviewer.core.sync.DavTransport
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpMethod

/**
 * 真正发 HTTP 的那一层。
 *
 * 只用 OkHttp 引擎、不走共享的 ktorClient：同步请求要自己的超时（大文件 PUT 要 60s）
 * 和 `expectSuccess = false`（4xx/5xx 由 [com.ehviewer.core.sync.WebDavClient] 分类重试），
 * 混在别处会被别处的插件和拦截器影响。
 */
class OkHttpDavTransport(
    private val client: HttpClient = defaultClient(),
) : DavTransport {
    override suspend fun execute(request: DavRequest): DavResponse {
        val response = client.request(request.url) {
            method = HttpMethod.parse(request.method)
            request.headers.forEach { (name, value) -> headers.append(name, value) }
            request.body?.let { setBody(it) }
        }
        return DavResponse(
            status = response.status.value,
            headers = response.headers.entries().associate { it.key to it.value.joinToString(", ") },
            body = response.bodyAsBytes(),
        )
    }

    companion object {
        fun defaultClient() = HttpClient(OkHttp) {
            expectSuccess = false
            engine {
                config {
                    // 自签证书要在这里挂 trustManager；M1 只支持受信任证书（见 docs/DATA-LAYER-PLAN.md §2.6）
                    retryOnConnectionFailure(true)
                }
            }
            install(io.ktor.client.plugins.HttpTimeout) {
                requestTimeoutMillis = 60_000
                connectTimeoutMillis = 10_000
                socketTimeoutMillis = 60_000
            }
        }
    }
}
