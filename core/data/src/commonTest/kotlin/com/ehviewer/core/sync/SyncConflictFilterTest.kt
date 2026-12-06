package com.ehviewer.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SyncConflictFilterTest {
    private fun conflict(key: String, winnerSeq: Long, dev: String = "devB") = SyncConflict(
        entity = "gallery",
        key = key,
        winner = SyncOp(seq = winnerSeq, dev = dev, ts = 1, e = "gallery", k = key, op = SyncOpType.SET),
        loser = SyncOp(seq = winnerSeq - 1, dev = "devA", ts = 0, e = "gallery", k = key, op = SyncOpType.SET),
    )

    @Test
    fun `没有已解决记录时全部待处理`() {
        val conflicts = listOf(conflict("eh:1", 10), conflict("eh:2", 20))
        assertEquals(2, SyncConflictFilter.pending(conflicts, emptyMap()).size)
        assertEquals(0, SyncConflictFilter.resolvedCount(conflicts, emptyMap()))
    }

    @Test
    fun `已解决的隐藏`() {
        val c = conflict("eh:1", 10)
        val resolved = SyncConflictFilter.markResolved(emptyMap(), c)
        assertTrue(SyncConflictFilter.pending(listOf(c), resolved).isEmpty())
        assertEquals(1, SyncConflictFilter.resolvedCount(listOf(c), resolved))
    }

    @Test
    fun `赢家 seq 变了冲突重新出现`() {
        val old = conflict("eh:1", 10)
        val resolved = SyncConflictFilter.markResolved(emptyMap(), old)
        // 远端又改了，赢家变成 seq 30
        val fresh = conflict("eh:1", 30)
        val pending = SyncConflictFilter.pending(listOf(fresh), resolved)
        assertEquals(1, pending.size)
        assertEquals(30L, pending.first().winner.seq)
        assertEquals(0, SyncConflictFilter.resolvedCount(listOf(fresh), resolved))
    }

    @Test
    fun `不同 slot 互不影响`() {
        val resolved = SyncConflictFilter.markResolved(emptyMap(), conflict("eh:1", 10))
        val other = conflict("eh:2", 10)
        assertEquals(1, SyncConflictFilter.pending(listOf(other), resolved).size)
    }

    @Test
    fun `markResolved 同一 slot 覆盖旧值`() {
        var resolved = SyncConflictFilter.markResolved(emptyMap(), conflict("eh:1", 10))
        resolved = SyncConflictFilter.markResolved(resolved, conflict("eh:1", 30))
        assertEquals(1, resolved.size)
        assertEquals(30L, resolved["gallery|eh:1"])
    }

    @Test
    fun `prune 清掉已经不在冲突集里的记录`() {
        var resolved = SyncConflictFilter.markResolved(emptyMap(), conflict("eh:1", 10))
        resolved = SyncConflictFilter.markResolved(resolved, conflict("eh:2", 10))
        assertEquals(2, resolved.size)

        val pruned = SyncConflictFilter.prune(resolved, listOf(conflict("eh:1", 10)))
        assertEquals(setOf("gallery|eh:1"), pruned.keys)
    }

    @Test
    fun `slotOf 和 SyncOp slot 一致`() {
        val c = conflict("eh:9", 5)
        assertEquals(c.winner.slot, SyncConflictFilter.slotOf(c))
    }
}
