package com.ehviewer.core.source

/**
 * 登录态。hitomi 没有账号，用 [AnonymousSession]；
 * nhentai 是 `Authorization: User <access_token>`；E 站是 Cookie。
 * 具体怎么拼头由各源自己解释，这里只提供取值入口。
 */
interface SourceSession {
    val signedIn: Boolean

    suspend fun authHeaders(): Map<String, String> = emptyMap()

    /** 需要整段 Cookie 头的源（E 站）用这个；返回 null 表示没有。 */
    suspend fun cookieHeader(): String? = null
}

object AnonymousSession : SourceSession {
    override val signedIn: Boolean = false
}
