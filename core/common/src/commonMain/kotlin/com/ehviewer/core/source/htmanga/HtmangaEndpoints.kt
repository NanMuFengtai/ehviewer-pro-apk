package com.ehviewer.core.source.htmanga

/**
 * wnacg 的 URL 与分类表。
 *
 * 路径规则全部来自 2026-12-06 实抓，注意两处和 PicaComic 代码不一样：
 * 1. 分类是 `cate` 不是 `cid`（`cid` 会被忽略、返回全站最新）；
 * 2. 搜索第 1 页是 `/search/?q=`，第 N 页是 `/search/index.php?...&p=N`。
 */
object HtmangaEndpoints {
    const val DEFAULT_BASE_URL = "https://www.wnacg.com"

    /** 首页导航里的分类（含「同人誌/單行本/雜誌&短篇」下的语言子类）。 */
    data class Category(val id: Int, val title: String)

    val categories: List<Category> = listOf(
        Category(1, "同人誌·漢化"),
        Category(12, "同人誌·日語"),
        Category(16, "同人誌·English"),
        Category(9, "單行本·漢化"),
        Category(13, "單行本·日語"),
        Category(17, "單行本·English"),
        Category(10, "雜誌&短篇·漢化"),
        Category(14, "雜誌&短篇·日語"),
        Category(18, "雜誌&短篇·English"),
        Category(2, "CG畫集"),
        Category(37, "AI圖集"),
        Category(22, "3D漫畫"),
        Category(3, "Cosplay"),
    )

    /** 分类名或 id 字符串 → 分类 id；认不出返回 null，不要把未知词静默当第一页。 */
    fun categoryId(name: String?): Int? {
        val value = name?.trim().orEmpty()
        if (value.isEmpty()) return null
        value.toIntOrNull()?.let { id -> return id.takeIf { c -> categories.any { it.id == c } } }
        return categories.firstOrNull { it.title == value }?.id
    }

    fun latest(baseUrl: String, page: Int): String = "${base(baseUrl)}/albums-index-page-${page.coerceAtLeast(1)}.html"

    fun category(baseUrl: String, categoryId: Int, page: Int): String {
        val p = page.coerceAtLeast(1)
        val root = base(baseUrl)
        return if (p == 1) {
            "$root/albums-index-cate-$categoryId.html"
        } else {
            "$root/albums-index-page-$p-cate-$categoryId.html"
        }
    }

    fun search(baseUrl: String, keyword: String, page: Int): String {
        val p = page.coerceAtLeast(1)
        val root = base(baseUrl)
        val q = encodeQueryComponent(keyword.trim())
        return if (p == 1) {
            "$root/search/?q=$q&f=_all&s=create_time_DESC&syn=yes"
        } else {
            "$root/search/index.php?q=$q&m=&syn=yes&f=_all&s=create_time_DESC&p=$p"
        }
    }

    fun detail(baseUrl: String, id: String, thumbPage: Int = 1): String = "${base(baseUrl)}/photos-index-page-${thumbPage.coerceAtLeast(1)}-aid-$id.html"

    fun gallery(baseUrl: String, id: String): String = "${base(baseUrl)}/photos-gallery-aid-$id.html"

    private fun base(baseUrl: String): String = baseUrl.trim().trimEnd('/').ifBlank { DEFAULT_BASE_URL }

    /** commonMain 没有 java.net.URLEncoder，按 RFC 3986 手写一份（空格用 %20，不写 +）。 */
    internal fun encodeQueryComponent(value: String): String {
        val bytes = value.encodeToByteArray()
        val builder = StringBuilder(bytes.size * 3)
        for (byte in bytes) {
            val code = byte.toInt() and 0xFF
            val char = code.toChar()
            if (char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' ||
                char == '-' || char == '_' || char == '.' || char == '~'
            ) {
                builder.append(char)
            } else {
                builder.append('%')
                builder.append(HEX[code shr 4])
                builder.append(HEX[code and 0x0F])
            }
        }
        return builder.toString()
    }

    private const val HEX = "0123456789ABCDEF"
}
