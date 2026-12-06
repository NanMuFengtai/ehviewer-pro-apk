package com.ehviewer.core.sync

import kotlinx.coroutines.delay

data class DavCredentials(val username: String, val password: String) {
    /** 绝不进日志：只暴露「有没有」。 */
    val isPresent: Boolean get() = username.isNotEmpty()
}

data class DavRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: ByteArray?,
)

data class DavResponse(
    val status: Int,
    val headers: Map<String, String>,
    val body: ByteArray,
) {
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

/** 真正发请求的那一层。抽出接口是为了让重试/状态码/XML 解析能在纯 JVM 测试里跑。 */
interface DavTransport {
    suspend fun execute(request: DavRequest): DavResponse
}

class DavException(
    val kind: Kind,
    val status: Int? = null,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    enum class Kind {
        /** 401/403：密码错或权限不够，重试只会让服务端封 IP */
        UNAUTHORIZED,

        /** 404：路径不对 */
        NOT_FOUND,

        /** 409/405：父目录不存在之类 */
        CONFLICT,

        /** 429 / 503：限流或过载，按 Retry-After 等 */
        RATE_LIMITED,

        /** 5xx */
        SERVER,

        /** 网络层异常 */
        NETWORK,

        /** 协议层面不对：比如传上去的字节和读回来的不一致 */
        PROTOCOL,
    }

    val retriable: Boolean
        get() = kind == Kind.SERVER || kind == Kind.NETWORK || kind == Kind.RATE_LIMITED
}

/**
 * 最小可用的 WebDAV 客户端：只做同步真正需要的四个动作。
 *
 * 刻意不实现 MOVE：群晖、部分坚果云配置不支持，而我们的所有文件都是整文件重写，
 * 用 PUT 覆盖更稳。写入后可选校验（GET 回来比字节），因为有的网盘会静默截断。
 */
class WebDavClient(
    baseUrl: String,
    private val transport: DavTransport,
    private val credentials: DavCredentials? = null,
    private val maxAttempts: Int = 4,
    private val baseDelayMs: Long = 1_000,
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {
    private val root: String = baseUrl.trim().trimEnd('/')

    init {
        require(root.startsWith("http://") || root.startsWith("https://")) {
            "WebDAV 地址必须以 http:// 或 https:// 开头"
        }
    }

    /** 列目录。depth=0 只看自己，depth=1 列直接子项。 */
    suspend fun list(path: String, depth: Int = 1): List<DavResource> {
        val response = withRetry("PROPFIND") {
            transport.execute(
                DavRequest(
                    method = "PROPFIND",
                    url = urlOf(path),
                    headers = baseHeaders() + mapOf(
                        "Depth" to depth.toString(),
                        "Content-Type" to "application/xml; charset=utf-8",
                    ),
                    body = PROPFIND_BODY.encodeToByteArray(),
                ),
            )
        }
        if (response.status == 404) throw DavException(DavException.Kind.NOT_FOUND, 404, "目录不存在：$path")
        if (response.status != 207) {
            // 少数服务端对 depth=0 回 200，这时候没有 multistatus，当作「资源存在但没细节」
            if (response.status == 200) return emptyList()
            throw statusException(response, "PROPFIND")
        }
        return DavXml.parseMultistatus(response.body.decodeToString())
    }

    /**
     * 远端某个文件在不在、多大；不存在返回 null。
     *
     * 用 `PROPFIND depth=0` 而不是 `HEAD`：同步流程本来就在用 PROPFIND，而 HEAD 在
     * nginx / 部分网盘的实现不一致（有的直接 405）。少数服务端对 depth=0 回 200 而不是 207，
     * 这种情况当作「存在，但不知道大小」。
     */
    suspend fun stat(path: String): DavResource? {
        val response = withRetry("PROPFIND") {
            transport.execute(
                DavRequest(
                    method = "PROPFIND",
                    url = urlOf(path),
                    headers = baseHeaders() + mapOf(
                        "Depth" to "0",
                        "Content-Type" to "application/xml; charset=utf-8",
                    ),
                    body = PROPFIND_BODY.encodeToByteArray(),
                ),
            )
        }
        return when (response.status) {
            404 -> null
            207 -> DavXml.parseMultistatus(response.body.decodeToString())
                .firstOrNull { it.path.trimEnd('/') == "/" + path.trim('/') }
                ?: DavXml.parseMultistatus(response.body.decodeToString()).firstOrNull()
            in 200..299 -> DavResource(
                path = "/" + path.trim('/'),
                isCollection = false,
                contentLength = null,
                lastModified = null,
                etag = null,
            )
            else -> throw statusException(response, "PROPFIND $path")
        }
    }

    /** 逐级 MKCOL；已存在的目录按成功处理（405 是服务端说「已经有了」）。 */
    suspend fun ensureCollection(path: String) {
        val segments = path.trim('/').split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return
        var current = ""
        segments.forEach { segment ->
            current = "$current/$segment"
            val response = withRetry("MKCOL") {
                transport.execute(DavRequest("MKCOL", urlOf(current), baseHeaders(), null))
            }
            when (response.status) {
                201, 200, 204 -> Unit
                405 -> Unit // Method Not Allowed：多数服务端用它表示目录已存在
                409 -> throw DavException(DavException.Kind.CONFLICT, 409, "父目录不存在：$current")
                401, 403 -> throw DavException(DavException.Kind.UNAUTHORIZED, response.status, "没有建目录的权限：$current")
                else -> throw statusException(response, "MKCOL $current")
            }
        }
    }

    /**
     * 上传。`verify=true` 时读回来比字节——部分网盘会静默截断大文件。
     */
    suspend fun put(path: String, bytes: ByteArray, verify: Boolean = false) {
        val response = withRetry("PUT") {
            transport.execute(
                DavRequest(
                    method = "PUT",
                    url = urlOf(path),
                    headers = baseHeaders() + mapOf(
                        "Content-Type" to "application/octet-stream",
                        "Content-Length" to bytes.size.toString(),
                    ),
                    body = bytes,
                ),
            )
        }
        if (response.status !in 200..299) {
            if (response.status == 409) throw DavException(DavException.Kind.CONFLICT, 409, "目录不存在：$path")
            throw statusException(response, "PUT $path")
        }
        if (verify) {
            val readBack = get(path)
            if (!readBack.contentEquals(bytes)) {
                throw DavException(
                    DavException.Kind.PROTOCOL,
                    null,
                    "上传校验失败：写 ${bytes.size}B、读回 ${readBack.size}B（服务端可能截断了）",
                )
            }
        }
    }

    suspend fun get(path: String): ByteArray {
        val response = withRetry("GET") {
            transport.execute(DavRequest("GET", urlOf(path), baseHeaders(), null))
        }
        if (response.status == 404) throw DavException(DavException.Kind.NOT_FOUND, 404, "文件不存在：$path")
        if (response.status !in 200..299) throw statusException(response, "GET $path")
        return response.body
    }

    suspend fun delete(path: String) {
        val response = withRetry("DELETE") {
            transport.execute(DavRequest("DELETE", urlOf(path), baseHeaders(), null))
        }
        // 删不存在的文件当成功：清理流程不该因为「已经没了」失败
        if (response.status !in 200..299 && response.status != 404) {
            throw statusException(response, "DELETE $path")
        }
    }

    fun urlOf(path: String): String {
        val trimmed = path.trim()
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            root + "/" + trimmed.trimStart('/')
        }
    }

    private fun baseHeaders(): Map<String, String> = buildMap {
        put("User-Agent", SYNC_USER_AGENT)
        put("Accept", "application/xml, application/octet-stream, */*")
        // 我们只做整文件读写，不接受压缩：压缩流 + Range 的组合在 NSURLSession 上已经翻过车
        put("Accept-Encoding", "identity")
        credentials?.let { put("Authorization", basicAuth(it)) }
    }

    private suspend fun withRetry(action: String, block: suspend () -> DavResponse): DavResponse {
        val policy = SyncRetry.Policy(maxAttempts = maxAttempts, baseDelayMs = baseDelayMs)
        var attempt = 0
        while (true) {
            try {
                val response = block()
                if (response.status == 429) {
                    val retryAfter = SyncRetry.parseRetryAfterMs(response.header("Retry-After"), policy)
                    val waitMs = SyncRetry.delayFor(attempt, retryAfter, policy)
                        ?: throw statusException(response, action)
                    sleeper(waitMs)
                    attempt++
                    continue
                }
                if (response.status in 500..599) {
                    // 5xx 用完次数后把最后一次响应交给上层，由 statusException 统一成 SERVER
                    val waitMs = SyncRetry.delayFor(attempt, null, policy) ?: return response
                    sleeper(waitMs)
                    attempt++
                    continue
                }
                return response
            } catch (e: DavException) {
                if (!e.retriable) throw e
                val waitMs = SyncRetry.delayFor(attempt, null, policy) ?: throw e
                sleeper(waitMs)
                attempt++
            } catch (e: Throwable) {
                // 传输层任何异常都收敛成 NETWORK，上层不用逐个 catch IOException 的实现差异
                val wrapped = DavException(DavException.Kind.NETWORK, null, "网络请求失败（$action）：${e.message}", e)
                val waitMs = SyncRetry.delayFor(attempt, null, policy) ?: throw wrapped
                sleeper(waitMs)
                attempt++
            }
        }
    }

    private fun statusException(response: DavResponse, action: String): DavException = when (response.status) {
        401, 403 -> DavException(DavException.Kind.UNAUTHORIZED, response.status, "$action 被拒绝（HTTP ${response.status}）：检查用户名密码或目录权限")
        404 -> DavException(DavException.Kind.NOT_FOUND, 404, "$action 找不到目标：检查服务器地址与目录")
        429 -> DavException(DavException.Kind.RATE_LIMITED, 429, "$action 被限流（HTTP 429）")
        in 500..599 -> DavException(DavException.Kind.SERVER, response.status, "$action 服务端错误（HTTP ${response.status}）")
        else -> DavException(DavException.Kind.PROTOCOL, response.status, "$action 返回了意外的状态码 ${response.status}")
    }

    companion object {
        const val SYNC_USER_AGENT = "EhViewerPro/1.0 (WebDAV sync)"

        private val PROPFIND_BODY = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:propfind xmlns:d="DAV:">
              <d:prop>
                <d:resourcetype/>
                <d:getcontentlength/>
                <d:getlastmodified/>
                <d:getetag/>
              </d:prop>
            </d:propfind>
        """.trimIndent()

        fun basicAuth(credentials: DavCredentials): String = "Basic " + base64(("${credentials.username}:${credentials.password}").encodeToByteArray())
    }
}

private const val BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

fun base64(bytes: ByteArray): String {
    val out = StringBuilder((bytes.size + 2) / 3 * 4)
    var i = 0
    while (i + 2 < bytes.size) {
        val n = ((bytes[i].toInt() and 0xFF) shl 16) or
            ((bytes[i + 1].toInt() and 0xFF) shl 8) or
            (bytes[i + 2].toInt() and 0xFF)
        out.append(BASE64_ALPHABET[(n ushr 18) and 0x3F])
        out.append(BASE64_ALPHABET[(n ushr 12) and 0x3F])
        out.append(BASE64_ALPHABET[(n ushr 6) and 0x3F])
        out.append(BASE64_ALPHABET[n and 0x3F])
        i += 3
    }
    when (bytes.size - i) {
        1 -> {
            val n = (bytes[i].toInt() and 0xFF) shl 16
            out.append(BASE64_ALPHABET[(n ushr 18) and 0x3F])
            out.append(BASE64_ALPHABET[(n ushr 12) and 0x3F])
            out.append("==")
        }
        2 -> {
            val n = ((bytes[i].toInt() and 0xFF) shl 16) or ((bytes[i + 1].toInt() and 0xFF) shl 8)
            out.append(BASE64_ALPHABET[(n ushr 18) and 0x3F])
            out.append(BASE64_ALPHABET[(n ushr 12) and 0x3F])
            out.append(BASE64_ALPHABET[(n ushr 6) and 0x3F])
            out.append("=")
        }
    }
    return out.toString()
}
