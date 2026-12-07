package com.hippo.ehviewer.picacg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 详情页主按钮指向哪一话。
 *
 * 原来固定进第一话第 1 页：读到第 2 话第 2 页、退回详情、「开始阅读」会把人送回第 1 话，
 * 用户看到的就是「进度丢了」。
 */
class PicacgContinueTest {
    private val twoChapters = listOf("1", "2")

    @Test
    fun resumesLatestChapterAndPage() {
        val point = continuePoint(
            chapterIds = twoChapters,
            latestChapter = "2",
            progressOf = { if (it == "2") 1 else 4 },
        )!!
        assertEquals("2", point.chapterId)
        assertEquals(1, point.chapterIndex)
        assertEquals(2, point.chapterNumber)
        assertEquals(1, point.page)
        assertTrue(point.resumable)
    }

    @Test
    fun noHistoryStartsFromFirstChapterFirstPage() {
        val point = continuePoint(twoChapters, latestChapter = null, progressOf = { 0 })!!
        assertEquals("1", point.chapterId)
        assertEquals(0, point.page)
        assertFalse(point.resumable)
    }

    @Test
    fun staleHistoryChapterFallsBackToFirstChapter() {
        // 历史里那一话已经不在章节表里（源那边删了/改了 id）
        val point = continuePoint(twoChapters, latestChapter = "9", progressOf = { 0 })!!
        assertEquals("1", point.chapterId)
    }

    @Test
    fun singleChapterBookIsResumable() {
        val point = continuePoint(listOf("1"), latestChapter = "1", progressOf = { 5 })!!
        assertEquals(0, point.chapterIndex)
        assertEquals(5, point.page)
        assertTrue(point.resumable)
    }

    @Test
    fun emptyChapterListHasNoTarget() {
        assertNull(continuePoint(emptyList(), latestChapter = "1", progressOf = { 3 }))
    }

    @Test
    fun pageZeroIsNotResumableButStillPointsAtLatestChapter() {
        // 只翻到第 1 页就退出：按钮显示「开始阅读」，但进的仍是最近那一话
        val point = continuePoint(twoChapters, latestChapter = "2", progressOf = { 0 })!!
        assertEquals("2", point.chapterId)
        assertEquals(0, point.page)
        assertFalse(point.resumable)
    }
}
