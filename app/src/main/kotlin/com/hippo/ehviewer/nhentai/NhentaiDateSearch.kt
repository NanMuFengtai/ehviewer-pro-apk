package com.hippo.ehviewer.nhentai

import com.hippo.ehviewer.util.AppLog
import kotlin.math.abs
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * N 站按时间段搜索的 id 换算。
 *
 * nhentai 的搜索接口没有日期参数，列表结果里也不带上传时间（只有详情接口有）。
 * 但 gallery id 跟上传时间基本是单调对应的（实测约 250 个 id 一天），所以：
 *
 * 1. 拿「最新一本」的 id 和上传时间当基准；
 * 2. 按斜率估出目标时间对应的 id，再查一次详情看实际日期偏了多少，回推修正，
 *    迭代几次就能收敛到半天以内（每次一两个请求）；
 * 3. 搜索时按时间倒序翻页，只保留 id 落在区间里的条目，翻到下界就停。
 *
 * 这样不用逐条查详情，也不用手动翻几百页。
 */
object NhentaiDateIndex {
    private const val TAG = "NhentaiDateIndex"

    /** id 增长速度，实测 2026 年约 250 个/天；偏了会靠迭代修正。 */
    private const val IDS_PER_DAY = 250.0
    private const val SECONDS_PER_DAY = 86_400.0

    private val mutex = Mutex()

    @Volatile
    private var anchorId = 0L

    @Volatile
    private var anchorDate = 0L

    /** 拿最新一本当基准；失败就沿用上次的。 */
    private suspend fun ensureAnchor() {
        if (anchorId != 0L) return
        mutex.withLock {
            if (anchorId != 0L) return
            runCatching {
                val first = NhentaiApi.list(1).result.firstOrNull() ?: return@runCatching
                val detail = NhentaiApi.detail(first.id)
                if (detail.upload_date > 0) {
                    anchorId = first.id
                    anchorDate = detail.upload_date
                    AppLog.i(TAG, "基准：id=$anchorId 时间=$anchorDate")
                }
            }.onFailure { AppLog.w(TAG, "取基准失败", it) }
        }
    }

    private suspend fun dateOf(id: Long): Long? = runCatching {
        NhentaiApi.detail(id).upload_date.takeIf { it > 0 }
    }.getOrNull()

    /** 某个时间点对应的 id，误差在半天以内。 */
    suspend fun idAt(timestamp: Long): Long {
        ensureAnchor()
        if (anchorId == 0L) return 0L
        val slope = IDS_PER_DAY / SECONDS_PER_DAY
        var guess = anchorId + ((timestamp - anchorDate) * slope).toLong()
        if (guess < 1) guess = 1
        var attempts = 0
        while (attempts < 5) {
            attempts++
            val actual = dateOf(guess)
            if (actual == null) {
                // 这个 id 已经被删了，往新一点的方向挪一天再试
                guess += IDS_PER_DAY.toLong()
                continue
            }
            val driftDays = (actual - timestamp) / SECONDS_PER_DAY
            if (abs(driftDays) <= 0.5) break
            // 实际日期比目标晚，说明估的 id 太大，往回调；反之往新调
            guess -= (driftDays * IDS_PER_DAY).toLong()
        }
        AppLog.i(TAG, "时间 $timestamp → id $guess（探测 $attempts 次）")
        return guess.coerceAtLeast(1)
    }

    /**
     * 时间段 → id 区间，两头各放宽一天。
     *
     * 放宽是为了不漏：即使换算偏了半天，边界的本子也不会被切掉。
     */
    suspend fun idRangeOf(fromSeconds: Long, toSeconds: Long): LongRange {
        val lower = idAt(fromSeconds) - IDS_PER_DAY.toLong()
        val upper = idAt(toSeconds) + IDS_PER_DAY.toLong()
        return lower.coerceAtLeast(1)..upper.coerceAtLeast(1)
    }
}
