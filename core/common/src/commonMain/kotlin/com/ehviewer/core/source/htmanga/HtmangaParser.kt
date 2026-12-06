package com.ehviewer.core.source.htmanga

/**
 * wnacg（绅士漫画）页面解析。
 *
 * 全部是纯函数：输入 HTML 字符串，输出模型，不碰网络，方便夹具单测。
 * 选择器全部来自 2026-12-06 实抓页面，见 docs/HTMANGA-PARSER.md。
 */
object HtmangaParser {
    const val DEFAULT_BASE_URL = "https://www.wnacg.com"

    private val aidRegex = Regex("""-aid-(\d+)""")
    private val pagesRegex = Regex("""(\d+)\s*(?:張|张|頁|页|P)""")
    private val postedRegex = Regex(
        """(?:創建於|创建于|上傳於|上传于|更新於|更新于)\s*(\d{4}-\d{2}-\d{2}(?:\s+\d{2}:\d{2}(?::\d{2})?)?)""",
    )
    private val emTagRegex = Regex("""</?em\s*>""", RegexOption.IGNORE_CASE)
    private val whitespaceRegex = Regex("""[\s\u00A0]+""")
    private val digitRegex = Regex("""(\d+)""")

    /** 阅读页图片：`//img5.qy0.ru/data/4100/84/001.webp?verify=...`（可能被转义成 `\"`）。 */
    private val galleryImageRegex = Regex(
        """//[A-Za-z0-9.\-]+/data/\d+/\d+/\d+\.(?:webp|jpg|jpeg|png|gif)(?:\?verify=[^"'\\\s]*)?""",
    )

    fun parseList(html: String, baseUrl: String = DEFAULT_BASE_URL): HtmangaListPage {
        val doc = HtmlNode.parse(html)
        val comics = doc.descendants()
            .filter { it.tag == "li" && it.hasClass("gallary_item") }
            .mapNotNull { parseComic(it, baseUrl) }
            .toList()
        val currentPage = doc.descendantsByClass("thispage")
            .firstOrNull()?.text()?.trim()?.toIntOrNull() ?: 1
        return HtmangaListPage(
            comics = comics,
            currentPage = currentPage,
            lastPage = lastPageOf(doc),
        )
    }

    fun parseDetail(html: String, baseUrl: String = DEFAULT_BASE_URL): HtmangaDetail {
        val doc = HtmlNode.parse(html)
        val wrap = doc.descendantsByClass("userwrap").firstOrNull()
        val title = cleanTitle(
            wrap?.descendants("h2")?.firstOrNull()?.text()
                ?: doc.descendants("title").firstOrNull()?.text(),
        )
        val id = doc.descendantsByClass("uwconn").firstOrNull()
            ?.let { digitRegex.find(it.text().substringAfter("編號", "").substringAfter("编号", ""))?.value }
            ?.takeIf { it.isNotEmpty() }
            ?: aidFromPage(html)
        val cover = resolveUrl(
            doc.descendantsByClass("uwthumb").firstOrNull()?.descendants("img")?.firstOrNull()?.attr("src"),
            baseUrl,
        )
        val labels = doc.descendants("label").map { it.text().trim() }.toList()
        val category = labels.firstOrNull { it.startsWith("分類") || it.startsWith("分类") }
            ?.let { splitLabel(it) }
        val pageCount = labels.firstOrNull { it.startsWith("頁數") || it.startsWith("页数") }
            ?.let { digitRegex.find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: 0
        val tags = doc.descendants()
            .filter { it.tag == "a" && it.hasClass("tagshow") }
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
            .toList()
        val uploader = doc.descendantsByClass("uwuinfo").firstOrNull()
            ?.descendants("p")?.firstOrNull()?.text()?.trim()?.takeIf { it.isNotEmpty() }
        val description = doc.descendantsByClass("uwconn").firstOrNull()
            ?.children?.firstOrNull { it.tag == "p" }?.text()?.let { collapse(it) }?.takeIf { it.isNotEmpty() }
        val thumbnails = doc.descendants()
            .filter { it.tag == "div" && it.hasClass("pic_box") && it.hasClass("tb") }
            .mapNotNull { box -> box.descendants("img").firstOrNull()?.attr("src")?.let { resolveUrl(it, baseUrl) } }
            .toList()
        val thumbPage = doc.descendantsByClass("thispage").firstOrNull()?.text()?.trim()?.toIntOrNull() ?: 1
        return HtmangaDetail(
            id = id.orEmpty(),
            title = title,
            coverUrl = cover,
            category = category,
            pageCount = pageCount,
            tags = tags,
            uploader = uploader,
            description = description,
            thumbnails = thumbnails,
            thumbPage = thumbPage,
            thumbLastPage = lastPageOf(doc),
        )
    }

    /**
     * 阅读页（photos-gallery-aid-*.html）里的图片表。
     *
     * 页面把图片写进 JS 数组 `var imglist = [{ url: fast_img_host+"//..." }]`，带 verify 签名；
     * 按出现顺序去重，返回绝对地址。
     */
    fun parseGalleryImages(html: String): List<String> {
        val seen = LinkedHashSet<String>()
        for (match in galleryImageRegex.findAll(html)) {
            seen.add("https:" + match.value)
        }
        return seen.toList()
    }

    /**
     * 详情页底部的「看過這本的人也看了」模块（`a.ar_item`），只要 id；
     * 这个块是站点 2026-10 加的，没有时返回空列表，不报错。
     */
    fun parseRelatedIds(html: String): List<String> {
        val doc = HtmlNode.parse(html)
        return doc.descendants()
            .filter { it.tag == "a" && it.hasClass("ar_item") }
            .mapNotNull { node ->
                node.attr("href")?.let { href -> aidRegex.find(href)?.groupValues?.get(1) }
            }
            .distinct()
            .toList()
    }

    /** `//host/x`、`////host/x`、`/path` 统一成绝对地址。 */
    fun resolveUrl(raw: String?, baseUrl: String = DEFAULT_BASE_URL): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            value.startsWith("https://") || value.startsWith("http://") -> value
            value.startsWith("//") -> "https:" + value.replace(Regex("^/+"), "//")
            value.startsWith("/") -> baseUrl.trimEnd('/') + value
            else -> value
        }
    }

    private fun parseComic(li: HtmlNode, baseUrl: String): HtmangaComic? {
        val link = li.descendants("a").firstOrNull { it.attr("href")?.contains("-aid-") == true } ?: return null
        val href = link.attr("href") ?: return null
        val id = aidRegex.find(href)?.groupValues?.get(1) ?: return null
        val picBox = li.descendantsByClass("pic_box").firstOrNull()
        val image = picBox?.descendants("img")?.firstOrNull() ?: li.descendants("img").firstOrNull()
        val titleAnchor = li.descendantsByClass("title").firstOrNull()?.descendants("a")?.firstOrNull()
        val rawTitle = titleAnchor?.attr("title")
            ?: titleAnchor?.text()
            ?: link.attr("title")
            ?: link.text()
        val infoText = li.descendantsByClass("info_col").firstOrNull()?.text().orEmpty()
        return HtmangaComic(
            id = id,
            title = cleanTitle(rawTitle),
            coverUrl = resolveUrl(image?.attr("src") ?: image?.attr("data-src"), baseUrl),
            pages = pagesRegex.find(infoText)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
            postedAt = postedRegex.find(infoText)?.groupValues?.get(1)?.trim(),
            path = href,
        )
    }

    /** 分页器上最大的页码；只有一页（没有数字链接）时返回 null。 */
    private fun lastPageOf(doc: HtmlNode): Int? = doc.descendantsByClass("paginator")
        .asSequence()
        .flatMap { it.descendants("a") }
        .mapNotNull { it.text().trim().toIntOrNull() }
        .maxOrNull()

    /** 「分類：同人誌／漢化」→「同人誌／漢化」。 */
    private fun splitLabel(text: String): String? = text.substringAfter('：', "").ifEmpty { text.substringAfter(':', "") }
        .trim().takeIf { it.isNotEmpty() }

    private fun aidFromPage(html: String): String? = Regex("""-aid-(\d+)\.html""").find(html)?.groupValues?.get(1)

    private fun cleanTitle(raw: String?): String = raw?.replace(emTagRegex, "")?.let(::collapse)?.trim().orEmpty()

    private fun collapse(text: String): String = text.replace(whitespaceRegex, " ")
}
