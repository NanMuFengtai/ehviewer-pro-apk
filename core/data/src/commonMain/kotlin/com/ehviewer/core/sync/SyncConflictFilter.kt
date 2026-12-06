package com.ehviewer.core.sync

/**
 * 冲突的「已解决」过滤：用户处理过的冲突不再出现。
 *
 * 背景：合并是幂等的，同一个 slot 只要还有两条不同设备的 op，`SyncMerge` 每次都会
 * 报同一个冲突。用户选完「保留本地/保留远端」后，如果什么都不记，下次同步又会看到
 * 一模一样的提示，没完没了。
 *
 * 约定：
 * - 记住的是 `slot -> 赢家的 seq`。赢家 seq 没变，说明分歧还是那一份，不再提示；
 * - 赢家 seq 变了，说明远端又有新修改，算新冲突，重新出现；
 * - slot 删了/重建了，记录自然失效（seq 对不上）。
 *
 * 不采用「写别人设备日志」来消冲突：那会破坏「每台设备只写自己文件」的约定。
 */
object SyncConflictFilter {
    /** 冲突的唯一标识：实体 + 主键，和 [SyncOp.slot] 同一套拼法。 */
    fun slotOf(conflict: SyncConflict): String = "${conflict.entity}|${conflict.key}"

    /**
     * @param conflicts 本次合并产生的冲突
     * @param resolved slot -> 已处理时的赢家 seq
     * @return 还需要用户处理的冲突
     */
    fun pending(conflicts: List<SyncConflict>, resolved: Map<String, Long>): List<SyncConflict> {
        if (resolved.isEmpty()) return conflicts
        return conflicts.filter { conflict ->
            resolved[slotOf(conflict)] != conflict.winner.seq
        }
    }

    /** 已处理的条数（同一 slot 只算一次）。 */
    fun resolvedCount(conflicts: List<SyncConflict>, resolved: Map<String, Long>): Int {
        if (resolved.isEmpty()) return 0
        return conflicts.count { resolved[slotOf(it)] == it.winner.seq }
    }

    /** 用户处理了一条冲突后，把新的已解决记录并进去（同一 slot 覆盖旧值）。 */
    fun markResolved(resolved: Map<String, Long>, conflict: SyncConflict): Map<String, Long> = resolved + (slotOf(conflict) to conflict.winner.seq)

    /**
     * 清理已经不可能再出现的记录：只保留当前冲突集里还存在的 slot。
     * 防记录无限增长（同步过多少本，就可能有过多少条冲突记录）。
     */
    fun prune(resolved: Map<String, Long>, conflicts: List<SyncConflict>): Map<String, Long> {
        if (resolved.isEmpty()) return resolved
        val alive = conflicts.mapTo(mutableSetOf()) { slotOf(it) }
        return resolved.filterKeys { it in alive }
    }
}
