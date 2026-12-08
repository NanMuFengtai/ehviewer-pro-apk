package com.ehviewer.core.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多话本断点恢复的账。
 *
 * 这组数字以前只活在 runner 里，一错就是「暂停继续后进度从 18/24 变成 6/12」这种
 * 看起来只是显示问题、其实是分母口径混了的 bug。放到 core 的纯函数里，组合都能钉。
 */
class ResumeProgressTest {

    @Test
    fun `第一次下整本`() {
        val p = resumeProgress(planPages = 24, donePages = 0, bookTotal = 24, existing = emptyList())
        assertEquals(0, p.finished)
        assertEquals(24, p.total)
        assertEquals(24, p.pending.size)
    }

    @Test
    fun `整话下完后续传：已完成的话不进计划，分母仍是整本`() {
        // 两话各 12：第 1 话下完了，计划只剩第 2 话
        val p = resumeProgress(planPages = 12, donePages = 12, bookTotal = 24, existing = emptyList())
        assertEquals(12, p.finished)
        assertEquals("分母必须还是整本 24", 24, p.total)
        assertEquals(12, p.pending.size)
    }

    @Test
    fun `半话中断再继续：从断页续，计数含已下完的话`() {
        // 第 1 话 12 页下完，第 2 话下了 6 页（计划内页号 0..5 存在）
        val p = resumeProgress(planPages = 12, donePages = 12, bookTotal = 24, existing = 0..5)
        assertEquals(18, p.finished)
        assertEquals(24, p.total)
        // 只补 6..11，不重下 0..5，也不碰第 1 话
        assertEquals(listOf(6, 7, 8, 9, 10, 11), p.pending)
    }

    @Test
    fun `整本已经下完：计划为空，进度是满的而不是零`() {
        val p = resumeProgress(planPages = 0, donePages = 24, bookTotal = 24, existing = emptyList())
        assertEquals(24, p.finished)
        assertEquals(24, p.total)
        assertTrue(p.pending.isEmpty())
    }

    @Test
    fun `页数变了：源那边多出一话，分母跟着变大`() {
        // 原来 24 页（12 已完成 + 12 待下），重拉计划后多了一话变成 38 页
        val p = resumeProgress(planPages = 26, donePages = 12, bookTotal = 38, existing = 0..1)
        assertEquals(14, p.finished)
        assertEquals(38, p.total)
        assertEquals(24, p.pending.size)
    }

    @Test
    fun `源没给整本页数时按计划加已完成的算`() {
        val p = resumeProgress(planPages = 12, donePages = 12, bookTotal = 0, existing = emptyList())
        assertEquals(24, p.total)
        assertEquals(12, p.finished)
    }

    @Test
    fun `盘上页号越界或重复不会把进度算爆`() {
        // -1 和 12 都不在 0 until 12 里；0 出现两次只算一页
        val p = resumeProgress(planPages = 12, donePages = 12, bookTotal = 24, existing = listOf(-1, 0, 0, 12))
        assertEquals(13, p.finished)
        assertEquals(24, p.total)
        assertEquals(11, p.pending.size)
    }

    @Test
    fun `已完成页超过整本时总数取已知的较大值`() {
        // 脏账（清单被改小、或已下完的话比整本页数还多）：
        // 总数取「整本页数」和「计划页 + 已完成页」里的较大值，进度条永远不会出现 33/24
        val p = resumeProgress(planPages = 2, donePages = 30, bookTotal = 24, existing = 0..1)
        assertEquals(32, p.total)
        assertEquals(32, p.finished)
        assertTrue(p.finished <= p.total)
        assertTrue(p.pending.isEmpty())
    }

    @Test
    fun `单一话源没有计划外页时行为不变`() {
        val p = resumeProgress(planPages = 12, donePages = 0, bookTotal = 12, existing = 3..4)
        assertEquals(2, p.finished)
        assertEquals(12, p.total)
        assertEquals(listOf(0, 1, 2, 5, 6, 7, 8, 9, 10, 11), p.pending)
    }
}
