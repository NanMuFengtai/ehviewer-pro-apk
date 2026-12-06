package com.ehviewer.core.source.eh

import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * E 站网络收藏夹的**线上格式**。
 *
 * 抽成纯函数是有原因的：这三个请求的字段（`favcat`/`favdel`/`ddact`/`modifygids[]`）
 * 写错不会报错，服务端只回一页「操作成功」的 HTML，用户以为收藏了、其实没有。
 * 所以字段拼法单拎出来，单测直接对着字符串断言。
 */
object EhFavWire {

    /** 单本加入 / 换夹 / 移出都打这个端点。 */
    const val POPUP_PATH = "/gallerypopups.php"

    /** 批量移动打收藏夹列表端点。 */
    const val BATCH_PATH = "/favorites.php"

    /** 合法网络夹 0..9。 */
    val CATEGORIES = 0..9

    fun singleUrl(origin: String, gid: Long, token: String, remove: Boolean): String = "$origin$POPUP_PATH?gid=$gid&t=$token&act=" + if (remove) "deletefav" else "addfav"

    /**
     * 加入 / 换夹的表单体。
     *
     * E 站靠 `favcat=<0..9>` 决定落到哪个夹；`apply` 两个取值服务端都认，
     * 这里统一用 `Apply Changes`（加入和改夹走同一支）。
     */
    fun singleBody(dstCat: Int, note: String = ""): String {
        require(dstCat in CATEGORIES) { "dstCat 必须在 0..9：$dstCat" }
        return "favcat=$dstCat&favnote=${encode(note)}&apply=Apply+Changes&update=1"
    }

    fun batchUrl(origin: String, srcCat: Int): String {
        require(srcCat in CATEGORIES) { "srcCat 必须在 0..9：$srcCat" }
        return "$origin$BATCH_PATH?favcat=$srcCat"
    }

    /**
     * 批量移动/移出的表单体。
     *
     * `dstCat = -1` 是移出（`ddact=delete`），0..9 是移到对应夹（`ddact=favN`）。
     * 注意这里的前缀是 `fav`、单本那边是裸数字，两边不一致是站点行为，不是笔误。
     */
    fun batchBody(dstCat: Int, gids: List<Long>): String {
        val action = when (dstCat) {
            -1 -> "delete"
            in CATEGORIES -> "fav$dstCat"
            else -> throw IllegalArgumentException("dstCat 只能是 -1 或 0..9：$dstCat")
        }
        require(gids.isNotEmpty()) { "批量操作至少要一本" }
        return buildString {
            append("ddact=").append(action)
            gids.forEach { append("&modifygids%5B%5D=").append(it) }
        }
    }

    /** 表单体里的值要 percent-encode（空格变 `+`，和浏览器的 form 提交一致）。 */
    fun encode(value: String): String = buildString {
        value.encodeToByteArray().forEach { byte ->
            val c = byte.toInt() and 0xff
            when {
                c == ' '.code -> append('+')
                c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code -> append(c.toChar())
                c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code -> append(c.toChar())
                else -> append('%').append(HEX[c shr 4]).append(HEX[c and 0x0f])
            }
        }
    }

    private val HEX = "0123456789ABCDEF".toCharArray()

    /** 站点没有专门错误码，未登录时也是 200 加一页提示，只能靠正文认。 */
    fun looksSignedOut(html: String): Boolean {
        val text = html.lowercase()
        return text.contains("you are not signed in") ||
            text.contains("请先登录") ||
            text.contains("sign in to continue") ||
            text.contains("not signed in")
    }
}

/**
 * 收藏弹窗页（`gallerypopups.php`）里「当前在哪个夹」的解析。
 *
 * 只认一个东西：`<select name="favcat">` 里带 `selected` 的那个 `<option>`。
 * 页面其余部分不看——收藏改动本身不靠这个页面判断。
 */
object EhFavParser {

    private val selectedCat = Regex("""<option[^>]*\bvalue=["'](\d)["'][^>]*\bselected\b""", RegexOption.IGNORE_CASE)
    private val selectedCatReversed = Regex("""<option[^>]*\bselected\b[^>]*\bvalue=["'](\d)["']""", RegexOption.IGNORE_CASE)

    /** 当前所在夹 0..9；没收藏（没有任何 selected）返回 null。 */
    fun selectedCategory(html: String): Int? {
        val m = selectedCat.find(html) ?: selectedCatReversed.find(html) ?: return null
        return m.groupValues[1].toIntOrNull()?.takeIf { it in EhFavWire.CATEGORIES }
    }
}

/** 一次网络收藏操作的结果。批量操作不解析返回的列表，UI 拉一次收藏夹即可。 */
data class EhFavResult(val success: Boolean, val movedCount: Int = 0)

/**
 * E 站网络收藏夹。
 *
 * 和 App 里 `EhEngine` 的关系：那边是原版（Rust/OkHttp 时代）的实现，Android 在用；
 * 这里给 iOS（以及以后要接的 core 侧）用，**只共用线上格式**，不共用页面解析。
 *
 * 三条约定：
 * 1. 单本：`gallerypopups.php?gid&t&act=addfav|deletefav`，表单 `favcat`；
 * 2. 批量：`favorites.php?favcat=<源夹>`，表单 `ddact=favN|delete` + `modifygids[]`；
 * 3. 批量加入要**一本一本来、间隔 1 秒**，并发会触发站点风控（原版 issue #1190 就是这么修的）。
 */
class EhFavoritesApi(
    private val http: SourceHttp,
    private val origin: String = DEFAULT_ORIGIN,
    /** 两次单本收藏之间的间隔；单测里注入 0 免得等。 */
    private val intervalMillis: Long = 1000,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {

    suspend fun modifyFavorites(gid: Long, token: String, dstCat: Int, note: String = ""): EhFavResult {
        val remove = dstCat == -1
        if (!remove) require(dstCat in EhFavWire.CATEGORIES) { "dstCat 必须是 -1 或 0..9：$dstCat" }
        val url = EhFavWire.singleUrl(origin, gid, token, remove)
        val body = if (remove) {
            // 移出时服务端不看 favcat，给个空表单即可
            "apply=Apply+Changes"
        } else {
            EhFavWire.singleBody(dstCat, note)
        }
        val response = post(url, body)
        return EhFavResult(success = check(response, url))
    }

    /** 现在在哪个夹；没收藏返回 null。用来在菜单里标出当前夹、并决定要不要显示「移出」。 */
    suspend fun favoriteSlot(gid: Long, token: String): Int? {
        val url = "${EhFavWire.singleUrl(origin, gid, token, remove = false)}"
        val response = try {
            http.get(url, emptyMap())
        } catch (e: CancellationException) {
            throw e
        }
        if (!response.isSuccess) throw SourceException.Http(response.status, url)
        if (EhFavWire.looksSignedOut(response.text())) throw SourceException.Unauthorized("E 站登录已失效")
        return EhFavParser.selectedCategory(response.text())
    }

    /** 批量移动/移出，签名和 Android 的 `EhEngine.modifyFavorites(gidArray, srcCat, dstCat)` 一致。 */
    suspend fun modifyFavorites(gidArray: List<Long>, srcCat: Int, dstCat: Int): EhFavResult {
        if (gidArray.isEmpty()) return EhFavResult(true, 0)
        val url = EhFavWire.batchUrl(origin, srcCat)
        val body = EhFavWire.batchBody(dstCat, gidArray)
        val response = post(url, body)
        return EhFavResult(success = check(response, url), movedCount = gidArray.size)
    }

    /** 批量加入：逐本、间隔 [intervalMillis]，中途失败就停（不要继续打）。 */
    suspend fun addFavorites(items: List<Pair<Long, String>>, dstCat: Int): EhFavResult {
        var moved = 0
        items.forEachIndexed { index, (gid, token) ->
            if (index > 0 && intervalMillis > 0) sleep(intervalMillis)
            val result = modifyFavorites(gid, token, dstCat)
            if (!result.success) return EhFavResult(false, moved)
            moved++
        }
        return EhFavResult(true, moved)
    }

    private suspend fun post(url: String, form: String): com.ehviewer.core.source.SourceResponse = try {
        http.post(
            url = url,
            headers = mapOf("content-type" to "application/x-www-form-urlencoded"),
            body = form.encodeToByteArray(),
        )
    } catch (e: CancellationException) {
        throw e
    }

    private fun check(response: com.ehviewer.core.source.SourceResponse, url: String): Boolean {
        if (!response.isSuccess) throw SourceException.Http(response.status, url)
        // 未登录也是 200，只能认正文
        if (EhFavWire.looksSignedOut(response.text())) throw SourceException.Unauthorized("E 站登录已失效")
        return true
    }

    companion object {
        const val DEFAULT_ORIGIN = "https://e-hentai.org"
    }
}
