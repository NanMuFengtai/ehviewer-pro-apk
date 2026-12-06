package com.ehviewer.core.source.hitomi

/**
 * hitomi 的常量、域名发现与 URL 拼装。
 *
 * 静态资源域名会轮换（`hitomi.la` → `gold-usergeneratedcontent.net`），
 * 所以除首页以外一律用运行时发现出来的域名，不写死。
 */
internal object HitomiEndpoints {
    const val HOME = "https://hitomi.la/"

    /** 域名发现失败时的兜底；设置里手填的域名优先级更高。 */
    const val DEFAULT_DOMAIN = "gold-usergeneratedcontent.net"

    /** 裸 curl 会被 403，桌面 Chrome UA 实测正常。 */
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Safari/537.36"

    private val domainRegex = Regex("""//ltn\.([a-z0-9.-]+)/""")
    private val languageRegex = Regex("""^[a-z]{2,12}(?:-[a-z]{2,12})?$""")

    /**
     * hitomi 实际有 index 文件的语言。
     *
     * 只做「拼进 URL 之前」的粗校验（[languageRegex]）会把 `chine` 这种手滑当成语言码，
     * 拼出一个必然 404 的 `index-chine.nozomi`，最后报成「内容不存在」。
     * 这里给一份已知集合，UI 层才好报「不支持的语言代码」。
     */
    val LANGUAGES: Set<String> = setOf(
        "all",
        "chinese",
        "english",
        "japanese",
        "korean",
        "spanish",
        "french",
        "german",
        "russian",
        "italian",
        "portuguese",
        "thai",
        "vietnamese",
        "indonesian",
        "hungarian",
        "dutch",
        "czech",
        "polish",
        "ukrainian",
        "turkish",
        "swedish",
    )

    /** 语言值是否可能是真的语言代码（`all` 也算）。 */
    fun isKnownLanguage(language: String?): Boolean {
        val value = language?.trim()?.lowercase().orEmpty()
        if (value.isEmpty() || !languageRegex.matches(value)) return false
        return value == "all" || value in LANGUAGES
    }

    /** 首页 HTML 里形如 `//ltn.gold-usergeneratedcontent.net/common.js`。 */
    fun discoverDomain(html: String): String? = domainRegex.find(html)?.groupValues?.get(1)?.trimEnd('.')

    /** 语言代码只放行 `all` / `chinese` / `zh-cn` 这类，别把用户输入拼进 URL。 */
    fun normalizeLanguage(language: String?): String {
        val value = language?.trim()?.lowercase().orEmpty()
        if (value.isEmpty()) return "all"
        return if (languageRegex.matches(value)) value else "all"
    }

    fun periodName(period: String): String = when (period.lowercase()) {
        "week" -> "week"
        "month" -> "month"
        "year" -> "year"
        else -> "today"
    }

    fun apiHeaders(): Map<String, String> = mapOf(
        "user-agent" to USER_AGENT,
        "referer" to HOME,
        "accept" to "*/*",
    )

    fun imageHeaders(): Map<String, String> = mapOf(
        "user-agent" to USER_AGENT,
        "referer" to HOME,
    )

    fun indexNozomi(domain: String, language: String): String = "https://ltn.$domain/n/index-${normalizeLanguage(language)}.nozomi"

    fun popularNozomi(domain: String, period: String, language: String): String = "https://ltn.$domain/n/popular/${periodName(period)}-${normalizeLanguage(language)}.nozomi"

    /** `female:xxx` / `male:xxx` 的标签 nozomi；冒号和空格都要转义。 */
    fun tagNozomi(domain: String, tag: String, language: String): String = "https://ltn.$domain/n/tag/${percentEncode(tag)}-${normalizeLanguage(language)}.nozomi"

    /**
     * 其余命名空间的 nozomi：artist / series / character / group。
     * 站点自己的搜索就是拼这个路径（`/n/<area>/<tag>-<language>.nozomi`），
     * 不是每种标签都能在 b-tree 里命中。
     */
    fun areaNozomi(domain: String, area: String, tag: String, language: String): String = "https://ltn.$domain/n/${percentEncode(area)}/${percentEncode(tag)}-${normalizeLanguage(language)}.nozomi"

    fun indexVersion(domain: String): String = "https://ltn.$domain/galleriesindex/version"

    fun indexFile(domain: String, version: String): String = "https://ltn.$domain/galleriesindex/galleries.$version.index"

    fun dataFile(domain: String, version: String): String = "https://ltn.$domain/galleriesindex/galleries.$version.data"

    fun gallery(domain: String, id: Long): String = "https://ltn.$domain/galleries/$id.js"

    fun ggJs(domain: String): String = "https://ltn.$domain/gg.js"

    /** 只转义非保留字符之外的东西；hitomi 的 nozomi 路径里冒号、空格都出现过。 */
    private fun percentEncode(value: String): String = buildString {
        value.trim().forEach { ch ->
            when {
                ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == '.' || ch == '~' -> append(ch)
                else -> {
                    val code = ch.code
                    if (code < 0x80) {
                        append('%')
                        append(HEX[code shr 4])
                        append(HEX[code and 0x0F])
                    } else {
                        // hitomi 的标签是 ASCII；真遇到非 ASCII 就按 UTF-8 逐字节转义
                        ch.toString().encodeToByteArray().forEach { byte ->
                            val b = byte.toInt() and 0xFF
                            append('%')
                            append(HEX[b shr 4])
                            append(HEX[b and 0x0F])
                        }
                    }
                }
            }
        }
    }

    private const val HEX = "0123456789ABCDEF"
}
