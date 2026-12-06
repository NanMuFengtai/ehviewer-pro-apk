package com.hippo.ehviewer.picacg

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * 内测用的假数据（只在 debug 包 + 设置开关都满足时生效）。
 *
 * 账号没到位之前，用它把「列表 → 详情 → 章节 → 阅读器」整条 UI 链走通：
 * 所有 JSON 都按真机响应形状拼，图片是本地生成的位图（不联网也能看）。
 * **它不模拟网络失败、限流这些**，那些等真实账号再验。
 */
object PicacgFake {

    const val TOKEN = "fake-picacg-token"

    /**
     * 假图床地址前缀。
     *
     * 注意不能带 `//`：契约里的图片地址是 `fileServer + "/static/" + path`，
     * 拼接前会 trimEnd('/')，写成 `fake-image://` 会被削成 `fake-image:`，前缀判断就失配了。
     */
    const val IMAGE_SCHEME = "fake-image:"

    fun isFakeImage(url: String): Boolean = url.startsWith(IMAGE_SCHEME)

    /** 相关推荐的编号起点，避开列表页（页码 × 100 + 序号）用掉的那段。 */
    private const val RECOMMEND_BASE = 900_000

    /**
     * 假数据的 comic id：**24 位十六进制**，和真实 picacg 一致。
     *
     * 以前是 `fake-1-0` 这种，`PicacgId.toLongGid` 一校验就抛 Parse，
     * 假数据下点下载会直接失败、GID_TEXT 那条链路离线验不了。
     * 编号规则：列表 `页码 × 100 + 序号`，推荐 `900000 + 序号`，转十六进制写成**前 8 位**，
     * 后面补 16 个 0。
     *
     * 为什么编号要放前面：`PicacgId.toLongGid` 取的是**前 15 位**十六进制当 60 bit 的 GID，
     * 编号放末尾（比如 `…0064`）会让所有假数据都算成 gid = 0，两本书撞同一个下载主键。
     * 放前 8 位后 gid = 编号 << 28，互不相同。
     */
    fun idOf(n: Int): String = n.toString(16).padStart(8, '0') + "0".repeat(16)

    /** 从假 id 反解编号（详情/推荐按它算种子，标题才能和列表里看到的一致）。 */
    fun numberOf(id: String): Int = id.trim().lowercase().take(8).toIntOrNull(16) ?: 0

    private data class FakeComic(val id: String, val title: String, val author: String)

    private val comics = listOf(
        FakeComic("fake-1", "测试本·巨乳學姐", "fei"),
        FakeComic("fake-2", "测试本·放課後の教室", "sakurai"),
        FakeComic("fake-3", "测试本·巫女さん", "mikoto"),
        FakeComic("fake-4", "测试本·夏日海邊", "nanami"),
        FakeComic("fake-5", "测试本·図書館の静寂", "haruka"),
        FakeComic("fake-6", "测试本·冬の温泉", "yuki"),
    )

    private fun str(value: String) = "\"$value\""

    private fun thumbJson(id: String) = "\"thumb\":{\"fileServer\":" + str(IMAGE_SCHEME) + ",\"path\":" + str(id) + "}"

    private fun comicJson(id: String, seed: Int): String {
        val comic = comics[seed % comics.size]
        return listOf(
            "\"_id\":" + str(id),
            "\"title\":" + str(comic.title),
            "\"author\":" + str(comic.author),
            "\"chineseTeam\":\"测试汉化组\"",
            "\"description\":\"这是内测假数据，用来验证列表/详情/章节的结构。真实内容要等账号到位。\"",
            "\"tags\":[\"巨乳\",\"中出\",\"校服\"]",
            "\"categories\":[\"女裝\"]",
            "\"likesCount\":${1000 + (seed % 40) * 37}",
            "\"commentsCount\":12",
            "\"pagesCount\":${24 + (seed % 12) * 6}",
            "\"epsCount\":2",
            thumbJson(id),
            "\"isFavourite\":false",
            "\"isLiked\":false",
            "\"updated_at\":\"2026-12-05T10:00:00.000Z\"",
        ).joinToString(prefix = "{", postfix = "}", separator = ",")
    }

    /**
     * 列表：编号带页码（`页码 × 100 + 序号`），否则翻到第 2 页会和第 1 页 id 撞，
     * Compose 的 LazyGrid 直接抛「Key was already used」。
     */
    private fun comicsBody(count: Int, pages: Int, page: Int = 1): String {
        val docs = (0 until count).joinToString(",") { index ->
            val n = page * 100 + index
            comicJson(idOf(n), n)
        }
        return "{\"code\":200,\"message\":\"success\",\"data\":{\"comics\":{\"docs\":[$docs]," +
            "\"total\":$count,\"limit\":20,\"page\":$page,\"pages\":$pages}}}"
    }

    /**
     * id 里编了号（`页码 × 100 + 序号`，推荐是 `900000 + 序号`），反解出来当种子，
     * 标题/页数才能和列表里看到的那张卡完全一致。
     */
    private fun comicById(id: String): String = comicJson(id, numberOf(id))

    private fun epsBody(): String = "{\"code\":200,\"message\":\"success\",\"data\":{\"eps\":{\"docs\":[" +
        "{\"title\":\"第 2 话 後編\"},{\"title\":\"第 1 话 前編\"}" +
        "],\"total\":2,\"page\":1,\"pages\":1}}}"

    private fun pagesBody(order: Int): String {
        val docs = (1..12).joinToString(",") { page ->
            "{\"media\":{\"fileServer\":" + str(IMAGE_SCHEME) + ",\"path\":" + str("p$order-$page") + "}}"
        }
        return "{\"code\":200,\"message\":\"success\",\"data\":{\"pages\":{\"docs\":[$docs]," +
            "\"total\":12,\"page\":1,\"pages\":1}}}"
    }

    /**
     * 相关推荐 / 排行榜 / 随机：这三个端点的 `data.comics` 是**数组**，
     * 不是 `comics?page=` 那种分页对象（`{docs,pages,...}`），拼错会解析失败。
     */
    private fun listBody(count: Int): String {
        val docs = (0 until count).joinToString(",") { index ->
            comicJson(idOf(RECOMMEND_BASE + index), RECOMMEND_BASE + index)
        }
        return "{\"code\":200,\"message\":\"success\",\"data\":{\"comics\":[$docs]}}"
    }

    private fun categoriesBody(): String = "{\"code\":200,\"message\":\"success\",\"data\":{\"categories\":[" +
        "{\"title\":\"女裝\",\"thumb\":null},{\"title\":\"純愛\",\"thumb\":null},{\"title\":\"NTR\",\"thumb\":null}" +
        "]}}"

    /** 按路径返回假响应。路径是去掉 base 之后那一段（带 query）。 */
    fun response(path: String): SourceResponse {
        val body = when {
            path.startsWith("categories") -> categoriesBody()
            path.contains("leaderboard") -> listBody(6)
            path.contains("advanced-search") -> comicsBody(3, 1)
            path.contains("/eps?") -> epsBody()
            path.contains("/pages?") -> {
                val order = Regex("/order/(\\d+)/").find(path)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                pagesBody(order)
            }
            path.contains("/recommendation") -> listBody(4)
            Regex("comics/[0-9a-f]{24}$").matches(path) ->
                "{\"code\":200,\"message\":\"success\",\"data\":{\"comic\":${comicById(path.substringAfter("comics/"))}}}"
            Regex("comics\\?page=\\d+").containsMatchIn(path) -> {
                val page = Regex("page=(\\d+)").find(path)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                comicsBody(6, 3, page.coerceAtMost(3))
            }
            else -> "{\"code\":200,\"message\":\"success\",\"data\":{}}"
        }
        return SourceResponse(status = 200, body = body.encodeToByteArray())
    }

    /** 封面用的位图：一块底色 + 序号，截图里能看出换了一本。 */
    fun coverBitmap(seed: String): Bitmap {
        val width = 300
        val height = 420
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val hue = (abs(seed.hashCode()) % 360).toFloat()
        canvas.drawColor(Color.HSVToColor(floatArrayOf(hue, 0.35f, 0.85f)))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 52f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(seed.takeLast(8), width / 2f, height / 2f, paint)
        return bitmap
    }

    /** 正文页：一张带页码的 PNG，本地生成，不联网。 */
    fun pagePng(path: String): ByteArray {
        val width = 720
        val height = 1080
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val hue = (abs(path.hashCode()) % 360).toFloat()
        canvas.drawColor(Color.HSVToColor(floatArrayOf(hue, 0.25f, 0.72f)))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 96f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(path, width / 2f, height / 2f, paint)
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
    }
}

/** [PicacgFake.response] 的传输层包装。 */
object PicacgFakeHttp : SourceHttp {
    override suspend fun get(url: String, headers: Map<String, String>, range: LongRange?): SourceResponse = PicacgFake.response(url.substringAfter("picaapi.picacomic.com/", url))

    override suspend fun post(url: String, headers: Map<String, String>, body: ByteArray): SourceResponse = PicacgFake.response(url.substringAfter("picaapi.picacomic.com/", url))
}
