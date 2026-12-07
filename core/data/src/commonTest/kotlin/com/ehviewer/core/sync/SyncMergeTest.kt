package com.ehviewer.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 合并算法的行为约定。
 *
 * 这里的每一条都是「两台设备各跑一遍必须得出同一个结果」的场景，
 * 所以断言只看最终状态，不看哪台设备先跑。
 */
class SyncMergeTest {
    private val day = 24L * 3600 * 1000
    private val now = 1_000L * day

    private fun op(
        seq: Long,
        dev: String = "devA",
        key: String = gallerySyncKey("eh", 100),
        entity: String = SyncEntity.GALLERY,
        op: String = SyncOpType.SET,
        ts: Long = now,
        title: String? = null,
        note: String? = null,
    ) = SyncOp(
        seq = seq,
        dev = dev,
        ts = ts,
        e = entity,
        k = key,
        op = op,
        d = buildJsonObject {
            title?.let { put("title", it) }
            note?.let { put("note", it) }
        }.takeIf { title != null || note != null },
    )

    @Test
    fun `单设备新增只留下一条有效记录`() {
        val result = SyncMerge.merge(listOf(op(1, title = "第一版")), now)
        assertEquals(1, result.live.size)
        assertEquals(1, result.appliedOps)
        assertTrue(result.tombstones.isEmpty())
        assertTrue(result.conflicts.isEmpty())
        assertEquals(1, result.maxSeq)
    }

    @Test
    fun `删除墓碑压过之前的修改`() {
        val result = SyncMerge.merge(
            listOf(op(1, title = "有"), op(2, op = SyncOpType.DEL)),
            now,
        )
        assertTrue(result.live.isEmpty())
        assertEquals(1, result.tombstones.size)
        assertEquals(SyncOpType.DEL, result.tombstones.values.single().op)
    }

    @Test
    fun `同一设备改两次取后一次`() {
        val result = SyncMerge.merge(
            listOf(op(3, title = "旧标题"), op(7, title = "新标题")),
            now,
        )
        val winner = result.live.values.single()
        assertEquals(7, winner.seq)
        assertEquals("新标题", winner.d!!["title"].toString().trim('"'))
        assertTrue(result.conflicts.isEmpty(), "同一台设备自己改自己不算冲突")
    }

    @Test
    fun `两台设备改同一本按 seq 取胜并记冲突`() {
        val result = SyncMerge.merge(
            listOf(op(5, dev = "pad", title = "平板改的"), op(9, dev = "phone", title = "手机改的")),
            now,
        )
        val winner = result.live.values.single()
        assertEquals("phone", winner.dev)
        assertEquals(1, result.conflicts.size)
        val conflict = result.conflicts.single()
        assertEquals("pad", conflict.loser.dev)
        assertEquals(winner.seq, conflict.winner.seq)
    }

    @Test
    fun `同一设备对同一 slot 写过多次只记一条冲突`() {
        // 设备上用真实日志复现过：本机因为历史 seq 抖动把同一本重推了 17 次（内容一样），
        // 界面上就显示「17 个冲突待处理」，处理一条只少一条。
        val locals = (1L..17L).map { op(it, dev = "devA", title = "本机那版") }
        val remote = op(2000, dev = "devB", title = "远端那版")
        val result = SyncMerge.merge(locals + remote, now)

        assertEquals(1, result.conflicts.size)
        assertEquals("devB", result.conflicts.single().winner.dev)
        assertEquals(2000L, result.conflicts.single().winner.seq)
        assertEquals("devA", result.conflicts.single().loser.dev)
    }

    @Test
    fun `两台不同设备的落败方各记一条冲突`() {
        val result = SyncMerge.merge(
            listOf(
                op(9, dev = "phone", title = "手机改的"),
                op(5, dev = "pad", title = "平板改的"),
                op(6, dev = "pc", title = "电脑改的"),
            ),
            now,
        )
        assertEquals(2, result.conflicts.size)
        assertEquals(setOf("pad", "pc"), result.conflicts.map { it.loser.dev }.toSet())
    }

    @Test
    fun `时钟跳变不影响胜负`() {
        // 后写的 op 的 ts 反而更早（用户把系统时间调回去了），必须仍按 seq 排
        val result = SyncMerge.merge(
            listOf(op(5, dev = "pad", ts = now, title = "早"), op(9, dev = "phone", ts = now - 10 * day, title = "晚")),
            now,
        )
        assertEquals("phone", result.live.values.single().dev)
    }

    @Test
    fun `seq 相同用设备号确定性掰开`() {
        val a = SyncMerge.merge(listOf(op(5, dev = "aaa"), op(5, dev = "zzz")), now)
        val b = SyncMerge.merge(listOf(op(5, dev = "zzz"), op(5, dev = "aaa")), now)
        assertEquals("zzz", a.live.values.single().dev)
        assertEquals("zzz", b.live.values.single().dev, "输入顺序不同也必须得到同一个结果")
    }

    @Test
    fun `超过保留期的墓碑归为可清理`() {
        val result = SyncMerge.merge(listOf(op(2, op = SyncOpType.DEL, ts = now - 100 * day)), now)
        assertTrue(result.tombstones.isEmpty())
        assertEquals(1, result.expiredTombstones.size)
    }

    @Test
    fun `墓碑清理要等所有设备都见过`() {
        val old = op(2, op = SyncOpType.DEL, ts = now - 100 * day)
        // 有台设备只看到 seq=1，它还没见过这条删除，不能清
        val kept = SyncMerge.purgeTombstones(
            listOf(old),
            now = now,
            deviceSeenSeq = mapOf("devA" to 1L, "devB" to 10L),
        )
        assertEquals(1, kept.size)

        val purged = SyncMerge.purgeTombstones(
            listOf(old),
            now = now,
            deviceSeenSeq = mapOf("devA" to 10L, "devB" to 10L),
        )
        assertTrue(purged.isEmpty())

        // 没超过保留期的一律留着，不管设备看到哪
        val young = op(2, op = SyncOpType.DEL, ts = now - day)
        assertEquals(1, SyncMerge.purgeTombstones(listOf(young), now = now, deviceSeenSeq = mapOf("devA" to 99L)).size)
    }

    @Test
    fun `重复写同一条 op 是幂等的`() {
        val once = op(4, title = "只写一次")
        val result = SyncMerge.merge(listOf(once, once, once), now)
        assertEquals(1, result.appliedOps)
        assertEquals(1, result.live.size)
        assertEquals(4L, result.maxSeq)
    }

    @Test
    fun `删了又加会复活`() {
        val result = SyncMerge.merge(
            listOf(op(3, title = "第一次"), op(5, op = SyncOpType.DEL), op(8, title = "又加回来")),
            now,
        )
        assertEquals(8, result.live.values.single().seq)
        assertTrue(result.conflicts.isEmpty(), "复活不算冲突")
    }

    @Test
    fun `空输入什么都不做`() {
        val result = SyncMerge.merge(emptyList(), now)
        assertTrue(result.live.isEmpty())
        assertTrue(result.tombstones.isEmpty())
        assertTrue(result.conflicts.isEmpty())
        assertEquals(0, result.maxSeq)
        assertEquals(0, result.appliedOps)
    }

    @Test
    fun `不同实体的同主键互不影响`() {
        val result = SyncMerge.merge(
            listOf(
                op(1, entity = SyncEntity.GALLERY, title = "画廊"),
                op(2, entity = SyncEntity.FAVORITE, note = "收藏"),
            ),
            now,
        )
        assertEquals(2, result.live.size)
        assertNotNull(result.live[SyncEntity.GALLERY + "|" + gallerySyncKey("eh", 100)])
        assertNotNull(result.live[SyncEntity.FAVORITE + "|" + gallerySyncKey("eh", 100)])
    }

    // ---- 并发一致性：两台设备同时写同一个 slot ----

    /** 结果摘要，用来比「两次独立合并是否完全一致」。 */
    private fun outline(result: MergeResult): String = buildString {
        result.live.toSortedMap().forEach { (slot, op) ->
            append(slot).append('=').append(op.dev).append('@').append(op.seq).append(';')
        }
        result.tombstones.toSortedMap().forEach { (slot, op) ->
            append(slot).append("=TOMB(").append(op.dev).append('@').append(op.seq).append(");")
        }
        result.conflicts.forEach { c ->
            append(c.entity).append('|').append(c.key)
            append(" w:").append(c.winner.dev).append('@').append(c.winner.seq)
            append(" l:").append(c.loser.dev).append('@').append(c.loser.seq).append(';')
        }
        append("max=").append(result.maxSeq)
    }

    @Test
    fun `同一 slot 同 seq 两台设备同时写，赢家唯一且两台算出来一模一样`() {
        val fromA = op(100, dev = "devA", title = "A 写的")
        val fromB = op(100, dev = "devB", title = "B 写的")
        // 设备 A 拉到的是 [A, B]，设备 B 拉到的也是 [A, B]（都从远端同一个目录读）
        val onA = SyncMerge.merge(listOf(fromA, fromB), now)
        val onB = SyncMerge.merge(listOf(fromB, fromA), now)
        assertEquals(outline(onA), outline(onB), "输入顺序不同不能改变结果")
        // 只有 @ 赢的那条进 live，输的那条只出现在冲突里
        val winner = onA.live.values.single()
        assertEquals("devB", winner.dev, "seq 相同按 dev 字典序，devB > devA")
        assertEquals("B 写的", winner.d?.get("title")?.toString()?.trim('"'))
        val conflict = onA.conflicts.single()
        assertEquals("devA", conflict.loser.dev)
        assertEquals(winner, conflict.winner)
    }

    @Test
    fun `两台设备各自只看到自己的 op 时，同步后必收敛到同一个值`() {
        // 并发时段的真实状态：A 推送完成、B 还没拉（或反过来），两边各以为自己赢。
        // 这不是 bug，是「还没汇合」；下面验证汇合之后两边一致。
        val onlyA = op(100, dev = "devA", title = "A 写的")
        val onlyB = op(100, dev = "devB", title = "B 写的")
        assertEquals("devA", SyncMerge.merge(listOf(onlyA), now).live.values.single().dev)
        assertEquals("devB", SyncMerge.merge(listOf(onlyB), now).live.values.single().dev)

        // 汇合：两台都拉到 [A, B]
        val merged = SyncMerge.merge(listOf(onlyA, onlyB), now).live.values.single()
        assertEquals("devB", merged.dev)
        assertEquals(outline(SyncMerge.merge(listOf(onlyA, onlyB), now)), outline(SyncMerge.merge(listOf(onlyB, onlyA), now)))
    }

    @Test
    fun `多台设备交错推进 seq，赢家是全局最大而不是本地最大`() {
        val ops = listOf(
            op(5, dev = "devA", title = "A@5"),
            op(7, dev = "devB", title = "B@7"),
            op(6, dev = "devC", title = "C@6"),
            op(7, dev = "devA", title = "A@7"), // 和 devB@7 同 seq
        )
        val result = SyncMerge.merge(ops, now)
        val winner = result.live.values.single()
        assertEquals(7, winner.seq)
        assertEquals("devB", winner.dev, "(7, devB) > (7, devA) > (6, devC) > (5, devA)")
        // 两台不同设备的落败方各记一条冲突；同一台设备的两条（A@5/A@7）只算一次
        assertEquals(setOf("devA", "devC"), result.conflicts.map { it.loser.dev }.toSet())
    }

    @Test
    fun `任意输入顺序合并结果都相同`() {
        val ops = listOf(
            op(3, dev = "devA", key = gallerySyncKey("eh", 1), title = "A1"),
            op(4, dev = "devB", key = gallerySyncKey("eh", 1), title = "B1"),
            op(4, dev = "devC", key = gallerySyncKey("eh", 1), title = "C1"),
            op(5, dev = "devA", key = gallerySyncKey("eh", 2), title = "A2"),
            op(5, dev = "devB", key = gallerySyncKey("eh", 3), op = SyncOpType.DEL),
            op(6, dev = "devA", key = gallerySyncKey("eh", 3), title = "A3"),
        )
        val expected = outline(SyncMerge.merge(ops, now))
        val permutations = listOf(
            ops.reversed(),
            ops.shuffled(kotlin.random.Random(1)),
            ops.shuffled(kotlin.random.Random(42)),
            ops.sortedBy { it.dev },
        )
        permutations.forEach { perm ->
            assertEquals(expected, outline(SyncMerge.merge(perm, now)), "打乱输入不能改变合并结果")
        }
    }

    @Test
    fun `同 seq 同 dev 的载荷不同时按编码字典序兜底，两台选同一条`() {
        // 数据坏了才会出现：同一台设备同 seq 写了两个不同内容。不能一台选 X、一台选 Y。
        val x = op(9, dev = "devA", title = "甲")
        val y = op(9, dev = "devA", title = "乙")
        val fromA = SyncMerge.merge(listOf(x, y), now)
        val fromB = SyncMerge.merge(listOf(y, x), now)
        assertEquals(outline(fromA), outline(fromB))
        assertEquals(1, fromA.appliedOps, "去重后只剩一条")
    }
}
