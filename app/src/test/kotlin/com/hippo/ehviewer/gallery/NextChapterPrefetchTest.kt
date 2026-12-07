package com.hippo.ehviewer.gallery

import com.ehviewer.core.reader.TwoPagePager
import com.hippo.ehviewer.ui.reader.firstScreenPageIndexes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下一话预加载的触发条件、取消路径和「不重复预取」。
 *
 * 缓存里的 [com.hippo.ehviewer.image.Image] 要真 Bitmap，主机单测造不出来，
 * 所以这里钉的是【什么时候去预取】的判定；缓存本身的取放由设备上的切话白屏对照验。
 */
class NextChapterPrefetchTest {
    @Test
    fun prefetchOnlyAtEndOfLocalMultiChapter() {
        assertTrue(
            shouldPrefetchNextChapter(
                atEnd = true,
                hasNextChapter = true,
                nextChapterLocal = true,
                alreadyPrefetched = false,
            ),
        )
    }

    @Test
    fun notAtEndNoPrefetch() {
        assertFalse(
            shouldPrefetchNextChapter(
                atEnd = false,
                hasNextChapter = true,
                nextChapterLocal = true,
                alreadyPrefetched = false,
            ),
        )
    }

    @Test
    fun lastChapterNoPrefetch() {
        assertFalse(
            shouldPrefetchNextChapter(
                atEnd = true,
                hasNextChapter = false,
                nextChapterLocal = true,
                alreadyPrefetched = false,
            ),
        )
    }

    @Test
    fun onlineChapterNoPrefetch() {
        // 在线本不预取：会抢网络，也不一定更快
        assertFalse(
            shouldPrefetchNextChapter(
                atEnd = true,
                hasNextChapter = true,
                nextChapterLocal = false,
                alreadyPrefetched = false,
            ),
        )
    }

    @Test
    fun alreadyPrefetchedDoesNotRepeat() {
        assertFalse(
            shouldPrefetchNextChapter(
                atEnd = true,
                hasNextChapter = true,
                nextChapterLocal = true,
                alreadyPrefetched = true,
            ),
        )
    }

    @Test
    fun touchCancelsUntilPageChanges() {
        val gate = NextChapterPrefetchGate()
        assertTrue(gate.shouldRun(atEnd = true, hasNextChapter = true, nextChapterLocal = true, alreadyPrefetched = false))

        // 碰一下屏幕：这一屏不再预取
        gate.onTouch()
        assertFalse(gate.shouldRun(atEnd = true, hasNextChapter = true, nextChapterLocal = true, alreadyPrefetched = false))

        // 翻到别的页再翻回来：重新允许
        gate.onPageChanged()
        assertTrue(gate.shouldRun(atEnd = true, hasNextChapter = true, nextChapterLocal = true, alreadyPrefetched = false))
    }

    @Test
    fun firstScreenOfNextChapter() {
        // 单页：只有第 1 页
        assertEquals(listOf(0), firstScreenPageIndexes(twoPage = null))
        // 双页 + 封面独占：第一屏也只有第 1 页
        assertEquals(
            listOf(0),
            firstScreenPageIndexes(TwoPagePager(pageCount = 4, coverAlone = true)),
        )
        // 双页不封面独占：第一屏是 1、2 页（预取两张）
        assertEquals(
            listOf(0, 1),
            firstScreenPageIndexes(TwoPagePager(pageCount = 4, coverAlone = false)),
        )
    }
}
