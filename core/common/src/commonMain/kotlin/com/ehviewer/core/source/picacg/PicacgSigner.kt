package com.ehviewer.core.source.picacg

import kotlin.math.abs
import kotlin.random.Random
import okio.ByteString.Companion.encodeUtf8

/**
 * picacg 的请求签名。
 *
 * ```
 * signature = HMAC-SHA256(
 *     key = HMAC_KEY,
 *     msg = (path + time + nonce + method + apiKey).lowercase()
 * ).hex()
 * ```
 *
 * 三个容易踩的点（都是实测出来的，见 docs/PICACG.md §1.2、§1.3）：
 * - `path` **带 query**（`comics?page=1&s=dd`），不是只有路径；
 * - 整串在签名前 **lowercase**，所以 path 大小写不影响结果；
 * - **POST 的 body 不参与签名**。
 */
internal object PicacgSigner {

    fun signature(
        path: String,
        time: String,
        nonce: String,
        method: String,
        apiKey: String = PicacgEndpoints.API_KEY,
        hmacKey: String = PicacgEndpoints.HMAC_KEY,
    ): String {
        val message = (path + time + nonce + method + apiKey).lowercase()
        return message.encodeUtf8().hmacSha256(hmacKey.encodeUtf8()).hex()
    }

    /** 32 位十六进制 nonce；只要求随机、不重复，格式对不对服务端没校验。 */
    fun nonce(random: Random = Random.Default): String = buildString(32) {
        repeat(32) { append(HEX[random.nextInt(HEX.length)]) }
    }

    /**
     * 一组完整的请求头。
     *
     * [token] 为空表示未登录（只有 `auth/sign-in` 能这么发）。
     * 头名用小写，符合 `SourceHttp` 的约定。
     */
    fun headers(
        path: String,
        method: String,
        token: String,
        time: String,
        nonce: String,
        channel: String = PicacgEndpoints.DEFAULT_CHANNEL,
        imageQuality: String = PicacgEndpoints.DEFAULT_IMAGE_QUALITY,
        uuid: String = PicacgEndpoints.APP_UUID,
        appVersion: String = PicacgEndpoints.APP_VERSION,
        buildVersion: String = PicacgEndpoints.APP_BUILD_VERSION,
    ): Map<String, String> = buildMap {
        put("api-key", PicacgEndpoints.API_KEY)
        put("accept", "application/vnd.picacomic.com.v1+json")
        put("app-channel", channel)
        put("time", time)
        put("nonce", nonce)
        put("app-version", appVersion)
        put("app-build-version", buildVersion)
        put("app-uuid", uuid)
        put("image-quality", imageQuality)
        put("app-platform", PicacgEndpoints.APP_PLATFORM)
        put("content-type", "application/json; charset=UTF-8")
        put("user-agent", "okhttp/3.8.1")
        put("version", "v1.4.1")
        put("host", "picaapi.picacomic.com")
        put("signature", signature(path, time, nonce, method))
        if (token.isNotBlank()) put("authorization", token)
    }

    /** 服务器时间与本地时间的偏差是否在容忍范围内（实测 ±180s 可用，±300s 报 1029）。 */
    fun isTimeSynced(localSeconds: Long, serverSeconds: Long, toleranceSeconds: Long = 240): Boolean = abs(localSeconds - serverSeconds) <= toleranceSeconds

    /** 需要往本地时间上补多少秒才是服务器时间（本地慢就是正数）。 */
    fun skewSeconds(localSeconds: Long, serverSeconds: Long): Long = serverSeconds - localSeconds

    private const val HEX = "0123456789abcdef"
}
