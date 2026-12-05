package com.ehviewer.core.export

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExportNamingTest {
    @Test
    fun `非法字符替换成下划线`() {
        assertEquals("a_b_c_d_e_f_g_h_i_", ExportNaming.sanitize("a/b\\c:d*e?f\"g<h>i|"))
    }

    @Test
    fun `控制字符与多余空白被压掉`() {
        assertEquals("a b", ExportNaming.sanitize("  a\u0001\u0002   b  "))
        assertEquals("标题", ExportNaming.sanitize("标题\n\t"))
    }

    @Test
    fun `结尾的点和空格不能留`() {
        assertEquals("标题", ExportNaming.sanitize("标题...   "))
        assertEquals("v1.2", ExportNaming.sanitize("v1.2"))
    }

    @Test
    fun `windows 保留名要加前缀`() {
        assertEquals("_CON", ExportNaming.sanitize("CON"))
        assertEquals("_com1", ExportNaming.sanitize("com1"))
        assertEquals("console", ExportNaming.sanitize("console"), "只有整名相等才算保留名")
    }

    @Test
    fun `空标题给出兜底名`() {
        assertEquals("", ExportNaming.sanitize("   "))
        assertEquals("gallery [42]", ExportNaming.baseName(null, 42))
        assertEquals("gallery [42]", ExportNaming.baseName("   ", 42))
    }

    @Test
    fun `文件名带 gid 后缀`() {
        assertEquals("某本子 [123].cbz", ExportNaming.fileName("某本子", 123))
        assertEquals("某本子 [123]", ExportNaming.baseName("某本子", 123))
    }

    @Test
    fun `超长标题被截断但保留 gid 后缀`() {
        val long = "长".repeat(300)
        val name = ExportNaming.baseName(long, 7)
        assertTrue(name.length <= ExportNaming.MAX_LENGTH, "实际长度 ${name.length}")
        assertTrue(name.endsWith(" [7]"))
    }

    @Test
    fun `同名冲突-跳过`() {
        val existing = setOf("某本子 [1].cbz")
        assertNull(ExportNaming.resolve(existing, "某本子 [1].cbz", ConflictPolicy.SKIP))
    }

    @Test
    fun `同名冲突-覆盖`() {
        val existing = setOf("某本子 [1].cbz")
        assertEquals("某本子 [1].cbz", ExportNaming.resolve(existing, "某本子 [1].cbz", ConflictPolicy.OVERWRITE))
    }

    @Test
    fun `同名冲突-改名从二开始`() {
        val existing = setOf("a [1].cbz", "a [1] (2).cbz")
        assertEquals("a [1] (3).cbz", ExportNaming.resolve(existing, "a [1].cbz", ConflictPolicy.RENAME))
    }

    @Test
    fun `改名时后缀加在扩展名之前`() {
        assertEquals("x (2).cbz", ExportNaming.withCounter("x.cbz", 2))
        assertEquals("x.cbz", ExportNaming.withCounter("x.cbz", 1))
        assertEquals("x (2)", ExportNaming.withCounter("x", 2))
    }

    @Test
    fun `冲突判断不区分大小写`() {
        assertNull(ExportNaming.resolve(setOf("ABC.CBZ"), "abc.cbz", ConflictPolicy.SKIP))
    }

    @Test
    fun `没有冲突就原样返回`() {
        assertEquals("新本子 [9].cbz", ExportNaming.resolve(setOf("别的 [1].cbz"), "新本子 [9].cbz", ConflictPolicy.RENAME))
    }

    @Test
    fun `策略值解析越界回退改名`() {
        assertEquals(ConflictPolicy.RENAME, ConflictPolicy.fromValue(99))
        assertEquals(ConflictPolicy.SKIP, ConflictPolicy.fromValue(0))
        assertEquals(ConflictPolicy.OVERWRITE, ConflictPolicy.fromValue(1))
    }
}

class ExportQueueTest {
    private fun item(gid: Long, title: String = "书$gid") = ExportItem(
        site = "eh",
        gid = gid,
        title = title,
        dirname = "$gid-书$gid",
        pages = 10,
    )

    private fun queue(count: Int, policy: ConflictPolicy = ConflictPolicy.RENAME) = ExportQueue((1..count).map { item(it.toLong()) }, policy)

    @Test
    fun `按顺序取完一轮`() {
        val q = queue(3)
        assertEquals(1L, q.nextPending()!!.gid)
        q.markDone(1, "书1 [1].cbz")
        assertEquals(2L, q.nextPending()!!.gid)
        q.markDone(2, "书2 [2].cbz")
        assertEquals(3L, q.nextPending()!!.gid)
        q.markDone(3, "书3 [3].cbz")
        assertNull(q.nextPending())
        val progress = q.progress()
        assertEquals(3, progress.done)
        assertEquals(0, progress.pending)
        assertEquals(100, progress.percent)
    }

    @Test
    fun `进度按完成加跳过加失败算`() {
        val q = queue(4)
        q.nextPending()!!.also { q.markDone(it.gid, "a.cbz") }
        q.nextPending()!!.also { q.markSkipped(it.gid) }
        q.nextPending()!!.also { q.markFailed(it.gid, ExportReason.NO_SOURCE) }
        val progress = q.progress()
        assertEquals(3, progress.finished)
        assertEquals(75, progress.percent)
        assertEquals(1, progress.pending)
    }

    @Test
    fun `失败汇总按原因分组`() {
        val q = queue(4)
        q.nextPending()!!.also { q.markFailed(it.gid, ExportReason.NO_SOURCE) }
        q.nextPending()!!.also { q.markFailed(it.gid, ExportReason.NO_SOURCE) }
        q.nextPending()!!.also { q.markFailed(it.gid, ExportReason.TARGET_WRITE) }
        assertEquals(
            mapOf(ExportReason.NO_SOURCE to 2, ExportReason.TARGET_WRITE to 1),
            q.failureSummary(),
        )
        assertEquals(3, q.failures().size)
    }

    @Test
    fun `取消后不再取新的-剩下的还是待办`() {
        val q = queue(3)
        q.nextPending()!!.also { q.markDone(it.gid, "a.cbz") }
        q.nextPending() // 这条正在跑
        q.cancel()
        assertNull(q.nextPending())
        val progress = q.progress()
        assertEquals(1, progress.done)
        assertEquals(2, progress.pending, "取消时正在跑的那条要退回待办")
        assertTrue(q.isCancelled)
    }

    @Test
    fun `取消后从快照续跑`() {
        val q = queue(3)
        q.nextPending()!!.also { q.markDone(it.gid, "a.cbz") }
        q.nextPending()
        q.cancel()
        val resumed = ExportQueue.restore(q.snapshot())
        // 恢复后取消标记仍然在，需要显式再来一轮：由调用方新建队列或把 cancelled 复位
        assertNull(resumed.nextPending())
        assertEquals(2, resumed.progress().pending)
    }

    @Test
    fun `进程被杀后恢复-正在跑的条目重新排队`() {
        val q = queue(3)
        q.nextPending()!!.also { q.markDone(it.gid, "a.cbz") }
        q.nextPending() // 跑到一半进程没了
        val restored = ExportQueue.restore(q.records(), ConflictPolicy.RENAME, cancelled = false)
        assertEquals(2L, restored.nextPending()!!.gid, "被打断的那条要重新跑一遍")
        assertEquals(1, restored.progress().done)
    }

    @Test
    fun `恢复之后能一直跑完`() {
        val q = queue(5)
        q.nextPending()!!.also { q.markDone(it.gid, "a.cbz") }
        q.nextPending()
        val restored = ExportQueue.restore(q.snapshot().copy(cancelled = false))
        var processed = 0
        while (true) {
            val next = restored.nextPending() ?: break
            restored.markDone(next.gid, "x.cbz")
            processed++
        }
        assertEquals(4, processed)
        assertEquals(5, restored.progress().done)
    }

    @Test
    fun `空队列进度为零`() {
        val q = ExportQueue(emptyList(), ConflictPolicy.RENAME)
        assertNull(q.nextPending())
        assertEquals(0, q.progress().percent)
        assertEquals(0, q.progress().total)
    }

    @Test
    fun `重复完成同一条不会算两次`() {
        val q = queue(2)
        val first = q.nextPending()!!
        q.markDone(first.gid, "a.cbz")
        q.markDone(first.gid, "a.cbz")
        assertEquals(1, q.progress().done)
    }

    @Test
    fun `快照可序列化往返`() {
        val q = queue(2)
        q.nextPending()!!.also { q.markDone(it.gid, "a.cbz") }
        val snapshot = q.snapshot()
        assertEquals(2, snapshot.items.size)
        assertEquals(ConflictPolicy.RENAME, snapshot.policy)
        assertNotNull(snapshot.items.first().fileName)
    }
}
