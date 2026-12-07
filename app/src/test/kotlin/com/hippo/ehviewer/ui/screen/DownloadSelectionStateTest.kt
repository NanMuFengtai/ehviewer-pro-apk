package com.hippo.ehviewer.ui.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下载页多选状态机。
 *
 * 起因是质检在设备上找不到多选态：网格视图长按进的是详情页，于是批量导出/删除/暂停
 * 在网格下没有任何入口。修的时候把状态从十来处 lambdas 里抽出来，这里锁住语义。
 */
class DownloadSelectionStateTest {

    @Test
    fun `长按一张卡就进选择态`() {
        val state = DownloadSelectionState().select(1L)
        assertTrue(state.active)
        assertEquals(1, state.count)
        assertTrue(state.contains(1L))
    }

    @Test
    fun `长按同一张卡不会重复计数`() {
        val state = DownloadSelectionState().select(1L).select(1L)
        assertEquals(setOf(1L), state.selected)
    }

    @Test
    fun `选择态里再点同一张是取消它`() {
        val two = DownloadSelectionState().select(1L).select(2L)
        val one = two.toggle(1L)
        assertEquals(setOf(2L), one.selected)
        assertTrue(one.active)
        // 取消到最后一个就自动退出选择态，不用额外按退出
        assertFalse(one.toggle(2L).active)
    }

    @Test
    fun `全选只选当前列表里看得见的`() {
        val state = DownloadSelectionState().select(9L).selectAll(listOf(1L, 2L, 3L))
        assertEquals(setOf(1L, 2L, 3L), state.selected)
        assertEquals(3, state.count)
    }

    @Test
    fun `空列表全选等于没选`() {
        assertFalse(DownloadSelectionState().selectAll(emptyList()).active)
    }

    @Test
    fun `退出清空`() {
        assertFalse(DownloadSelectionState().select(1L).select(2L).exit().active)
    }

    @Test
    fun `切换过滤条件后丢掉看不见的选中项`() {
        val state = DownloadSelectionState().selectAll(listOf(1L, 2L, 3L))
        val kept = state.retain(listOf(2L, 3L, 4L))
        // 1 号已经不在列表里了，留着的话批量删除会删掉用户看不见的书
        assertEquals(setOf(2L, 3L), kept.selected)
    }

    @Test
    fun `全都还在时保留原对象`() {
        val state = DownloadSelectionState().selectAll(listOf(1L, 2L))
        // 同一个实例 = 不会触发无意义的重组
        assertEquals(state, state.retain(listOf(1L, 2L, 3L)))
    }

    @Test
    fun `一轮长按加点的完整动作`() {
        // 长按第 2 张进入选择态 → 点第 1 张加进来 → 再点第 1 张撤回
        var state = DownloadSelectionState().select(2L)
        state = state.toggle(1L)
        assertEquals(setOf(1L, 2L), state.selected)
        state = state.toggle(1L)
        assertEquals(setOf(2L), state.selected)
        assertEquals(1, state.count)
    }
}
