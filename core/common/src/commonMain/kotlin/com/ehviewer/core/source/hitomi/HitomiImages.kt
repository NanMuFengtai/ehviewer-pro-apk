package com.ehviewer.core.source.hitomi

import com.ehviewer.core.source.SourceException

/**
 * `gg.js` 的解析结果。
 *
 * [numbers] 里的 g 走 `1 - initial` 那一路，其余走 [initial]；
 * [base] 是形如 `1796457601/` 的路径前缀。
 */
internal data class HitomiGg(
    val numbers: Set<Int>,
    val initial: Int,
    val base: String,
)

/**
 * 图片 URL 算法，照 hitomi 自己的 compute.js 移植。
 *
 * hash 末 3 位决定子域和目录：`fa7` → g=0x7fa=2042，目录 `7/fa`。
 * 正文图 `w1/w2`，缩略图 `tn`；**所有图片都必须带 Referer**，否则 404。
 */
internal object HitomiImages {
    private val caseRegex = Regex("""case\s+(\d+)\s*:""")
    private val baseRegex = Regex("""b:\s*['"](\d+)/?['"]""")
    private val initialRegex = Regex("""var\s+o\s*=\s*(\d+)""")
    private val hashRegex = Regex("""^[0-9a-f]{64}$""")

    fun parseGg(text: String): HitomiGg {
        val numbers = caseRegex.findAll(text).mapNotNull { it.groupValues[1].toIntOrNull() }.toSet()
        val base = baseRegex.find(text)?.groupValues?.get(1)
            ?: throw SourceException.Parse("hitomi gg.js: base path missing")
        val initial = initialRegex.find(text)?.groupValues?.get(1)?.toIntOrNull()
            ?: throw SourceException.Parse("hitomi gg.js: initial bit missing")
        return HitomiGg(numbers = numbers, initial = initial, base = base)
    }

    /** 正文页：`https://w{1|2}.{domain}/{b}{g}/{hash}.webp`。 */
    fun pageUrl(domain: String, gg: HitomiGg, hash: String): String {
        val (g, _) = locate(hash)
        val bit = if (g in gg.numbers) 1 - gg.initial else gg.initial
        val subdomain = if (bit == 1) "w2" else "w1"
        return "https://$subdomain.$domain/${gg.base.trimEnd('/')}/$g/$hash.webp"
    }

    /** 封面/缩略图：`https://tn.{domain}/webpbigtn/{dir}/{hash}.webp`。 */
    fun thumbUrl(domain: String, hash: String): String {
        val (_, dir) = locate(hash)
        return "https://tn.$domain/webpbigtn/$dir/$hash.webp"
    }

    /** 返回 (g, 目录)，目录形如 `7/fa`。 */
    private fun locate(hash: String): Pair<Int, String> {
        if (!hashRegex.matches(hash)) {
            throw SourceException.Parse("hitomi image hash invalid: ${hash.take(16)}")
        }
        val last3 = hash.substring(hash.length - 3)
        val g = (last3[2] + last3.substring(0, 2)).toInt(16)
        val dir = "${last3[2]}/${last3.substring(0, 2)}"
        return g to dir
    }
}
