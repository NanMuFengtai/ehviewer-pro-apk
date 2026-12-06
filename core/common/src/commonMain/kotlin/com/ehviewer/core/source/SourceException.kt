package com.ehviewer.core.source

/**
 * 源层统一异常。UI 只认这个，按类型给文案和重试按钮。
 */
sealed class SourceException(message: String, cause: Throwable? = null) : Exception(message, cause) {

    /** 连不上、超时、TLS/代理失败。可以重试。 */
    class Network(message: String, cause: Throwable? = null) : SourceException(message, cause)

    /** 服务端回了非 2xx。带状态码，方便区分 403（Cloudflare/防盗链）和 404。 */
    class Http(
        val status: Int,
        val url: String,
        message: String = "HTTP $status",
    ) : SourceException(message)

    /** 页面/JSON/索引格式变了或坏了。 */
    class Parse(message: String, cause: Throwable? = null) : SourceException(message, cause)

    /** 资源确实不存在（画廊被删、索引文件没有）。不要重试。 */
    class NotFound(val what: String) : SourceException("Not found: $what")

    /** 被限流，[retryAfterSeconds] 可能为空。 */
    class RateLimited(val retryAfterSeconds: Long? = null) : SourceException("Rate limited")

    /** 需要登录或登录态失效。 */
    class Unauthorized(message: String = "Unauthorized") : SourceException(message)

    /**
     * 源不支持这个能力/组合。
     *
     * [message] 给能说清楚原因的场景（例如「不支持的语言代码 chine」），
     * 留空时沿用 `Unsupported: <capability>`。
     */
    class Unsupported(
        val capability: SourceCapability,
        message: String? = null,
    ) : SourceException(message ?: "Unsupported: $capability")
}
