package com.hippo.ehviewer.picacg

import com.ehviewer.core.source.SourceImage
import java.io.IOException
import kotlinx.coroutines.delay

/**
 * 正文页图片的失败与过期策略（判据都是纯函数，单测锁住）。
 *
 * 真机上一定会遇到的两件事，假数据以前验不出来：
 * 1) picacg 的直链带时效令牌，过期后取图回 401/403——现在的表现是「一直转圈」或裂图；
 * 2) 一话十几张图同时打出去，被图床限流，表现为「集体慢慢失败」。
 *
 * 所以：**401/403 → 回详情重新取这一页直链 → 重放一次**；连续失败 3 次就停，
 * 同话同时最多 3 个请求，重试之间退避。
 */
object PicacgImagePolicy {

    /** 同一话同时打出去的取图请求上限。12 张一起打既慢又容易触发限流。 */
    const val MAX_CONCURRENT_FETCHES = 3

    /** 队列里最多挂几个（在飞的 + 排队的）。网络卡死时不能无限堆协程。 */
    const val MAX_QUEUED_REQUESTS = 12

    /** 连续失败到这个数就停下，别无限重试烧流量；用户点「重试」会清零重来。 */
    const val MAX_CONSECUTIVE_FAILURES = 3

    /** 401/403 = 直链令牌过期，可以换新直链重放。其它状态码不换 URL（换了也一样）。 */
    fun isTokenExpired(status: Int): Boolean = status == 401 || status == 403

    /** 第 [attempt] 次重试等多久（从 1 开始）：300 / 600 / 1200 / 2400ms。 */
    fun retryDelayMs(attempt: Int): Long = 300L shl ((attempt - 1).coerceIn(0, 3))

    /** 连续失败到上限了吗。 */
    fun shouldGiveUp(consecutiveFailures: Int): Boolean = consecutiveFailures >= MAX_CONSECUTIVE_FAILURES
}

/**
 * 图片直链的 HTTP 状态异常。
 *
 * 单独一个类型是为了让上层能区分「令牌过期、值得换 URL 重试」和「服务器 500、重试也一样」。
 */
class PicacgImageHttpException(val status: Int, val url: String) : IOException("HTTP $status（图片直链 $url）")

/** 取到的一页图片：最终用的直链（刷新过的话是新 URL）+ 字节。 */
class PicacgImageBytes(val image: SourceImage, val bytes: ByteArray)

/**
 * 取一页的字节，令牌过期时刷新直链并**只重放一次**。
 *
 * @param refresh 回详情重新取这一页（拿不到返回 null）
 * @param fetch 用给定直链拉字节
 * @param sleep 退避用，测试里替换成空实现
 */
suspend fun fetchPageBytesWithTokenRefresh(
    initial: SourceImage,
    refresh: suspend () -> SourceImage?,
    fetch: suspend (SourceImage) -> ByteArray,
    sleep: suspend (Long) -> Unit = { delay(it) },
): PicacgImageBytes = try {
    PicacgImageBytes(initial, fetch(initial))
} catch (e: PicacgImageHttpException) {
    // 不是令牌问题：换 URL 也没用，直接往上抛
    if (!PicacgImagePolicy.isTokenExpired(e.status)) throw e
    val fresh = refresh() ?: throw e
    // 刷新成功后隔一下再重放，别在限流窗口里立刻撞第二下
    sleep(PicacgImagePolicy.retryDelayMs(1))
    PicacgImageBytes(fresh, fetch(fresh))
}
