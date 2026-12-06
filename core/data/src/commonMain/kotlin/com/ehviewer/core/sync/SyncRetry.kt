package com.ehviewer.core.sync

/**
 * 同步失败后的重试策略：纯函数，不碰网络也不睡觉，方便单测和复用。
 *
 * 规则：
 * - 限流（429）、服务端错误（5xx）、请求超时（408）值得重试；鉴权失败（401/403）、
 *   找不到（404）重试多少次都一样，直接抛给上层。
 * - 服务端给了 `Retry-After` 就按它等，但封顶 [Policy.retryAfterCapMs]，防止被要求等半小时。
 * - 没给就指数退避 `base << attempt`，封顶 [Policy.maxDelayMs]。
 * - 次数用完返回 null，调用方放弃并抛出原异常。
 */
object SyncRetry {
    data class Policy(
        /** 最多尝试几次（含第一次） */
        val maxAttempts: Int = 4,
        /** 指数退避的基数 */
        val baseDelayMs: Long = 1_000,
        /** 单次等待的上限，防止指数退避跑飞 */
        val maxDelayMs: Long = 30_000,
        /** 服务端 `Retry-After` 的上限 */
        val retryAfterCapMs: Long = 60_000,
    ) {
        init {
            require(maxAttempts >= 1) { "maxAttempts must be at least 1" }
            require(baseDelayMs > 0) { "baseDelayMs must be positive" }
            require(maxDelayMs >= baseDelayMs) { "maxDelayMs must not be below baseDelayMs" }
            require(retryAfterCapMs >= 0) { "retryAfterCapMs must not be negative" }
        }
    }

    /**
     * 第 [attempt] 次（从 0 起）失败后要不要继续、等多久。
     *
     * @param retryAfterMs 服务端建议的等待时间，没有就是 null
     * @return 等待毫秒数；null 表示没有次数了，调用方应该抛出失败原因
     */
    fun delayFor(
        attempt: Int,
        retryAfterMs: Long? = null,
        policy: Policy = Policy(),
    ): Long? {
        require(attempt >= 0) { "attempt must not be negative" }
        // maxAttempts=4 时，第 0/1/2 次失败还能等，第 3 次（最后一次尝试之后）放弃
        if (attempt >= policy.maxAttempts - 1) return null
        if (retryAfterMs != null && retryAfterMs > 0) {
            return retryAfterMs.coerceAtMost(policy.retryAfterCapMs)
        }
        val shift = attempt.coerceAtMost(20)
        return (policy.baseDelayMs shl shift).coerceAtMost(policy.maxDelayMs)
    }

    /** 这个 HTTP 状态码值不值得重试。 */
    fun isRetriableStatus(status: Int): Boolean =
        status == 408 || status == 429 || status in 500..599

    /**
     * 解析 `Retry-After`。只认秒数形式（HTTP 日期形式各家服务端几乎不用），
     * 解析不了就返回 null，让调用方退回指数退避。
     */
    fun parseRetryAfterMs(raw: String?, policy: Policy = Policy()): Long? {
        val seconds = raw?.trim()?.toLongOrNull() ?: return null
        if (seconds < 0) return null
        return (seconds * 1_000).coerceAtMost(policy.retryAfterCapMs)
    }
}
