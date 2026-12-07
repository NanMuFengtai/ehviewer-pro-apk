package com.ehviewer.core.source.picacg

/**
 * picacg（哔咔）的常量与 URL 拼装。
 *
 * 官方客户端的域名、api-key、签名密钥、版本号都是写死的，写死在客户端里；
 * 这里集中放一份，方便以后服务端升级时**只改这一处**（docs/PICACG.md §1、§6）。
 */
internal object PicacgEndpoints {

    const val BASE = "https://picaapi.picacomic.com"

    /** 公共 api-key，所有客户端一样，不是每台设备一份。 */
    const val API_KEY = "C69BAF41DA5ABD1FFEDC6D2FEA56B"

    /**
     * 签名用的 HMAC 密钥。
     *
     * 注意 Kotlin 里 `$` 和 `\` 要转义：原文是 `~d}$Q7$eIni=V)9\RK/...`
     * （见 PicaComic `lib/network/picacg_network/headers.dart`）。
     */
    const val HMAC_KEY = "~d}\$Q7\$eIni=V)9\\RK/P.RM4;9[7|@/CA}b~OW!3?EV`:<>M7pddUBL5n|0/*Cn"

    const val APP_VERSION = "2.2.1.3.3.4"
    const val APP_BUILD_VERSION = "45"
    const val APP_PLATFORM = "android"
    const val APP_UUID = "defaultUuid"

    /** 分流，1/2/3；默认 3。 */
    const val DEFAULT_CHANNEL = "3"

    /** 图片质量：low / middle / high / original。 */
    const val DEFAULT_IMAGE_QUALITY = "original"

    /** 排序：dd 新到旧、da 旧到新、ld 最多喜欢、vd 最多指名。 */
    const val DEFAULT_SORT = "dd"

    const val SIGN_IN = "auth/sign-in"
    const val CATEGORIES = "categories"
    const val RANDOM = "comics/random"

    /** `comics/advanced-search?page=N`，POST body 带 keyword/sort。 */
    fun advancedSearch(page: Int): String = "comics/advanced-search?page=$page"

    /** 最新 / 分类共用：`comics?page=N&s=dd`，带分类时多一个 `c=`。 */
    fun comics(page: Int, sort: String = DEFAULT_SORT, category: String? = null): String = buildString {
        append("comics?page=")
        append(page)
        if (!category.isNullOrBlank()) {
            append("&c=")
            append(percentEncode(category))
        }
        append("&s=")
        append(percentEncode(sort))
    }

    fun comic(id: String): String = "comics/${percentEncode(id)}"

    /**
     * 网络收藏的加入 / 移出。
     *
     * 哔咔没有「夹子」概念，一对一的开关：`POST comics/<id>/favorite` 加入、
     * `POST comics/<id>/unfavorite` 取消，**同一个 id 再收藏一次是幂等的**。
     * 路径写法照 PicaComic 的 `picacg_network`；真机没账号时由假 HTTP 单测钉住。
     */
    fun favorite(id: String): String = "comics/${percentEncode(id)}/favorite"

    fun unfavorite(id: String): String = "comics/${percentEncode(id)}/unfavorite"

    /** 我的网络收藏列表（分页）。 */
    fun favorites(page: Int, sort: String = DEFAULT_SORT): String = "users/favorites?page=$page&s=${percentEncode(sort)}"

    fun eps(id: String, page: Int): String = "comics/${percentEncode(id)}/eps?page=$page"

    /** 某一话的页表；[order] 从 1 开始（阅读顺序，第一话是 1）。 */
    fun pages(id: String, order: Int, page: Int): String = "comics/${percentEncode(id)}/order/$order/pages?page=$page"

    fun recommendation(id: String): String = "comics/${percentEncode(id)}/recommendation"

    /** 排行榜：tt = H24 / D7 / D30。 */
    fun leaderboard(tt: String): String = "comics/leaderboard?tt=${percentEncode(tt)}&ct=VC"

    /** 去掉域名和开头的斜杠，得到签名用的 path（**保留 query**）。 */
    fun pathOf(url: String): String = url
        .removePrefix(BASE)
        .removePrefix("/")

    fun urlOf(path: String): String = "$BASE/$path"

    private const val UNRESERVED =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.~"

    /**
     * 百分号编码（UTF-8）。
     *
     * core 是 common 代码，用不了 java.net.URLEncoder，这里自己来；
     * 分类名是中文，不编码直接拼进 query 会 400。
     */
    fun percentEncode(value: String): String = buildString {
        for (byte in value.encodeToByteArray()) {
            val ch = byte.toInt() and 0xFF
            val c = ch.toChar()
            if (c in UNRESERVED) {
                append(c)
            } else {
                append('%')
                append(HEX[ch shr 4])
                append(HEX[ch and 0x0F])
            }
        }
    }

    private const val HEX = "0123456789ABCDEF"
}
