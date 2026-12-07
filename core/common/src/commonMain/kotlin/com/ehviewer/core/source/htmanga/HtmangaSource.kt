package com.ehviewer.core.source.htmanga

import com.ehviewer.core.source.QueryMode
import com.ehviewer.core.source.Source
import com.ehviewer.core.source.SourceCapability
import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceId
import com.ehviewer.core.source.SourceImage
import com.ehviewer.core.source.SourcePage
import com.ehviewer.core.source.SourceQuery
import com.ehviewer.core.source.SourceTag
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn

private const val USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

/**
 * 绅士漫画（wnacg）内容源。
 *
 * 和 hitomi/picacg 不一样的几点，接 UI 时要知道：
 * 1. **HTML 抓取**，解析在 [HtmangaParser]，没有 JSON 接口；
 * 2. 一本就是一组图，没有章节（`chapters` 留空，`detail` 忽略 `chapter`）；
 * 3. 图片地址带 `verify` 签名，**按天有效**，只放在本次 detail 返回的 [SourceImage.urls] 里，
 *    不落库、不跨天缓存；过期就重新 detail 一次；
 * 4. 图片没有防盗链，`SourceImage.headers` 为空。
 */
class HtmangaSource(
    private val http: SourceHttp,
    private val baseUrl: String = HtmangaEndpoints.DEFAULT_BASE_URL,
) : Source {

    override val id: SourceId = SourceId.HTMANGA

    override val capabilities: Set<SourceCapability> = setOf(
        SourceCapability.LATEST,
        SourceCapability.SEARCH,
        SourceCapability.TAG_BROWSE,
    )

    override suspend fun list(query: SourceQuery): SourcePage = guard {
        val page = query.page + 1
        val url = when (query.mode) {
            QueryMode.LATEST -> HtmangaEndpoints.latest(baseUrl, page)
            QueryMode.SEARCH -> {
                if (query.text.isBlank()) return@guard SourcePage(emptyList(), query.page, hasMore = false)
                HtmangaEndpoints.search(baseUrl, query.text, page)
            }
            QueryMode.TAGS -> {
                // 标签浏览在这里就是「按分类看」：name 传分类 id 或页面上的分类名
                val categoryId = HtmangaEndpoints.categoryId(query.tags.firstOrNull()?.name)
                    ?: return@guard SourcePage(emptyList(), query.page, hasMore = false)
                HtmangaEndpoints.category(baseUrl, categoryId, page)
            }
            else -> throw SourceException.Unsupported(SourceCapability.SEARCH)
        }
        val html = fetchText(url)
        val parsed = HtmangaParser.parseList(html)
        throwIfCaptcha(html, parsed.comics.isEmpty())
        SourcePage(
            galleries = parsed.comics.map { it.toGallery() },
            page = query.page,
            hasMore = parsed.lastPage?.let { page < it } == true,
        )
    }

    override suspend fun detail(id: String, chapter: String?, includeRelated: Boolean): SourceGalleryDetail = guard {
        // 章节参数只为契约兼容，这个源没有多话
        val detailHtml = fetchText(HtmangaEndpoints.detail(baseUrl, id))
        val meta = HtmangaParser.parseDetail(detailHtml)
        throwIfCaptcha(detailHtml, meta.title.isBlank() && meta.pageCount == 0)

        val galleryHtml = fetchText(HtmangaEndpoints.gallery(baseUrl, id))
        val images = HtmangaParser.parseGalleryImages(galleryHtml)
        if (images.isEmpty()) {
            throwIfCaptcha(galleryHtml, true)
            throw SourceException.Parse("没有解析到图片，wnacg 可能改版了")
        }
        SourceGalleryDetail(
            gallery = SourceGallery(
                source = SourceId.HTMANGA,
                id = id,
                title = meta.title.ifBlank { "wnacg #$id" },
                cover = meta.coverUrl?.let { SourceImage(urls = listOf(it)) },
                // 页数以图片表为准；页面上的「62P」只做展示兜底
                pageCount = images.size,
                kind = meta.category,
                tags = meta.tags.map { SourceTag("tag", it) },
            ),
            pages = images.map { SourceImage(urls = listOf(it)) },
            uploader = meta.uploader,
            relatedIds = HtmangaParser.parseRelatedIds(detailHtml),
        )
    }

    private suspend fun fetchText(url: String): String {
        val response = http.get(url, headersOf(USER_AGENT))
        if (response.status == 404 || response.status == 410) {
            throw SourceException.NotFound(url)
        }
        if (!response.isSuccess) {
            throw SourceException.Http(response.status, url)
        }
        return response.text()
    }

    private fun headersOf(userAgent: String): Map<String, String> = mapOf("user-agent" to userAgent)

    /** 验证码页表现为「没有任何卡片/标题」+「驗證碼」，要报可读错误，别让用户以为没结果。 */
    private fun throwIfCaptcha(html: String, empty: Boolean) {
        if (!empty) return
        if (html.contains("驗證碼") || html.contains("验证码")) {
            throw SourceException.Parse("wnacg 要求输入验证码，请用浏览器打开站点过一次验证")
        }
    }

    private fun HtmangaComic.toGallery(): SourceGallery = SourceGallery(
        source = SourceId.HTMANGA,
        id = id,
        title = title,
        cover = coverUrl?.let { SourceImage(urls = listOf(it)) },
        pageCount = pages,
        publishedAt = parseDate(postedAt),
    )

    private fun parseDate(text: String?): kotlinx.datetime.Instant? {
        val raw = text?.trim()?.takeIf { it.length >= 10 } ?: return null
        return runCatching {
            LocalDate.parse(raw.substring(0, 10)).atStartOfDayIn(TimeZone.UTC)
        }.getOrNull()
    }

    private suspend fun <T> guard(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: SourceException) {
        throw e
    } catch (e: Throwable) {
        throw SourceException.Network(e.message ?: "wnacg 请求失败", e)
    }
}
