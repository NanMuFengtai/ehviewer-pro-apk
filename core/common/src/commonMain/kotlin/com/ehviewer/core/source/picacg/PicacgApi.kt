package com.ehviewer.core.source.picacg

import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceSession
import kotlin.time.Clock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put

/**
 * picacg 的请求层：签名、token、信封解包、各接口。
 *
 * 所有失败都收敛成 [SourceException]；签名错但 HTTP 200 的那种「假成功」也在
 * [PicacgErrors.missingData] 里处理掉。
 */
internal class PicacgApi(
    private val http: SourceHttp,
    private val session: SourceSession,
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val channel: String = PicacgEndpoints.DEFAULT_CHANNEL,
    private val imageQuality: String = PicacgEndpoints.DEFAULT_IMAGE_QUALITY,
    private val uuid: String = PicacgEndpoints.APP_UUID,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** 发一个请求并返回信封里的 `data`。 */
    suspend fun data(
        path: String,
        method: String = "GET",
        body: String? = null,
        sendAuth: Boolean = true,
    ): JsonElement {
        val token = if (sendAuth) session.authHeaders()["authorization"].orEmpty() else ""
        val time = (clock() / 1000).toString()
        val nonce = PicacgSigner.nonce()
        val headers = PicacgSigner.headers(
            path = path,
            method = method,
            token = token,
            time = time,
            nonce = nonce,
            channel = channel,
            imageQuality = imageQuality,
            uuid = uuid,
        )
        val url = PicacgEndpoints.urlOf(path)
        val response = if (method.equals("POST", ignoreCase = true)) {
            http.post(url, headers, (body ?: "").encodeToByteArray())
        } else {
            http.get(url, headers)
        }
        val text = response.text()
        PicacgErrors.check(response.status, text, url)
        val envelope = runCatching {
            json.decodeFromString<PicacgEnvelope<JsonElement>>(text)
        }.getOrElse { e ->
            throw SourceException.Parse("哔咔响应不是预期的 JSON（$url）：${e.message ?: ""}")
        }
        if (envelope.code != PicacgErrors.CODE_OK) {
            throw PicacgErrors.envelopeError(envelope.code, envelope.message, url)
        }
        return envelope.data ?: throw PicacgErrors.missingData(url)
    }

    private inline fun <reified T> decode(element: JsonElement, url: String): T = runCatching {
        json.decodeFromJsonElement<T>(element)
    }.getOrElse { e ->
        throw SourceException.Parse("哔咔响应结构变了（$url）：${e.message ?: ""}")
    }

    suspend fun comics(page: Int, sort: String, category: String?): PicacgComicsPage {
        val path = PicacgEndpoints.comics(page, sort, category)
        return decode<PicacgComicsData>(data(path), path).comics
    }

    suspend fun advancedSearch(page: Int, keyword: String, sort: String): PicacgComicsPage {
        val path = PicacgEndpoints.advancedSearch(page)
        val body = buildJsonObject {
            put("keyword", keyword)
            put("sort", sort)
        }.toString()
        return decode<PicacgComicsData>(data(path, method = "POST", body = body), path).comics
    }

    suspend fun comic(id: String): PicacgComic {
        val path = PicacgEndpoints.comic(id)
        return decode<PicacgComicData>(data(path), path).comic
    }

    /** 全部话标题，**按阅读顺序**（接口给的是新→旧，这里翻过来）。 */
    suspend fun episodeTitles(id: String): List<String> {
        val titles = mutableListOf<String>()
        var page = 1
        while (true) {
            val path = PicacgEndpoints.eps(id, page)
            val body = decode<PicacgEpsData>(data(path), path).eps
            titles += body.docs.map { it.title }
            if (body.pages <= 0 || page >= body.pages) break
            page++
            if (page > MAX_EP_PAGES) {
                throw SourceException.Parse("哔咔章节页数异常（超过 $MAX_EP_PAGES 页）")
            }
        }
        return titles.asReversed()
    }

    /** 某一话（[order] 从 1 开始）的全部页。 */
    suspend fun episodePages(id: String, order: Int): List<PicacgThumb> {
        val pages = mutableListOf<PicacgThumb>()
        var page = 1
        while (true) {
            val path = PicacgEndpoints.pages(id, order, page)
            val body = decode<PicacgPagesData>(data(path), path).pages
            pages += body.docs.map { it.media }
            if (body.pages <= 0 || page >= body.pages) break
            page++
            if (page > MAX_PAGE_PAGES) {
                throw SourceException.Parse("哔咔页表页数异常（超过 $MAX_PAGE_PAGES 页）")
            }
        }
        return pages
    }

    suspend fun recommendation(id: String): List<PicacgComic> {
        val path = PicacgEndpoints.recommendation(id)
        return decode<PicacgRecommendationData>(data(path), path).comics
    }

    suspend fun random(): List<PicacgComic> {
        val path = PicacgEndpoints.RANDOM
        return decode<PicacgRecommendationData>(data(path), path).comics
    }

    suspend fun leaderboard(tt: String): List<PicacgComic> {
        val path = PicacgEndpoints.leaderboard(tt)
        return decode<PicacgRecommendationData>(data(path), path).comics
    }

    suspend fun categories(): List<PicacgCategory> {
        val path = PicacgEndpoints.CATEGORIES
        return decode<PicacgCategoriesData>(data(path), path).categories
    }

    /**
     * 邮箱 + 密码换 token。
     *
     * 登录请求**不带** `authorization`（本来就没有有效 token）；
     * 密码错是 400/1004，被 [PicacgErrors] 映射成 Unauthorized。
     */
    suspend fun signIn(email: String, password: String): String {
        val path = PicacgEndpoints.SIGN_IN
        val body = buildJsonObject {
            put("email", email)
            put("password", password)
        }.toString()
        val element = data(path, method = "POST", body = body, sendAuth = false)
        val token = decode<PicacgSignInData>(element, path).token
        if (token.isBlank()) throw SourceException.Parse("哔咔登录成功但没有拿到 token")
        return token
    }

    /**
     * 加入 / 移出网络收藏。
     *
     * 服务端不返回有用数据，只看信封的 `code`：非 0 由 [PicacgErrors] 映射成
     * Unauthorized / RateLimited 等，所以这里返回 Unit。
     */
    suspend fun setFavorite(id: String, favorite: Boolean) {
        // 服务端只有一个「取反」接口，没有加入/移出两条路径。
        // 所以先读当前状态：已经一致就不发请求；不一致才 POST 切换一次。
        // 不读就切的话，界面状态过期（另一台设备改过）时会把用户的意图反过来执行。
        if (comic(id).isFavourite == favorite) return
        data(PicacgEndpoints.favourite(id), method = "POST", body = "{}")
    }

    /** 当前是否已在网络收藏里（详情接口的 `isFavourite`）。 */
    suspend fun favoriteState(id: String): Boolean = comic(id).isFavourite

    /** 我的收藏列表，0 基页号。 */
    suspend fun favorites(page: Int): PicacgComicsPage {
        val path = PicacgEndpoints.favorites(page + 1)
        return decode<PicacgComicsData>(data(path), path).comics
    }

    private companion object {
        /** 防服务端给个巨大 pages 把客户端拖死；正常一本几百话也就 10 页以内。 */
        const val MAX_EP_PAGES = 50
        const val MAX_PAGE_PAGES = 200
    }
}
