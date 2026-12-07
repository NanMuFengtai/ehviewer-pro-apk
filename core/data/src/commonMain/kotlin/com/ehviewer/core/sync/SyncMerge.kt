package com.ehviewer.core.sync

import kotlinx.serialization.Serializable

/**
 * 某条记录被别的设备覆盖时的留档，给 UI 提示「另一台设备也改过这本」。
 *
 * 要 `@Serializable`：设置页要把它写进 DataStore 给用户看，序列化不了的话
 * 同步会在最后一步抛异常，整次同步报失败（数据其实已经合并好了）。
 */
@Serializable
data class SyncConflict(
    val entity: String,
    val key: String,
    /** 最终生效的那条 */
    val winner: SyncOp,
    /** 被盖掉的、来自另一台设备的旧值 */
    val loser: SyncOp,
)

data class MergeResult(
    /** 最终有效的记录（未被删除），key 是 [SyncOp.slot] */
    val live: Map<String, SyncOp>,
    /** 已删除、仍在墓碑保留期内的记录 */
    val tombstones: Map<String, SyncOp>,
    /** 已删除且超过保留期，可以从日志里清掉 */
    val expiredTombstones: Map<String, SyncOp>,
    /** 同一条记录被两台设备改过时，被覆盖的那几次 */
    val conflicts: List<SyncConflict>,
    /** 参与合并的 op 里最大的 seq，本机写新 op 时从它 +1 起步 */
    val maxSeq: Long,
    /** 去重后真正参与合并的 op 数 */
    val appliedOps: Int,
)

/**
 * 合并算法。**纯函数**：不碰 IO、不读时钟、不依赖全局 Json。
 *
 * 规则（两台设备各自算，结果必须一致）：
 * 1. 先按 `(实体, 主键, seq, dev)` 去重——网络重试会重发，重发不能变成「两次修改」。
 * 2. 同一条记录取 `(seq, dev)` 最大的那条；seq 相同就用 dev 字典序，纯粹为了确定性。
 * 3. 赢的是删除 → 墓碑；超过保留期进 [MergeResult.expiredTombstones]，可清理。
 * 4. 赢的是修改、且被盖掉的是**另一台设备**的不同内容 → 记一条冲突。
 */
object SyncMerge {
    /** 墓碑保留 90 天。 */
    const val TOMBSTONE_TTL_MS: Long = 90L * 24 * 3600 * 1000

    fun merge(
        ops: List<SyncOp>,
        now: Long,
        tombstoneTtlMs: Long = TOMBSTONE_TTL_MS,
    ): MergeResult {
        val deduped = dedupe(ops)
        val live = LinkedHashMap<String, SyncOp>()
        val tombstones = LinkedHashMap<String, SyncOp>()
        val expired = LinkedHashMap<String, SyncOp>()
        // key = "$slot|$loserDev"：同一设备对同一 slot 的重复写入只留一条
        val conflictsBySlotAndDev = LinkedHashMap<String, SyncConflict>()
        var maxSeq = 0L

        deduped.groupBy { it.slot }.forEach { (slot, group) ->
            val sorted = group.sortedWith(SyncOpOrder)
            val winner = sorted.last()
            if (winner.seq > maxSeq) maxSeq = winner.seq
            if (winner.isDelete) {
                if (now - winner.ts > tombstoneTtlMs) {
                    expired[slot] = winner
                } else {
                    tombstones[slot] = winner
                }
                return@forEach
            }
            live[slot] = winner
            sorted.dropLast(1).forEach { loser ->
                if (!loser.isDelete && loser.dev != winner.dev && loser.d != winner.d) {
                    // 同一台设备对同一个 slot 写过多次时只算一次分歧：内容一样，只是历史上被重推过
                    // （2026-12-06 那轮 seq 抖动在日志里堆了十几条重复 op，界面上就变成「17 个冲突」，
                    //  点了处理也只消掉其中一条）。按 (slot, loser.dev) 去重，留最新的那条。
                    conflictsBySlotAndDev["$slot|${loser.dev}"] =
                        SyncConflict(entity = winner.e, key = winner.k, winner = winner, loser = loser)
                }
            }
        }

        return MergeResult(
            live = live,
            tombstones = tombstones,
            expiredTombstones = expired,
            conflicts = conflictsBySlotAndDev.values.sortedWith(compareBy({ it.entity }, { it.key })),
            maxSeq = maxSeq,
            appliedOps = deduped.size,
        )
    }

    /**
     * 清墓碑：什么能删。
     *
     * 只按「超过保留期」删是危险的——有台设备离线半年，回来会把这本重新「复活」。
     * 所以还要求所有已知设备的 `lastSeq` 都大于这条墓碑的 seq（大家都见过它了）。
     *
     * @param deviceSeenSeq 设备 id → 该设备已知的最大 seq
     */
    fun purgeTombstones(
        ops: List<SyncOp>,
        now: Long,
        tombstoneTtlMs: Long = TOMBSTONE_TTL_MS,
        deviceSeenSeq: Map<String, Long> = emptyMap(),
    ): List<SyncOp> = ops.filter { op ->
        if (!op.isDelete) return@filter true
        val expired = now - op.ts > tombstoneTtlMs
        val everyDeviceSawIt = deviceSeenSeq.all { (_, seen) -> seen >= op.seq }
        !expired || !everyDeviceSawIt
    }

    /**
     * 去重：同一条记录被重复写进来（重试、断点重发）时只留一条。
     *
     * 同 `(slot, seq, dev)` 但载荷不同属于数据坏了，用编码后字典序最大的那条兜底——
     * 顺序固定，两台设备选出来的才是同一条。
     */
    private fun dedupe(ops: List<SyncOp>): List<SyncOp> = ops
        .groupBy { Triple(it.slot, it.seq, it.dev) }
        .map { (_, group) -> if (group.size == 1) group.first() else group.maxBy { SyncCodec.encode(it) } }
}
