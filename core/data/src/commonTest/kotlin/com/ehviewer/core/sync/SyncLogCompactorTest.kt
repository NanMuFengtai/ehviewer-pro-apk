package com.ehviewer.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SyncLogCompactorTest {
    private val now = 1_000L * 24 * 3600 * 1000

    private fun op(
        seq: Long,
        slot: String,
        dev: String = "devA",
        type: String = SyncOpType.SET,
        title: String? = null,
    ) = SyncOp(
        seq = seq,
        dev = dev,
        ts = now,
        e = slot.substringBefore('|'),
        k = slot.substringAfter('|'),
        op = type,
        d = title?.let {
            kotlinx.serialization.json.buildJsonObject {
                this.put("title", kotlinx.serialization.json.JsonPrimitive(it))
            }
        },
    )

    private fun gallerySlot(gid: Long) = "gallery|eh:$gid"

    /** 造「同一本被反复写」的日志：每条 op 一个 slot，或者每 slot 多次写。 */
    private fun churn(slots: Int, perSlot: Int, startSeq: Long = 1_000): List<SyncOp> =
        (0 until slots).flatMap { i ->
            (0 until perSlot).map { j ->
                op(startSeq + i * perSlot + j, gallerySlot(900_000L + i), title = "v$j")
            }
        }

    @Test
    fun `压实前后每个 slot 的赢家不变`() {
        val ops = churn(slots = 40, perSlot = 60) // 2400 条
        val compacted = SyncLogCompactor.compact(ops)

        assertTrue(compacted.size < ops.size)
        assertTrue(SyncLogCompactor.winnersPreserved(ops, compacted))
    }

    @Test
    fun `随机日志压实后赢家也不变`() {
        val random = kotlin.random.Random(20261207)
        val ops = (0 until 3_000).map { index ->
            op(
                seq = random.nextLong(1, 5_000),
                slot = gallerySlot(random.nextLong(1, 200)),
                dev = listOf("devA", "devB", "devC")[random.nextInt(3)],
                title = "v${index % 7}",
            )
        }
        val compacted = SyncLogCompactor.compact(ops)
        assertTrue(SyncLogCompactor.winnersPreserved(ops, compacted))
    }

    @Test
    fun `墓碑仍然是它那个 slot 的最后一条 清理规则不受影响`() {
        val tombstoneSlot = gallerySlot(1)
        val ops = churn(slots = 30, perSlot = 70) + listOf(
            op(9_000, tombstoneSlot, title = "旧内容"),
            op(9_001, tombstoneSlot, type = SyncOpType.DEL),
        )
        val compacted = SyncLogCompactor.compact(ops)

        val kept = compacted.filter { it.slot == tombstoneSlot }.sortedWith(SyncOpOrder)
        // recentKeep 会把该 slot 最近两条都留下，但**最后一条**必须是墓碑，它才是赢家
        assertTrue(kept.isNotEmpty())
        assertTrue(kept.last().isDelete)
        assertEquals(9_001L, kept.last().seq)
        assertTrue(SyncLogCompactor.winnersPreserved(ops, compacted))

        // 墓碑清理仍是「过期 + 大家都见过」双条件，压实不加速删墓碑
        val deviceSeen = mapOf("devA" to 10_000L, "devB" to 10_000L)
        val oldTombstone = op(9_001, tombstoneSlot, type = SyncOpType.DEL).copy(ts = 0)
        assertEquals(
            1,
            SyncMerge.purgeTombstones(listOf(oldTombstone), now, deviceSeenSeq = mapOf("devA" to 1L)).size,
            "还有设备没见过，就不能清",
        )
        assertEquals(
            0,
            SyncMerge.purgeTombstones(listOf(oldTombstone), now, deviceSeenSeq = deviceSeen).size,
            "过期且大家都见过，才清",
        )
    }

    @Test
    fun `低于 minTotal 时原样返回 不抖动`() {
        val ops = churn(slots = 15, perSlot = 10) // 150 条，小于 200
        assertEquals(ops, SyncLogCompactor.compact(ops))
    }

    @Test
    fun `最近 recentKeep 条一定在结果里`() {
        val ops = churn(slots = 40, perSlot = 60)
        val limits = CompactLimits(recentKeep = 200)
        val compacted = SyncLogCompactor.compact(ops, limits)
        val newest = ops.sortedWith(SyncOpOrder).takeLast(limits.recentKeep)
        val keptKeys = compacted.map { Triple(it.slot, it.seq, it.dev) }.toSet()
        assertTrue(newest.all { Triple(it.slot, it.seq, it.dev) in keptKeys })
    }

    @Test
    fun `压实前后收口结果一致 处理过的冲突不重现`() {
        val conflictSlot = gallerySlot(9_001)
        val ops = churn(slots = 30, perSlot = 70) + listOf(
            op(20_000, conflictSlot, dev = "devA", title = "本机改的"),
            op(20_001, conflictSlot, dev = "devB", title = "另一台改的"),
        )
        val before = SyncMerge.merge(ops, now)
        val conflict = before.conflicts.single()
        val resolved = SyncConflictFilter.markResolved(emptyMap(), conflict, conflict.winner.seq)
        assertTrue(SyncConflictFilter.pending(before.conflicts, resolved).isEmpty())

        val compacted = SyncLogCompactor.compact(ops)
        val after = SyncMerge.merge(compacted, now)
        assertEquals(1, after.conflicts.size)
        assertEquals(conflict.winner.seq, after.conflicts.single().winner.seq)
        assertTrue(SyncConflictFilter.pending(after.conflicts, resolved).isEmpty())
    }

    @Test
    fun `校验能发现赢家被改 供回滚判断`() {
        val ops = churn(slots = 20, perSlot = 60)
        val compacted = SyncLogCompactor.compact(ops)
        assertTrue(SyncLogCompactor.winnersPreserved(ops, compacted))

        // 抽掉某个 slot 的赢家：校验必须报 false，调用方据此整份回滚
        val victim = compacted.last()
        val broken = compacted.filterNot { it.slot == victim.slot }
        assertTrue(!SyncLogCompactor.winnersPreserved(ops, broken))
    }

    @Test
    fun `触发条件 条数或字节超阈值 且冷却期已过`() {
        val limits = CompactLimits()
        assertTrue(SyncLogCompactor.shouldCompact(2_001, 0, 0, now, limits))
        assertTrue(SyncLogCompactor.shouldCompact(0, 5L * 1024 * 1024, 0, now, limits))
        assertTrue(!SyncLogCompactor.shouldCompact(2_001, 0, now - 1000, now, limits), "刚压实过，冷却中")
        assertTrue(SyncLogCompactor.shouldCompact(2_001, 0, now - 8L * 24 * 3600 * 1000, now, limits))
        assertTrue(!SyncLogCompactor.shouldCompact(1_999, 1024, 0, now, limits), "没到阈值")
    }
}
