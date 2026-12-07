package com.ehviewer.core.sync

/**
 * 冲突的「已解决」过滤：用户处理过的冲突不再出现。
 *
 * 背景：合并是幂等的，同一个 slot 只要还有两条不同设备的 op，`SyncMerge` 每次都会
 * 报同一个冲突。用户选完「保留本地/保留远端」后，如果什么都不记，下次同步又会看到
 * 一模一样的提示，没完没了。
 *
 * 约定：
 * - 记住的是 `slot -> 收口时的 seq`。一场分歧被处理掉之后，只要那个位置的 seq
 *   还是处理时算出来的那个，就不该再提示用户；
 * - seq 又变了，说明有新的写入（远端改了，或本地又推了新版本），算新冲突，重新出现；
 * - slot 删了/重建了，记录自然失效（seq 对不上）。
 *
 * **收口的 seq 必须是「处理动作结束后，这个 slot 在合并里的赢家 seq」**，
 * 不是「用户点处理时看到的那个 seq」。两者在 `keepLocal` 下一定不同：
 * 它会把本地值打成一条 `maxSeq + 1` 的新 op 推上去，下次同步的赢家就是这条新 op。
 * 记旧 seq 的话，下次同步赢家从 N 变成 N+1，冲突原样再来一遍（做过一次，用户会骂）。
 *
 * 不采用「写别人设备日志」来消冲突：那会破坏「每台设备只写自己文件」的约定。
 */
object SyncConflictFilter {
    /** 冲突的唯一标识：实体 + 主键，和 [SyncOp.slot] 同一套拼法。 */
    fun slotOf(conflict: SyncConflict): String = "${conflict.entity}|${conflict.key}"

    /**
     * @param conflicts 本次合并产生的冲突
     * @param resolved slot -> 收口时的赢家 seq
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

    /**
     * 从 snapshot 里取这条冲突的本地当前值。
     *
     * 只能用 [slotOf] 当 key：`SyncSource.snapshot` 返回的 map 是**槽位**做 key
     * （`gallery|eh:900001`），不是 `conflict.key`（`eh:900001`）。2026-12-06 的
     * 「保留本地」就把 `conflict.key` 拿去查，查不到当成本地已删，推了一条 del，
     * 差点把用户的书从所有设备上删掉。
     *
     * @return 本地值；本地确实没有这条（已删除）时返回 null
     */
    fun localValueOf(
        snapshot: Map<String, Map<String, Any?>>,
        conflict: SyncConflict,
    ): Map<String, Any?>? = snapshot[slotOf(conflict)]

    /**
     * 把收口记录重新对齐到「本机自己写下的赢家」。
     *
     * 场景：用户处理完冲突（记下 seq N），但那条 op 要到下一次同步才推上去，推上去之后
     * 它成了赢家（seq 就是 N，正常对得上）。真正会漂的是下面这种：处理完之后又产生了
     * 新的本机写入（同一 slot 的 seq 变成 N+1），赢家仍是本机，但收口记录还是 N，
     * `pending` 就把这条又当成新分歧了——用户看到的是「刚处理完又冒出来」。
     *
     * 判据收紧到「赢家必须是本机这条 op」：远端设备写了更新的值，赢家就不是本机，
     * 这时不动记录，冲突照旧要提示。方向也不限制（本机赢家 seq 小于记录值同样对齐）：
     * 本机赢家说明这个位置最终是用户自己选的那份。
     *
     * @param deviceId 本机设备 id
     * @return 对齐后的收口记录（只动已经记过、且赢家是本机的 slot）
     */
    fun reanchor(
        resolved: Map<String, Long>,
        conflicts: List<SyncConflict>,
        deviceId: String?,
    ): Map<String, Long> {
        if (resolved.isEmpty() || deviceId.isNullOrEmpty()) return resolved
        var updated = resolved
        conflicts.forEach { conflict ->
            val slot = slotOf(conflict)
            val recorded = updated[slot] ?: return@forEach
            if (conflict.winner.dev == deviceId && recorded != conflict.winner.seq) {
                updated = updated + (slot to conflict.winner.seq)
            }
        }
        return updated
    }

    /**
     * 用户处理了一条冲突后，把新的已解决记录并进去（同一 slot 覆盖旧值）。
     *
     * @param seq 处理动作**结束后**该 slot 在合并里的赢家 seq。`keepLocal` 推了新 op
     *   就传新 op 的 seq；保留远端（或者本地本来就是赢家、不重推）就传当前赢家的 seq。
     *   故意不给默认值：默认成「当前赢家」正是上一版的 bug，让调用点必须显式想一次。
     */
    fun markResolved(resolved: Map<String, Long>, conflict: SyncConflict, seq: Long): Map<String, Long> = resolved + (slotOf(conflict) to seq)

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
