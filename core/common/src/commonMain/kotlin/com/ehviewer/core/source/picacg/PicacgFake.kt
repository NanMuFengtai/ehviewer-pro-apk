package com.ehviewer.core.source.picacg

import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import com.ehviewer.core.source.SourceSession
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference

/**
 * 哔咔的**测试夹具**：按真机响应形状拼 JSON，供单测和 iOS 冒烟路由使用。
 *
 * App 的生产路径不引用它——内测假数据开关已经去掉，真账号链路（登录/列表/详情/
 * 章节/下载/收藏）在真接口上跑通，界面不再需要假数据兜底。
 *
 * 还留在 `commonMain` 是因为 iOS 的 `shared/` 冒烟路由（`DSH_SMOKE_ROUTE=picacg*`）
 * 直接引用它；真要挪进 `commonTest`，得同时把那段 iOS 冒烟代码一起去掉。
 *
 * 所有 JSON 都按真机响应形状拼；**图片字节这里是空实现**，
 * 图片地址的判定（[isFakeImage]）统一在这里。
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

    /** 假响应用的真实站点主机名：http 实现据此截掉前缀，只留路径。 */
    const val API_HOST = "picaapi.picacomic.com/"

    fun isFakeImage(url: String): Boolean = url.startsWith(IMAGE_SCHEME)

    /**
     * 「模拟直链过期」时用的假图床主机。
     *
     * 打开 [expiredToken] 后，正文页地址不再是 `fake-image:`（那种是本地生成、不经过 HTTP），
     * 而是这个主机下的 http 地址：第一次取 `/pages` 给 `token=stale`，取图回 401；
     * 阅读器回详情刷新一次后给 `token=fresh`，重放拿到图。
     * 这样「401 → 刷新直链 → 重放一次」这条真机路径不用真账号也能验。
     */
    const val IMAGE_HOST = "fake.picacg.local"

    fun usesFakeImageHost(url: String): Boolean = url.contains(IMAGE_HOST)

    /** 取图时假图床返回的状态码：`token=fresh` 才给 200。 */
    fun imageStatus(url: String): Int = if (url.contains("token=fresh")) 200 else 401

    /** `/pages` 被请求过几次：[expiredToken] 用它决定「第一次给旧令牌，刷新后给新令牌」。 */
    private val pagesCalls = kotlin.concurrent.atomics.AtomicInt(0)

    /**
     * 让正文页直链一开始就过期（只在 debug 的假数据里用）。
     *
     * 打开后第一次 `/pages` 给 `token=stale`，之后（也就是刷新过一次）给 `token=fresh`；
     * 每次改写这个开关都会清零计数，方便反复演示。
     */
    @Volatile
    var expiredToken: Boolean = false
        set(value) {
            field = value
            pagesCalls.store(0)
        }

    /** 相关推荐的编号起点，避开列表页（页码 × 100 + 序号）用掉的那段。 */
    private const val RECOMMEND_BASE = 900_000

    /**
     * 假数据的 comic id：**24 位十六进制**，和真实 picacg 一致。
     *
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

    /**
     * 假服务端的「我的收藏」。
     *
     * 有状态是故意的：真机点完收藏再进详情，`isFavourite` 必须变 true，
     * 否则「收藏成功了但界面还是未收藏」这种情况验不出来。
     *
     * 用 `AtomicReference<Set<String>>` 做写时复制：core 是 common 代码，
     * `java.util.concurrent.ConcurrentHashMap` 只有 JVM 有，iOS 目标会直接编不过。
     * 收藏是低频写、读多，复制一个几元素的 set 比加锁省事。
     */
    private val favorites = AtomicReference<Set<String>>(emptySet())

    private fun isFavourite(id: String): Boolean = id in favorites.load()

    /** 取反一次，返回切换后的状态（真接口就是这个语义）。 */
    private fun toggleFavourite(id: String): Boolean {
        while (true) {
            val current = favorites.load()
            val next = if (id in current) current - id else current + id
            if (favorites.compareAndSet(current, next)) return id in next
        }
    }

    /**
     * 把假数据切成「未登录」。
     *
     * 真实链路的未登录现场（网络收藏项置灰、菜单写「需要登录」）在假数据模式下造不出来，
     * 因为假会话恒为已登录。打开这个开关后：
     * - [PicacgFakeSession] 报 `signedIn = false`；
     * - 业务请求（收藏、列表）回信封 `code=1005`，和真服务端一致。
     */
    @Volatile
    var signedOut: Boolean = false

    /**
     * 让收藏接口失败（只在内测假数据里用）。
     *
     * 打开后收藏开关（`POST comics/<id>/favourite`）回 1005，用来验「失败时界面不假装成功」；
     * 此时**不改**收藏状态（真服务端失败也不会切）。
     * 收不到真账号时，失败分支只有这条路径能验。
     */
    @Volatile
    var failFavorite: Boolean = false

    fun resetFavorites() {
        favorites.store(emptySet())
    }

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
            "\"description\":\"这是测试数据集，用来验证列表/详情/章节的结构。真实内容走站点接口。\"",
            "\"tags\":[\"巨乳\",\"中出\",\"校服\"]",
            "\"categories\":[\"女裝\"]",
            "\"likesCount\":${1000 + (seed % 40) * 37}",
            "\"commentsCount\":12",
            "\"pagesCount\":${24 + (seed % 12) * 6}",
            "\"epsCount\":" + if (seed in SINGLE_CHAPTER_NUMBERS) "1" else "2",
            thumbJson(id),
            "\"isFavourite\":" + isFavourite(id),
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

    /**
     * 没有章节表的「单话本」编号。
     *
     * 用它验「一本书只有一话」那条链路（详情页没有章節列表、整本下载落一个话目录、
     * 卡片 1 話 · 12P、阅读器按话 1/12）。只影响假响应，真接口仍是服务器给什么返回什么。
     */
    val SINGLE_CHAPTER_NUMBERS = setOf(101)

    private fun epsBody(path: String): String {
        val id = path.substringAfter("comics/").substringBefore("/eps")
        if (numberOf(id) in SINGLE_CHAPTER_NUMBERS) {
            // 空章节表 == 单话本（core 的 PicacgSource 会把它当「没有话」处理）
            return "{\"code\":200,\"message\":\"success\",\"data\":{\"eps\":{\"docs\":[]," +
                "\"total\":0,\"page\":1,\"pages\":1}}}"
        }
        return "{\"code\":200,\"message\":\"success\",\"data\":{\"eps\":{\"docs\":[" +
            "{\"title\":\"第 2 话 後編\"},{\"title\":\"第 1 话 前編\"}" +
            "],\"total\":2,\"page\":1,\"pages\":1}}}"
    }

    private fun pagesBody(order: Int): String {
        // 模拟直链过期：走 http 假图床，第一次给旧令牌，刷新一次后给新令牌
        val stale = expiredToken && pagesCalls.addAndFetch(1) <= 1
        val docs = (1..12).joinToString(",") { page ->
            if (expiredToken) {
                val token = if (stale) "stale" else "fresh"
                "{\"media\":{\"fileServer\":" + str("https://$IMAGE_HOST/media/") + ",\"path\":" +
                    str("p$order-$page.jpg?token=$token") + "}}"
            } else {
                "{\"media\":{\"fileServer\":" + str(IMAGE_SCHEME) + ",\"path\":" + str("p$order-$page") + "}}"
            }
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

    /**
     * 我的收藏列表：**只返回真收藏过的**。
     *
     * 以前这里直接给一页假数据，结果是「取消收藏后列表里那本还在」——
     * 界面看着正常，其实列表根本没按收藏过滤，这种假绿最坑。
     */
    private fun favoritesBody(): String {
        val ids = favorites.load().sorted()
        val docs = ids.joinToString(",") { id -> comicJson(id, numberOf(id)) }
        return "{\"code\":200,\"message\":\"success\",\"data\":{\"comics\":{\"docs\":[$docs]," +
            "\"total\":${ids.size},\"limit\":20,\"page\":1,\"pages\":${if (ids.isEmpty()) 0 else 1}}}}"
    }

    /**
     * 收藏开关的回包：真接口是 `{"data":{"action":"favourite"|"un_favourite"}}`。
     * [failFavorite] 打开时给 1005，看界面会不会假装成功（此时**不改**收藏状态）。
     */
    private fun favoriteResponse(nowFavourite: Boolean?): String = when {
        failFavorite || nowFavourite == null ->
            "{\"code\":1005,\"message\":\"unauthorized\",\"error\":1005,\"data\":{}}"
        else ->
            "{\"code\":200,\"message\":\"success\",\"data\":{\"action\":\"${if (nowFavourite) "favourite" else "un_favourite"}\"}}"
    }

    private fun categoriesBody(): String = "{\"code\":200,\"message\":\"success\",\"data\":{\"categories\":[" +
        "{\"title\":\"女裝\",\"thumb\":null},{\"title\":\"純愛\",\"thumb\":null},{\"title\":\"NTR\",\"thumb\":null}" +
        "]}}"

    /** 需要登录的路径：未登录时服务端回 1005（真机行为，见 docs/PICACG.md §1.3）。 */
    private fun requiresLogin(path: String): Boolean = path.startsWith("comics") || path.startsWith("users/") || path.startsWith("categories")

    /** 按路径返回假响应。路径是去掉 base 之后那一段（带 query）。 */
    fun response(path: String): SourceResponse {
        if (signedOut && requiresLogin(path)) {
            return SourceResponse(
                status = 200,
                body = "{\"code\":1005,\"message\":\"unauthorized\",\"error\":1005,\"data\":{}}".encodeToByteArray(),
            )
        }
        val body = when {
            path.startsWith("categories") -> categoriesBody()
            path.contains("leaderboard") -> listBody(6)
            path.contains("advanced-search") -> comicsBody(3, 1)
            path.contains("/eps?") -> epsBody(path)
            path.contains("/pages?") -> {
                val order = Regex("/order/(\\d+)/").find(path)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                pagesBody(order)
            }
            path.contains("/recommendation") -> listBody(4)
            // 收藏：POST comics/<id>/favourite 是**一个开关**（真接口取反，回包带 action）；
            // 列表是 users/favourite（英式）。美式 /favorite、/favorites 在真接口上是 404。
            path.endsWith("/favourite") -> {
                val id = path.removeSuffix("/favourite").substringAfter("comics/")
                favoriteResponse(if (failFavorite) null else toggleFavourite(id))
            }
            path.startsWith("users/favourite") -> favoritesBody()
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

    /** [response] 的取路径版本：完整 URL 进来，截到 [API_HOST] 之后那一段。 */
    fun responseForUrl(url: String): SourceResponse = response(url.substringAfter(API_HOST, url))
}

/** [PicacgFake.response] 的传输层包装。 */
object PicacgFakeHttp : SourceHttp {
    override suspend fun get(url: String, headers: Map<String, String>, range: LongRange?): SourceResponse = PicacgFake.responseForUrl(url)

    override suspend fun post(url: String, headers: Map<String, String>, body: ByteArray): SourceResponse = PicacgFake.responseForUrl(url)
}

/** 假会话：永远「已登录」，内测用。 */
object PicacgFakeSession : SourceSession {
    override val signedIn: Boolean get() = !PicacgFake.signedOut

    override suspend fun authHeaders(): Map<String, String> = mapOf("authorization" to PicacgFake.TOKEN)
}
