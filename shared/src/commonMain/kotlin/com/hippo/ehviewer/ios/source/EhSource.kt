package com.hippo.ehviewer.ios.source

import com.hippo.ehviewer.ios.net.IOS_USER_AGENT
import com.hippo.ehviewer.ios.net.NetException
import com.hippo.ehviewer.ios.net.httpClient
import com.hippo.ehviewer.ios.util.Html
import com.hippo.ehviewer.ios.util.HtmlTag
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import com.ehviewer.core.source.eh.EhFavoritesApi
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpMethod

/** 列表页的一个条目。字段和原版 BaseGalleryInfo 对齐，但只保留 iOS 会用到的。 */
data class EhGalleryItem(
    val gid: Long,
    val token: String,
    val title: String,
    val titleJpn: String?,
    val thumbUrl: String,
    val category: Int,
    val posted: String?,
    val uploader: String?,
    val pages: Int,
    val rating: Float,
    val rated: Boolean,
    val tags: List<String>,
    val thumbWidth: Int,
    val thumbHeight: Int,
)

data class EhListResult(
    val items: List<EhGalleryItem>,
    val prev: String?,
    val next: String?,
)

/** 详情页的一页预览。 */
data class EhPreview(val pageUrl: String, val thumbUrl: String)

data class EhTag(val namespace: String, val name: String)

data class EhComment(
    val id: Long,
    val user: String,
    val time: String,
    val content: String,
    val score: Int,
)

data class EhDetail(
    val item: EhGalleryItem,
    val size: String?,
    val language: String?,
    val favoriteCount: Int,
    val tagGroups: List<Pair<String, List<EhTag>>>,
    val previews: List<EhPreview>,
    val comments: List<EhComment>,
)

/**
 * E-Hentai 数据源。
 *
 * 原版这部分是 Rust + JNI（native/rust/core/src/parser），iOS 上没法用，
 * 这里按同一套规则用 Kotlin 重写：列表照 list.rs，详情照 detail.rs 的主要字段。
 * 默认走表站 e-hentai.org，不需要登录；exhentai 需要 igneous cookie，后续再接。
 */
object EhSource {
    const val EH_BASE = "https://e-hentai.org"
    const val EX_BASE = "https://exhentai.org"
    const val THUMB_BASE = "https://ehgt.org/"
    private const val THUMB_V1 = "https://ehgt.org/t/"

    /** 登录 exhentai 后置 true。 */
    var useExHentai: Boolean = false

    /** 登录后的 cookie，表站和里站都用它。 */
    var cookie: String = ""

    val host: String get() = if (useExHentai) EX_BASE else EH_BASE

    private val tokenAndGid = Regex("""/(?:g|mpv)/(\d+)/([0-9a-f]{10})""")
    private val pxRegex = Regex("""(\d+)px""")

    // ---------- 网络 ----------

    private suspend fun fetchHtml(url: String): String {
        val response = httpClient.get(url) {
            header("User-Agent", IOS_USER_AGENT)
            header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            if (cookie.isNotBlank()) header("Cookie", cookie)
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            throw NetException("HTTP ${response.status.value}: ${text.take(200)}")
        }
        return text
    }

    // ---------- 列表 ----------

    suspend fun list(page: Int, query: String? = null): EhListResult {
        val url = buildString {
            append(host).append('/')
            val params = mutableListOf<String>()
            if (!query.isNullOrBlank()) params.add("f_search=" + encode(query))
            if (page > 0) params.add("page=$page")
            if (params.isNotEmpty()) append('?').append(params.joinToString("&"))
        }
        val html = fetchHtml(url)
        return parseList(html)
    }

    /** 收藏夹。结构和普通列表页一样，直接复用解析。 */
    suspend fun favorites(page: Int): EhListResult {
        val html = fetchHtml("$host/favorites.php?page=$page")
        return parseList(html)
    }

    private fun parseList(html: String): EhListResult {
        // 搜索无结果时会出现 searchwarn
        Html.firstByClass(html, "searchwarn")?.let { warn ->
            val text = warn.text()
            if (text.isNotBlank()) throw NetException(text)
        }

        val itg = Html.firstTagByClass(html, "table", "itg")
            ?: return EhListResult(emptyList(), null, null)
        val items = Html.findAll(itg.inner, "tr").mapNotNull { parseRow(it) }

        val prev = Html.findById(html, "uprev")?.attr("href")
            ?.let { Regex("""prev=(\d+(-\d+)?)""").find(it)?.groupValues?.get(1) }
        val next = Html.findById(html, "unext")?.attr("href")
            ?.let { Regex("""next=(\d+(-\d+)?)""").find(it)?.groupValues?.get(1) }

        return EhListResult(items, prev, next)
    }

    private fun parseRow(row: HtmlTag): EhGalleryItem? {
        val glink = Html.firstByClass(row.inner, "glink") ?: return null
        val title = glink.text()
        if (title.isBlank()) return null

        val glname = Html.firstByClass(row.inner, "glname")
        val href = glname?.let { Html.firstHref(it.inner) }
            ?: Html.firstHref(row.inner)
            ?: return null
        val m = tokenAndGid.find(href) ?: return null
        val gid = m.groupValues[1].toLongOrNull() ?: return null
        val token = m.groupValues[2]

        // 缩略图：优先 data-src（懒加载），退到 src
        val imgs = Html.findVoid(row.inner, "img")
        val thumbAttrs = imgs.firstOrNull { it.contains("data-src") }
            ?: imgs.firstOrNull { it.contains("src=") }
        val rawThumb = thumbAttrs?.let { attrs ->
            Regex("""data-src\s*=\s*["']([^"']+)["']""").find(attrs)?.groupValues?.get(1)
                ?: Regex("""\bsrc\s*=\s*["']([^"']+)["']""").find(attrs)?.groupValues?.get(1)
        }
        val thumbUrl = rawThumb?.let { normalizeThumb(it) } ?: ""

        val thumbSize: Pair<Int, Int> = thumbAttrs?.let { attrs ->
            Regex("""height:(\d+)px;width:(\d+)px""").find(attrs)?.let { m ->
                val h = m.groupValues[1].toIntOrNull() ?: 0
                val w = m.groupValues[2].toIntOrNull() ?: 0
                h to w
            } ?: (0 to 0)
        } ?: (0 to 0)
        val thumbHeight = thumbSize.first
        val thumbWidth = thumbSize.second

        val categoryText = Html.firstByClass(row.inner, "cn")?.text()
            ?: Html.firstByClass(row.inner, "cs")?.text()
            ?: ""
        val category = toCategory(categoryText.trim().lowercase())

        val posted = Html.findById(row.inner, "posted_$gid")?.text()?.takeIf { it.isNotBlank() }

        // 评分：.ir 的 style 里有两个 NNpx，第一个是背景偏移，第二个 21 表示半星
        val ir = Html.firstByClass(row.inner, "ir")
        val irStyle = ir?.attr("style") ?: ""
        val irClass = ir?.attr("class") ?: ""
        val rating = parseRating(irStyle)
        val rated = irClass.contains("irr") || irClass.contains("irg") || irClass.contains("irb")

        // 上传者与页数在一个隐藏块里
        val infoBlock = Html.firstByClass(row.inner, "glhide")
            ?: Html.firstByClass(row.inner, "gl3e")
            ?: Html.firstByClass(row.inner, "gl5t")
        val infoHtml = infoBlock?.inner ?: ""
        val uploader = Regex(
            """<a href="https://e[x-]hentai\.org/uploader/.*?">(.*?)</a>|(\(Disowned\))""",
        ).find(infoHtml)?.let { mm ->
            Html.unescape(mm.groupValues[1].ifEmpty { mm.groupValues[2] })
                .replace(Regex("<[^>]+>"), "").trim()
        }?.takeIf { it.isNotBlank() }
        val pages = Regex("""<div>(\d+) pages</div>""").find(infoHtml)
            ?.groupValues?.get(1)?.toIntOrNull() ?: 0

        val tags = (Html.findAllByClass(row.inner, "gt") + Html.findAllByClass(row.inner, "gtl"))
            .mapNotNull { it.attr("title") }
            .map { Html.unescape(it) }
            .distinct()

        return EhGalleryItem(
            gid = gid,
            token = token,
            title = Html.unescape(title),
            titleJpn = null,
            thumbUrl = thumbUrl,
            category = category,
            posted = posted,
            uploader = uploader,
            pages = pages,
            rating = rating,
            rated = rated,
            tags = tags,
            thumbWidth = thumbWidth,
            thumbHeight = thumbHeight,
        )
    }

    private fun parseRating(style: String): Float {
        val nums = pxRegex.findAll(style).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
        if (nums.size < 2) return -1f
        val (n1, n2) = nums
        val rate = 5 - n1 / 16
        return if (n2 == 21) (rate - 1) + 0.5f else rate.toFloat()
    }

    private fun normalizeThumb(raw: String): String {
        if (raw.startsWith("http")) return raw
        return if (raw.startsWith("t/")) THUMB_BASE + raw else THUMB_BASE + "t/" + raw
    }

    private fun toCategory(s: String): Int = when (s) {
        "misc" -> 0x1
        "doujinshi" -> 0x2
        "manga" -> 0x4
        "artistcg", "artist cg sets", "artist cg" -> 0x8
        "gamecg", "game cg sets", "game cg" -> 0x10
        "imageset", "image sets", "image set" -> 0x20
        "cosplay" -> 0x40
        "asianporn", "asian porn" -> 0x80
        "non-h" -> 0x100
        "western" -> 0x200
        "private" -> 0x400
        else -> 0x800
    }

    // ---------- 详情 ----------

    suspend fun detail(gid: Long, token: String): EhDetail {
        val html = fetchHtml("$host/g/$gid/$token/")
        return parseDetail(html, gid, token)
    }

    private fun parseDetail(html: String, gid: Long, token: String): EhDetail {
        val title = Html.findById(html, "gn")?.text()?.takeIf { it.isNotBlank() }
            ?: Html.firstByClass(html, "gm")?.attr("alt")
            ?: ""
        val titleJpn = Html.findById(html, "gj")?.text()?.takeIf { it.isNotBlank() }

        val categoryText = Html.findById(html, "gdc")
            ?.let { Html.firstByClass(it.inner, "cs")?.text() ?: it.text() }
            ?: ""

        val uploader = Html.findById(html, "gdn")?.let { d ->
            Html.firstByClass(d.inner, "gn")?.text()?.takeIf { it.isNotBlank() }
                ?: d.text().removePrefix("Uploader:").trim().takeIf { it.isNotBlank() }
        }

        val posted = Html.findById(html, "gdd")?.text()

        val lengthText = Html.findById(html, "gdf")?.text() ?: ""
        val pages = Regex("""(\d+)\s*pages""", RegexOption.IGNORE_CASE)
            .find(lengthText)?.groupValues?.get(1)?.toIntOrNull() ?: 0

        val favoriteCount = Html.findById(html, "favcount")?.text()
            ?.replace(Regex("""[^\d]"""), "")?.toIntOrNull() ?: 0

        val size = Regex("""File Size:\s*([\d.]+\s*[KMGT]i?B)""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)
        val language = Regex("""Language:\s*<[^>]*>\s*([^<]+)""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.trim()

        // 标签：#taglist 里每行一个 namespace
        val tagGroups = mutableListOf<Pair<String, List<EhTag>>>()
        Html.findById(html, "taglist")?.let { list ->
            Html.findAll(list.inner, "tr").forEach { tr ->
                val tds = Html.findAll(tr.inner, "td")
                if (tds.size < 2) return@forEach
                val ns = tds[0].text().removeSuffix(":").trim()
                val tags = (Html.findAll(tds[1].inner, "a")).mapNotNull { a ->
                    val name = a.text().takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    EhTag(ns, Html.unescape(name))
                }
                if (tags.isNotEmpty()) tagGroups.add(ns to tags)
            }
        }

        // 预览页：#gdt 里每个 a 指向 /s/xxx/gid-1
        val previews = mutableListOf<EhPreview>()
        Html.findById(html, "gdt")?.let { gdt ->
            Html.findAll(gdt.inner, "a").forEach { a ->
                val href = a.attr("href") ?: return@forEach
                val img = Html.findVoid(a.inner, "img").firstOrNull() ?: return@forEach
                val src = Regex("""\bsrc\s*=\s*["']([^"']+)["']""")
                    .find(img)?.groupValues?.get(1) ?: return@forEach
                previews.add(EhPreview(href, src))
            }
        }

        val item = EhGalleryItem(
            gid = gid,
            token = token,
            title = Html.unescape(title).ifBlank { "#$gid" },
            titleJpn = titleJpn,
            thumbUrl = previews.firstOrNull()?.thumbUrl ?: "",
            category = toCategory(categoryText.trim().lowercase()),
            posted = posted,
            uploader = uploader,
            pages = pages,
            rating = Regex("""Average:\s*([\d.]+)""").find(html)
                ?.groupValues?.get(1)?.toFloatOrNull() ?: -1f,
            rated = false,
            tags = tagGroups.flatMap { it.second }.map { it.name },
            thumbWidth = 0,
            thumbHeight = 0,
        )

        return EhDetail(
            item = item,
            size = size,
            language = language,
            favoriteCount = favoriteCount,
            tagGroups = tagGroups,
            previews = previews,
            comments = parseComments(html),
        )
    }

    /** 评论区。#cdiv 里每块 .c1 是一条。 */
    private fun parseComments(html: String): List<EhComment> {
        val cdiv = Html.findById(html, "cdiv") ?: return emptyList()
        val result = mutableListOf<EhComment>()
        Html.findAllByClass(cdiv.inner, "c1").forEach { block ->
            val idText = Regex("""comment_?(\d+)""").find(
                Html.firstByClass(block.inner, "c2")?.inner ?: "",
            )?.groupValues?.get(1)
            val timeText = Html.firstByClass(block.inner, "c2")?.text()
                ?.replace(Regex("""\s+"""), " ")?.trim() ?: ""
            val user = Html.firstTagByClass(block.inner, "a", "c4")
                ?.text()
                ?: Regex("""by\s*<a[^>]*>([^<]+)</a>""").find(block.inner)
                    ?.groupValues?.get(1) ?: ""
            val content = Html.firstByClass(block.inner, "c6")?.text() ?: ""
            val score = Regex("""score:\s*(-?\d+)""").find(block.inner)
                ?.groupValues?.get(1)?.toIntOrNull() ?: 0
            if (content.isNotBlank() || user.isNotBlank()) {
                result.add(
                    EhComment(
                        id = idText?.toLongOrNull() ?: 0,
                        user = Html.unescape(user).trim(),
                        time = timeText,
                        content = content,
                        score = score,
                    ),
                )
            }
        }
        return result.take(30)
    }

    // ---------- 网络收藏夹 ----------

    /**
     * 网络收藏夹的传输入口。
     *
     * 线上格式（`favcat` / `act=deletefav` / `ddact` / `modifygids[]`）在 core 的
     * [com.ehviewer.core.source.eh.EhFavWire] 里，单测直接对着字符串断言——主题是
     * 「字段写错不报错、服务端只回一页成功页」，所以那部分不能只靠真机试。
     * 这里只负责把 ktor 客户端包成 core 要的 [SourceHttp]：复用同一个客户端
     * （连接池/超时都一样），cookie 由 [EhSource] 自己带。
     */
    private val favorites by lazy {
        EhFavoritesApi(
            http = object : SourceHttp {
                override suspend fun get(url: String, headers: Map<String, String>, range: LongRange?): SourceResponse =
                    read(
                        httpClient.request(url) {
                            method = HttpMethod.Get
                            ehFavHeaders(headers)
                        },
                    )

                override suspend fun post(url: String, headers: Map<String, String>, body: ByteArray): SourceResponse =
                    read(
                        httpClient.request(url) {
                            method = HttpMethod.Post
                            ehFavHeaders(headers)
                            setBody(body)
                        },
                    )
            },
            // 表站/里站的域名跟着当前设置走；里站没 cookie 时会回 403，由 core 映射成 Http
            origin = host,
        )
    }

    private fun io.ktor.client.request.HttpRequestBuilder.ehFavHeaders(extra: Map<String, String>) {
        header("User-Agent", IOS_USER_AGENT)
        if (cookie.isNotBlank()) header("Cookie", cookie)
        extra.forEach { (name, value) -> header(name, value) }
    }

    private suspend fun read(response: io.ktor.client.statement.HttpResponse): SourceResponse =
        SourceResponse(
            status = response.status.value,
            body = response.readRawBytes(),
        )

    /**
     * 10 个网络夹的显示名。
     *
     * E 站默认就叫 Favorites 0..9；用户自己改过的名字在收藏夹页面上，要解析一页 HTML 才有，
     * 这一版先不拉（菜单里能选对夹、能移出就够了）。写进文档的已知限制。
     */
    val favCategoryNames: List<String> get() = (0..9).map { "Favorites $it" }

    /** 现在在哪个网络夹（0..9）；没收藏或没登录返回 null。 */
    suspend fun favoriteSlot(gid: Long, token: String): Int? {
        if (cookie.isBlank()) return null
        return favorites.favoriteSlot(gid, token)
    }

    /**
     * 加入 / 换夹 / 移出。
     *
     * [dstCat] 0..9 是目标夹，`-1` 是移出。E 站「换夹」就是再 addfav 一次到新夹，
     * 不需要先移出。没登录直接返回 false（不冒充成功）。
     */
    suspend fun modifyFavorite(gid: Long, token: String, dstCat: Int, note: String = ""): Boolean {
        if (cookie.isBlank()) return false
        return favorites.modifyFavorites(gid, token, dstCat, note).success
    }

    suspend fun removeFavorite(gid: Long, token: String): Boolean = modifyFavorite(gid, token, -1)

    /**
     * 批量加入同一个夹。逐本、间隔 1 秒（core 里做），中途失败抛异常、已加的几本不回滚。
     */
    suspend fun addFavorites(items: List<Pair<Long, String>>, dstCat: Int): Int {
        if (cookie.isBlank()) return 0
        return favorites.addFavorites(items, dstCat).movedCount
    }

    /** 旧入口：加入默认夹。菜单现在是 10 个夹，这个只留给老调用点。 */
    suspend fun addFavorite(gid: Long, token: String): Boolean = modifyFavorite(gid, token, 0)

    // ---------- 阅读器 ----------

    /**
     * 取一页的原图地址和下一页地址。
     * E 站的阅读页有两种形态：直接带 `<img id="img">`，或者先给一个「继续」链接。
     */
    suspend fun readerPage(pageUrl: String): Pair<String?, String?> {
        val absolute = if (pageUrl.startsWith("http")) pageUrl else host + pageUrl
        var html = fetchHtml(absolute)
        var guard = 0
        while (guard++ < 3) {
            val img = Regex("""<img[^>]*\bid=["']img["'][^>]*>""", RegexOption.IGNORE_CASE)
                .find(html)?.value
            if (img != null) {
                val src = Regex("""\bsrc\s*=\s*["']([^"']+)["']""")
                    .find(img)?.groupValues?.get(1)
                val next = Html.findById(html, "next")?.attr("href")
                val absNext = next?.let { if (it.startsWith("http")) it else host + it }
                return src to absNext
            }
            // 没图就先点继续
            val cont = Html.findById(html, "continue")?.let { Html.firstHref(it.inner) }
                ?: Regex("""<a[^>]*id=["']continue["'][^>]*href=["']([^"']+)["']""")
                    .find(html)?.groupValues?.get(1)
                ?: break
            html = fetchHtml(if (cont.startsWith("http")) cont else host + cont)
        }
        return null to null
    }

    private fun encode(s: String): String = buildString {
        for (ch in s) {
            when {
                ch.isLetterOrDigit() || ch in "-_.~" -> append(ch)
                ch == ' ' -> append('+')
                else -> {
                    val bytes = ch.toString().encodeToByteArray()
                    for (b in bytes) {
                        append('%')
                        append("0123456789ABCDEF"[(b.toInt() shr 4) and 0xF])
                        append("0123456789ABCDEF"[b.toInt() and 0xF])
                    }
                }
            }
        }
    }
}
