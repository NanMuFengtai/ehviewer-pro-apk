package com.hippo.ehviewer.ui.main

/**
 * 列表加载失败时给用户看的一句话。
 *
 * 屏幕上原来直接显示 `state.error.displayString()`，断网时是一整段
 * `Exception in CronetUrlRequest: net::ERR_INTERNET_DISCONNECTED, ErrorCode=2, …`——
 * 用户看不懂，也不知道能点一下重试。
 *
 * 纯函数，单测钉住几条常见异常到人话的映射；认不出来的保留原文（截断），
 * 至少不会把整段堆栈贴到界面上。
 */
internal fun friendlyErrorText(raw: String?): String {
    val text = raw.orEmpty().trim()
    if (text.isEmpty()) return "加载失败，请稍后重试"
    val lower = text.lowercase()
    return when {
        "err_internet_disconnected" in lower ||
            "unable to resolve host" in lower ||
            "unknownhost" in lower ||
            "network is unreachable" in lower ||
            "err_name_not_resolved" in lower -> "网络不可用，请检查连接后重试"
        "err_connection_closed" in lower ||
            "err_connection_reset" in lower ||
            "err_connection_refused" in lower ||
            "err_connection_aborted" in lower ||
            "err_empty_response" in lower ||
            "connection reset" in lower -> "连接被中断，换个网络或稍后重试"
        "err_ssl" in lower || "certificate" in lower || "sslhandshake" in lower -> "安全连接失败，可能是代理或网络拦截"
        "timeout" in lower || "timed out" in lower || "err_timed_out" in lower ||
            "err_connection_timed_out" in lower -> "连接超时，请重试"
        "401" in text || "unauthorized" in lower -> "登录已过期，请重新登录"
        "403" in text || "forbidden" in lower -> "没有权限访问这个页面"
        "500" in text || "502" in text || "503" in text || "504" in text -> "服务器暂时不可用，请稍后重试"
        // 认不出来的保留原文，但别把整段异常铺满屏幕
        else -> if (text.length > 80) "加载失败：${text.take(80)}…" else "加载失败：$text"
    }
}
