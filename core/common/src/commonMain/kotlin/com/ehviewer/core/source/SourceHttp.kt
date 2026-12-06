package com.ehviewer.core.source

/**
 * 最小传输层。core 不绑定 Ktor/OkHttp：Android 用 Ktor OkHttp 引擎实现，
 * iOS 用 Darwin 引擎实现，测试用 fake。
 *
 * 实现方负责：超时、UA 兜底、连接复用、代理（如果平台层有）。
 * 这里只做"发一个 GET，拿回原样字节"。
 */
interface SourceHttp {
    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        range: LongRange? = null,
    ): SourceResponse

    /**
     * POST 一个 JSON body（picacg 的搜索、登录都要 POST）。
     *
     * 只有 picacg 这么用，所以给默认实现：还没接 POST 的传输层会在调用处拿到
     * [SourceException.Unsupported]，而不是链接错误。
     */
    suspend fun post(
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray,
    ): SourceResponse = throw SourceException.Unsupported(SourceCapability.SEARCH)
}

/**
 * [headers] 的键必须是小写（实现方统一规范化），读取时用 [header]。
 */
data class SourceResponse(
    val status: Int,
    val body: ByteArray,
    val headers: Map<String, String> = emptyMap(),
) {
    /** 头名大小写不敏感。 */
    fun header(name: String): String? = headers[name.lowercase()]

    // ByteArray.toString(charset) 是 JVM 专用扩展，Kotlin/Native 上编不过；decodeToString 是 common 的
    fun text(): String = body.decodeToString()

    val isSuccess: Boolean get() = status in 200..299
}
