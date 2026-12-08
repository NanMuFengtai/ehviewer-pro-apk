package com.ehviewer.core.reader

/**
 * 错误文案要能读——把平台原始异常**截成一句人话**。
 *
 * 起因：iOS 的网络错误直接显示出来是一整屏
 * `Exception in http request: Error Domain=NSURLErrorDomain Code=-1003 "未能找到…" UserInfo={…}`
 * 这样的转储，用户看不懂、还把整页占满。这里只留「哪一类 + 一句描述」，长度封顶。
 *
 * 不解析所有格式，只处理最常见的两种：
 * 1. Apple 的 `NSLocalizedDescription=…`（把这一句挑出来）；
 * 2. 其余取第一行 + 长度截断。
 */
object ErrorText {

    /** 界面上最多显示这么多字符（含省略号）。 */
    const val MAX_LENGTH = 80

    private const val NS_DESCRIPTION = "NSLocalizedDescription="

    fun short(raw: String?, fallback: String = "未知错误"): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return fallback

        // Apple NSError：优先拿 NSLocalizedDescription（中文/本地化那句）
        val localized = text.substringAfter(NS_DESCRIPTION, "")
            .takeIf { it.isNotBlank() }
            ?.trimStart()
            ?.substringBefore(", NS")
            ?.substringAfter("=")
            ?.trim()
            ?.trim('"', '\'', ' ')
        if (!localized.isNullOrEmpty() && localized.length <= text.length) return cap(localized)

        // 其它：第一行
        val firstLine = text.lineSequence().firstOrNull()?.trim().orEmpty()
        return cap(firstLine.ifEmpty { fallback })
    }

    private fun cap(text: String): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.length <= MAX_LENGTH) return clean
        return clean.take(MAX_LENGTH - 1).trimEnd() + "…"
    }
}
