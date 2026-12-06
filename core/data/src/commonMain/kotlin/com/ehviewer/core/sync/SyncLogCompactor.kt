package com.ehviewer.core.sync

/**
 * 日志压实的各种阈值。默认值就是 `docs/DATA-LAYER-PLAN.md` §2.9 定下的那套。
 */
data class CompactLimits(
    /** 按全局 seq 保留最近 N 条，留作诊断/回溯 */
    val recentKeep: Int = 200,
    /** 每个 slot 保留 seq 最大的几条；1 条就够定胜负 */
    val perSlotKeep: Int = 1,
    /** 压完不能比这个更少，否则整个跳过（防抖动） */
    val minTotal: Int = 200,
    /** 超过这么多条才考虑压实 */
    val triggerOps: Int = 2000,
    /** 或者超过这么多字节 */
    val triggerBytes: Long = 4L * 1024 * 1024,
    /** 距上次压实至少这么多毫秒 */
    val minIntervalMs: Long = 7L * 24 * 3600 * 1000,
)

data class CompactOutcome(
    val ops: List<SyncOp>,
    val beforeOps: Int,
    val afterOps: Int,
)

/**
 * 本机 op 日志的压实：**纯函数**，不碰 IO、不读时钟。
 *
 * 规则（§2.9）：
 * 1. 按 slot 分组，每组留 `(seq, dev)` 最大的 `perSlotKeep` 条——合并只看这个最大值，
 *    所以删掉更早的记录**不改变任何 slot 的赢家**；
 * 2. 再并上全局最近的 `recentKeep` 条（留作排障回溯）；
 * 3. 两个集合取并集、按 `(seq, dev)` 排序；条数低于 `minTotal` 就原样返回，别把日志折腾得只剩一点点。
 *
 * 只处理本机日志。别人的设备文件一个字都不动（§2.2：一台设备一个文件，谁写的谁管）。
 */
object SyncLogCompactor {
    /** 该不该压实。条数/字节超阈值，并且离上次压实够久。 */
    fun shouldCompact(
        ops: Int,
        bytes: Long,
        lastCompactAt: Long,
        now: Long,
        limits: CompactLimits = CompactLimits(),
    ): Boolean {
        val overThreshold = ops > limits.triggerOps || bytes > limits.triggerBytes
        val cooldownOver = lastCompactAt <= 0L || now - lastCompactAt > limits.minIntervalMs
        return overThreshold && cooldownOver
    }

    fun compact(ops: List<SyncOp>, limits: CompactLimits = CompactLimits()): List<SyncOp> {
        if (ops.size <= limits.minTotal) return ops

        val perSlotKeep = limits.perSlotKeep.coerceAtLeast(1)
        val slotWinners = ops.groupBy { it.slot }
            .values
            .flatMap { group -> group.sortedWith(SyncOpOrder).takeLast(perSlotKeep) }

        val recent = ops.sortedWith(SyncOpOrder).takeLast(limits.recentKeep.coerceAtLeast(0))

        val merged = (slotWinners + recent)
            .distinctBy { Triple(it.slot, it.seq, it.dev) }
            .sortedWith(SyncOpOrder)

        return if (merged.size < limits.minTotal) ops else merged
    }

    /**
     * 压实前后的「每个 slot 的赢家」必须一模一样。
     *
     * 不满足就整份回滚——这条是安全闸，比省空间重要。slot 集合也不许变：
     * 每个 slot 的最大值必然被保留，少一个就说明规则写错了。
     */
    fun winnersPreserved(before: List<SyncOp>, after: List<SyncOp>): Boolean {
        val beforeWinners = before.groupBy { it.slot }.mapValues { (_, g) -> g.maxWith(SyncOpOrder) }
        val afterWinners = after.groupBy { it.slot }.mapValues { (_, g) -> g.maxWith(SyncOpOrder) }
        if (beforeWinners.keys != afterWinners.keys) return false
        return beforeWinners.all { (slot, winner) ->
            val kept = afterWinners[slot] ?: return false
            kept.seq == winner.seq && kept.dev == winner.dev
        }
    }
}
