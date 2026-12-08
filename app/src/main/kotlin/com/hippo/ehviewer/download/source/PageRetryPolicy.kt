package com.hippo.ehviewer.download.source

import java.io.IOException

/**
 * 取页时的 HTTP 状态异常。
 *
 * 原来 `DownloadTransfer` 只抛 `IOException("HTTP 401")`，上层没法把「令牌过期、换直链能救」
 * 和「500、换什么都没用」分开，只能整本重试。带上状态码之后，源自己判（picacg 复用它
 * `PicacgImagePolicy.isTokenExpired`，不在这里再写一份「只认 401/403」）。
 */
class DownloadHttpException(val status: Int, val url: String) : IOException("HTTP $status（取页 $url）")

/** 连续多少页失败才值得整本重拉页表。1-2 页失败按「这几页失败」结算，已下的留着下次续。 */
const val PLAN_REFRESH_MIN_FAILURES = 3

/**
 * 这次失败该不该整本重拉页表。
 *
 * @param failedPages 本轮失败的页数
 * @param attemptedPages 本轮尝试的页数
 */
fun shouldRefetchPlan(failedPages: Int, attemptedPages: Int): Boolean = when {
    failedPages <= 0 -> false
    // 连续多页失败：多半是整条链路的问题（gg.js 轮换、签名过期），整本重拉一次
    failedPages >= PLAN_REFRESH_MIN_FAILURES -> true
    // 一轮全挂（比如只有 1-2 页可下）也算
    failedPages >= attemptedPages -> true
    else -> false
}

/**
 * 一页失败后的处置：**直链过期且这一话还没刷新过**才换新直链重试一次。
 *
 * 不整本重试：一本 24 页下几分钟，令牌过期几乎必然发生，整本重拉页表的代价太大，
 * 而且新页表里的直链马上又会过期。
 *
 * @param alreadyRefreshed 这一话是否已经刷新过页表（同一话只刷一次，别每页都打一次详情）
 * @param refresh 回站点重取这一话的页表，返回是否成功
 * @param retry 用新直链重试一次，返回失败原因（null = 成功）
 */
suspend fun retryExpiredPage(
    failure: Throwable,
    alreadyRefreshed: Boolean,
    isExpired: (Throwable) -> Boolean,
    refresh: suspend () -> Boolean,
    retry: suspend () -> Throwable?,
): Boolean {
    if (alreadyRefreshed) return false
    if (!isExpired(failure)) return false
    if (!refresh()) return false
    return retry() == null
}
