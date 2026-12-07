package com.ehviewer.core.reader

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 章节浮层贴边方向：只贴「这个方向翻页本来就没页」的那条边。
 *
 * 四条断言直接对应 Android 手势矩阵那张表；RTL 两条是这次冲突的回归。
 */
class ChapterHintSideTest {

    @Test
    fun ltrPreviousGoesStart() {
        assertEquals(ChapterHintSide.START, chapterHintSide(isPrevious = true, isRtl = false))
    }

    @Test
    fun ltrNextGoesEnd() {
        assertEquals(ChapterHintSide.END, chapterHintSide(isPrevious = false, isRtl = false))
    }

    @Test
    fun rtlPreviousGoesEnd() {
        // RTL 下右缘是「上一页」，上一話贴右边才不会抢左缘的「下一页」
        assertEquals(ChapterHintSide.END, chapterHintSide(isPrevious = true, isRtl = true))
    }

    @Test
    fun rtlNextGoesStart() {
        assertEquals(ChapterHintSide.START, chapterHintSide(isPrevious = false, isRtl = true))
    }
}
