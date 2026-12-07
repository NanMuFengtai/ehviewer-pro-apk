package com.ehviewer.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class SyncConflictFilterTest {
    private fun op(
        seq: Long,
        dev: String,
        key: String = "eh:900001",
        value: String = "v",
        type: String = SyncOpType.SET,
    ) = SyncOp(
        seq = seq,
        dev = dev,
        ts = seq,
        e = "gallery",
        k = key,
        op = type,
        d = if (type == SyncOpType.DEL) null else buildJsonObject { put("title", value) },
    )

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
        val resolved = SyncConflictFilter.markResolved(emptyMap(), c, 10)
        assertTrue(SyncConflictFilter.pending(listOf(c), resolved).isEmpty())
        assertEquals(1, SyncConflictFilter.resolvedCount(listOf(c), resolved))
    }

    @Test
    fun `赢家 seq 变了冲突重新出现`() {
        val old = conflict("eh:1", 10)
        val resolved = SyncConflictFilter.markResolved(emptyMap(), old, 10)
        // 远端又改了，赢家变成 seq 30
        val fresh = conflict("eh:1", 30)
        val pending = SyncConflictFilter.pending(listOf(fresh), resolved)
        assertEquals(1, pending.size)
        assertEquals(30L, pending.first().winner.seq)
        assertEquals(0, SyncConflictFilter.resolvedCount(listOf(fresh), resolved))
    }

    @Test
    fun `不同 slot 互不影响`() {
        val resolved = SyncConflictFilter.markResolved(emptyMap(), conflict("eh:1", 10), 10)
        val other = conflict("eh:2", 10)
        assertEquals(1, SyncConflictFilter.pending(listOf(other), resolved).size)
    }

    @Test
    fun `markResolved 同一 slot 覆盖旧值`() {
        var resolved = SyncConflictFilter.markResolved(emptyMap(), conflict("eh:1", 10), 10)
        resolved = SyncConflictFilter.markResolved(resolved, conflict("eh:1", 30), 30)
        assertEquals(1, resolved.size)
        assertEquals(30L, resolved["gallery|eh:1"])
    }

    @Test
    fun `prune 清掉已经不在冲突集里的记录`() {
        var resolved = SyncConflictFilter.markResolved(emptyMap(), conflict("eh:1", 10), 10)
        resolved = SyncConflictFilter.markResolved(resolved, conflict("eh:2", 10), 10)
        assertEquals(2, resolved.size)

        val pruned = SyncConflictFilter.prune(resolved, listOf(conflict("eh:1", 10)))
        assertEquals(setOf("gallery|eh:1"), pruned.keys)
    }

    @Test
    fun `slotOf 和 SyncOp slot 一致`() {
        val c = conflict("eh:9", 5)
        assertEquals(c.winner.slot, SyncConflictFilter.slotOf(c))
    }

    @Test
    fun `slotOf 与 snapshot 的 key 同一套拼法`() {
        // snapshot 用 syncSlot(entity, site, gid) 做 key，冲突用 slotOf 查它，两者必须一致
        val c = conflict("eh:900001", 10)
        assertEquals(syncSlot("gallery", "eh", 900001), SyncConflictFilter.slotOf(c))
    }

    @Test
    fun `localValueOf 按槽位取值 拿 conflict key 取不到`() {
        val c = conflict("eh:900001", 10)
        val value = mapOf("title" to "本地标题")
        val snapshot = mapOf(SyncConflictFilter.slotOf(c) to value)

        assertEquals(value, SyncConflictFilter.localValueOf(snapshot, c))
        // 用 conflict.key 直接查会拿到 null（当成「本地已删」→ 推 del），这正是修掉的 bug
        assertEquals(null, snapshot[c.key])
        // 本地确实没有这条时返回 null
        assertEquals(null, SyncConflictFilter.localValueOf(emptyMap(), c))
    }

    // ---- 收口 seq 的语义：处理完再同步不重现（2026-12-06 修的 bug） ----
    @Test
    fun `本地赢 处理后推的新 op 收口 再同步不重现`() {
        val local = op(seq = 10, dev = "devA", value = "local")
        val remote = op(seq = 9, dev = "devB", value = "remote")
        val before = SyncMerge.merge(listOf(local, remote), now = 1_000)
        val c = before.conflicts.single()
        assertEquals("devA", c.winner.dev)

        // 用户点「保留本地」：本地当前值打成 maxSeq + 1 的新 op 推上去
        val pushed = op(seq = before.maxSeq + 1, dev = "devA", value = "local")
        val resolved = SyncConflictFilter.markResolved(emptyMap(), c, pushed.seq)

        // 下次同步：新 op 已经在日志里，赢家换成它
        val after = SyncMerge.merge(listOf(local, remote, pushed), now = 2_000)
        assertEquals(pushed.seq, after.conflicts.single().winner.seq)
        assertTrue(SyncConflictFilter.pending(after.conflicts, resolved).isEmpty())
        assertEquals(1, SyncConflictFilter.resolvedCount(after.conflicts, resolved))
    }

    @Test
    fun `本地赢 用处理时的旧 seq 收口会重现（回归钉死）`() {
        val local = op(seq = 10, dev = "devA", value = "local")
        val remote = op(seq = 9, dev = "devB", value = "remote")
        val c = SyncMerge.merge(listOf(local, remote), now = 1_000).conflicts.single()

        val pushed = op(seq = 11, dev = "devA", value = "local")
        val stale = SyncConflictFilter.markResolved(emptyMap(), c, c.winner.seq)

        val after = SyncMerge.merge(listOf(local, remote, pushed), now = 2_000)
        assertEquals(1, SyncConflictFilter.pending(after.conflicts, stale).size)
    }

    @Test
    fun `远端赢 处理后推的新 op 收口 再同步不重现`() {
        val local = op(seq = 9, dev = "devA", value = "local")
        val remote = op(seq = 10, dev = "devB", value = "remote")
        val before = SyncMerge.merge(listOf(local, remote), now = 1_000)
        val c = before.conflicts.single()
        assertEquals("devB", c.winner.dev)

        // 「保留本地」不是保留赢家：本地值打成新 op 推上去，赢家换成本机
        val pushed = op(seq = before.maxSeq + 1, dev = "devA", value = "local")
        val resolved = SyncConflictFilter.markResolved(emptyMap(), c, pushed.seq)

        val after = SyncMerge.merge(listOf(local, remote, pushed), now = 2_000)
        assertEquals("devA", after.conflicts.single().winner.dev)
        assertTrue(SyncConflictFilter.pending(after.conflicts, resolved).isEmpty())
    }

    @Test
    fun `保留远端 不推 op 用赢家 seq 收口 再同步不重现`() {
        val local = op(seq = 9, dev = "devA", value = "local")
        val remote = op(seq = 10, dev = "devB", value = "remote")
        val c = SyncMerge.merge(listOf(local, remote), now = 1_000).conflicts.single()

        // keepRemote 只把远端值写回本地库，不追加 op，赢家 seq 不变
        val resolved = SyncConflictFilter.markResolved(emptyMap(), c, c.winner.seq)

        val after = SyncMerge.merge(listOf(local, remote), now = 2_000)
        assertEquals(c.winner.seq, after.conflicts.single().winner.seq)
        assertTrue(SyncConflictFilter.pending(after.conflicts, resolved).isEmpty())
    }

    @Test
    fun `收口之后赢家真的又变了 冲突要重新出现`() {
        val local = op(seq = 9, dev = "devA", value = "local")
        val remote = op(seq = 10, dev = "devB", value = "remote")
        val before = SyncMerge.merge(listOf(local, remote), now = 1_000)
        val c = before.conflicts.single()

        val pushed = op(seq = before.maxSeq + 1, dev = "devA", value = "local")
        val resolved = SyncConflictFilter.markResolved(emptyMap(), c, pushed.seq)

        // 另一台设备在收口之后又推了一条更新的修改
        val newer = op(seq = pushed.seq + 1, dev = "devB", value = "remote-2")
        val after = SyncMerge.merge(listOf(local, remote, pushed, newer), now = 3_000)
        // 同一个 slot 每个被盖住的异设备 op 各记一条，赢家 seq 一定都是新的那条
        assertTrue(after.conflicts.all { it.winner.seq == newer.seq })
        assertEquals(1, SyncConflictFilter.pending(after.conflicts, resolved).map { it.key }.distinct().size)
    }

    // ---- 质检那台的数据（2026-12-07）：槽位和 seq 完全一样，pending 必须为空 ----

    @Test
    fun `记录与赢家槽位seq完全相同时 pending 必须为空`() {
        // 现场数据：resolved = {"gallery|eh:4382956":100}，冲突 winner = devB@100
        val winner = op(seq = 100, dev = "devB", key = "eh:4382956", value = "devB 的版本")
        val loser = op(seq = 99, dev = "devA", key = "eh:4382956", value = "本机旧版本")
        val conflicts = SyncMerge.merge(listOf(winner, loser), now = 1_000).conflicts
        val resolved = mapOf("gallery|eh:4382956" to 100L)

        assertTrue(SyncConflictFilter.pending(conflicts, resolved).isEmpty())
        assertEquals(1, SyncConflictFilter.resolvedCount(conflicts, resolved))
        // 拼法必须和 snapshot 的 key 一致，否则查不到就被当成没处理过
        assertEquals("gallery|eh:4382956", SyncConflictFilter.slotOf(conflicts.single()))
    }

    // ---- 收口记录对齐：处理完之后本机又写了一版（seq 从 N 到 N+1） ----

    @Test
    fun `reanchor 本机赢家 seq 前进后仍算已处理`() {
        val c = conflict("eh:4382956", 101, dev = "devA")
        val resolved = mapOf("gallery|eh:4382956" to 100L)
        val anchored = SyncConflictFilter.reanchor(resolved, listOf(c), "devA")

        assertEquals(101L, anchored["gallery|eh:4382956"])
        assertTrue(SyncConflictFilter.pending(listOf(c), anchored).isEmpty())
    }

    @Test
    fun `reanchor 远端赢家时不动记录 冲突照旧提示`() {
        val c = conflict("eh:4382956", 120, dev = "devB")
        val resolved = mapOf("gallery|eh:4382956" to 100L)
        val anchored = SyncConflictFilter.reanchor(resolved, listOf(c), "devA")

        assertEquals(resolved, anchored)
        assertEquals(1, SyncConflictFilter.pending(listOf(c), anchored).size)
    }

    @Test
    fun `reanchor 不碰没记过的 slot`() {
        val c = conflict("eh:4382956", 101, dev = "devA")
        assertTrue(SyncConflictFilter.reanchor(emptyMap(), listOf(c), "devA").isEmpty())
        assertEquals(1, SyncConflictFilter.pending(listOf(c), emptyMap()).size)
    }

    @Test
    fun `reanchor 没有设备 id 时原样返回`() {
        val c = conflict("eh:4382956", 101, dev = "devA")
        val resolved = mapOf("gallery|eh:4382956" to 100L)
        assertEquals(resolved, SyncConflictFilter.reanchor(resolved, listOf(c), null))
        assertEquals(resolved, SyncConflictFilter.reanchor(resolved, listOf(c), ""))
    }
}
