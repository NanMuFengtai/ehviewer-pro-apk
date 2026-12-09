package com.ehviewer.core.sync

import kotlinx.coroutines.delay

/**
 * 认证信息。
 *
 * 两种模式：有 [token] 就用 `Bearer`，否则用 `Basic`（用户名+密码）。
 * 坚果云这类服务用应用密码走 Basic，Nextcloud 的 OAuth/SSO 设备走 Bearer。
 *
 * **`toString` 必须脱敏**：data class 自动生成的会带出密码/token，任何一次
 * 「把参数打进日志」就泄露了。这里只留「有没有」「哪种模式」。
 */
data class DavCredentials(
    val username: String = "",
    val password: String = "",
    /** 有值就用 Bearer，忽略上面的用户名密码 */
    val token: String? = null,
) {
    /** 绝不进日志：只暴露「有没有」。 */
    val isPresent: Boolean get() = !token.isNullOrEmpty() || username.isNotEmpty()

    val usesBearer: Boolean get() = !token.isNullOrEmpty()

    override fun toString(): String = "DavCredentials(present=$isPresent, mode=${if (usesBearer) "bearer" else "basic"})"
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

        /** 405：这个服务端不支持该方法（多半是地址填成了非 WebDAV 的普通网页） */
        METHOD_NOT_ALLOWED,

        /** 423：文件被别的客户端锁住 */
        LOCKED,

        /** 507：服务端空间不足 */
        INSUFFICIENT_STORAGE,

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
            send(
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
            send(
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

    /**
     * 这个 client 实例里已经确认存在的集合路径。
     *
     * 一次同步会调两次 `ensureCollection`：`$root/devices` 和 `$root/devices/$deviceId`，
     * 前两级完全重复——实测一轮同步里那两个 MKCOL 各发了两遍（第二次 405），白费两个请求。
     *
     * 缓存只活在单个 client 实例内（每次同步 new 一个，见 `SyncClientFactory`），
     * 所以不存在「远端被别的设备删了、本地还以为在」的长期漂移：下一次同步是新的实例。
     */
    private val knownCollections = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** 逐级 MKCOL；已存在的目录按成功处理（405 是服务端说「已经有了」）。 */
    suspend fun ensureCollection(path: String) {
        val segments = path.trim('/').split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return
        var current = ""
        for (segment in segments) {
            current = "$current/$segment"
            if (current in knownCollections) continue
            val response = withRetry("MKCOL") {
                send(DavRequest("MKCOL", urlOf(current), baseHeaders(), null))
            }
            when (response.status) {
                201, 200, 204 -> Unit
                405 -> Unit // Method Not Allowed：多数服务端用它表示目录已存在
                409 -> throw DavException(DavException.Kind.CONFLICT, 409, "父目录不存在：$current")
                401, 403 -> throw DavException(DavException.Kind.UNAUTHORIZED, response.status, "没有建目录的权限：$current")
                else -> throw statusException(response, "MKCOL $current")
            }
            knownCollections.add(current)
        }
    }

    /**
     * 上传。`verify=true` 时读回来比字节——部分网盘会静默截断大文件。
     */
    suspend fun put(path: String, bytes: ByteArray, verify: Boolean = false) {
        val response = withRetry("PUT") {
            send(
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
            // 409 交给 statusException 统一给文案：这里单独写一句会和别处的说法分叉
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
            send(DavRequest("GET", urlOf(path), baseHeaders(), null))
        }
        if (response.status == 404) throw DavException(DavException.Kind.NOT_FOUND, 404, "文件不存在：$path")
        if (response.status !in 200..299) throw statusException(response, "GET $path")
        return response.body
    }

    suspend fun delete(path: String) {
        val response = withRetry("DELETE") {
            send(DavRequest("DELETE", urlOf(path), baseHeaders(), null))
        }
        // 删不存在的文件当成功：清理流程不该因为「已经没了」失败
        if (response.status !in 200..299 && response.status != 404) {
            throw statusException(response, "DELETE $path")
        }
    }

    /**
     * 相对路径 → 完整 URL。
     *
     * 只对我们自己拼上去的路径做百分号编码，`root`（用户填的地址）原样使用：
     * 用户可能填的是已经编码过的地址（`.../my%20dir`），再编一次会变成 `%2520`。
     */
    fun urlOf(path: String): String {
        val trimmed = path.trim()
        return if (DavUrl.isAbsolute(trimmed)) {
            trimmed
        } else {
            root + "/" + DavUrl.encodePath(trimmed).trimStart('/')
        }
    }

    private fun baseHeaders(): Map<String, String> = buildMap {
        put("User-Agent", SYNC_USER_AGENT)
        put("Accept", "application/xml, application/octet-stream, */*")
        // 我们只做整文件读写，不接受压缩：压缩流 + Range 的组合在 NSURLSession 上已经翻过车
        put("Accept-Encoding", "identity")
        credentials?.let { c ->
            // token 优先：有 token 就不再带用户名密码，避免两种头同时出现被服务端判成冲突
            put(
                "Authorization",
                if (c.usesBearer) "Bearer ${c.token}" else basicAuth(c),
            )
        }
    }

    /**
     * 发请求并跟随重定向。
     *
     * 为什么单开一层：Nextcloud 对「目录缺尾斜杠」、坚果云对 http→https 都会回 301/302。
     * 不跟的话，302 会一路传到 statusException 变成「意外的状态码」，用户看到的是「同步失败」，
     * 而真实原因只是服务端让他换个地址再来一次。
     *
     * **方法和 body 原样保持**：PUT 绝不能降成 GET。浏览器对 301/302 会这么干（历史原因），
     * 我们自己在传输层控制，就按 RFC 7231 保持原方法。303 理论上该改 GET，但同步链路里
     * 303 只出现在登录跳转，保持方法至少不会静默丢数据。
     */
    private suspend fun send(request: DavRequest): DavResponse {
        var current = request
        var hops = 0
        while (true) {
            val response = transport.execute(current)
            if (response.status !in REDIRECT_STATUSES) return response
            val location = response.header("Location")?.trim().orEmpty()
            if (location.isEmpty()) return response
            if (hops++ >= DavUrl.MAX_REDIRECTS) {
                throw DavException(
                    DavException.Kind.PROTOCOL,
                    response.status,
                    "${request.method} 连续重定向超过 ${DavUrl.MAX_REDIRECTS} 次：" +
                        "服务器可能把请求导到了登录页，检查地址与权限",
                )
            }
            current = current.copy(url = DavUrl.resolve(current.url, location))
        }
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

    /**
     * 状态码 → 用户能看懂的原因。
     *
     * 每条都要能指向「下一步做什么」：只说「同步失败」等于没说——用户会去改密码、改地址、
     * 重装 App，而真正的原因可能是服务端空间满了或者别的客户端锁着文件。
     */
    private fun statusException(response: DavResponse, action: String): DavException = when (response.status) {
        401, 403 -> DavException(
            DavException.Kind.UNAUTHORIZED,
            response.status,
            "$action 被拒绝（HTTP ${response.status}）：检查用户名密码或目录权限",
        )
        404 -> DavException(DavException.Kind.NOT_FOUND, 404, "$action 找不到目标：检查服务器地址与目录")
        405 -> DavException(
            DavException.Kind.METHOD_NOT_ALLOWED,
            405,
            "$action 不被支持（HTTP 405）：这个地址可能不是 WebDAV 目录（比如是普通网页或网盘首页）",
        )
        409 -> DavException(
            DavException.Kind.CONFLICT,
            409,
            "$action 的父目录不存在（HTTP 409）：先在服务器上建好目录，或者检查地址多了一层/少了一层",
        )
        423 -> DavException(
            DavException.Kind.LOCKED,
            423,
            "$action 被其他客户端锁定（HTTP 423）：等那边的写入结束后重试",
        )
        429 -> DavException(DavException.Kind.RATE_LIMITED, 429, "$action 被限流（HTTP 429）")
        507 -> DavException(
            DavException.Kind.INSUFFICIENT_STORAGE,
            507,
            "$action 失败：服务器空间不足（HTTP 507），清理远端或换一个目录",
        )
        in 500..599 -> DavException(DavException.Kind.SERVER, response.status, "$action 服务端错误（HTTP ${response.status}）")
        else -> DavException(DavException.Kind.PROTOCOL, response.status, "$action 返回了意外的状态码 ${response.status}")
    }

    companion object {
        const val SYNC_USER_AGENT = "EhViewerPro/1.0 (WebDAV sync)"

        /** 跟随的重定向状态码。308/307 本来就「保持方法」，301/302/303 我们也不改。 */
        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)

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
