package com.ehviewer.core.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class NextChapterPrefetchTest {

    /** 默认参数：停在末屏、横向、预取开着、两话本的第 1 话、下一话在本地、没预取过、单页首屏。 */
    private fun decide(
        atLastScreen: Boolean = true,
        vertical: Boolean = false,
        enabled: Boolean = true,
        chapterIndex: Int = 0,
        chapterCount: Int = 2,
        nextChapterLocal: Boolean = true,
        alreadyPrefetched: Boolean = false,
        firstScreenPages: List<Int> = listOf(0),
    ) = decideNextChapterPrefetch(
        atLastScreen = atLastScreen,
        vertical = vertical,
        enabled = enabled,
        chapterIndex = chapterIndex,
        chapterCount = chapterCount,
        nextChapterLocal = nextChapterLocal,
        alreadyPrefetched = alreadyPrefetched,
        firstScreenPages = firstScreenPages,
    )

    private fun startOf(decision: PrefetchDecision): PrefetchDecision.Start {
        assertIs<PrefetchDecision.Start>(decision)
        return decision
    }

    private fun skipOf(decision: PrefetchDecision): PrefetchSkip {
        assertIs<PrefetchDecision.Skip>(decision)
        return decision.reason
    }

    @Test
    fun lastScreenWithLocalNextChapterPrefetchesNextChapter() {
        val start = startOf(decide())
        assertEquals(1, start.chapterIndex)
        assertEquals(listOf(0), start.pages)
    }

    @Test
    fun notAtLastScreenSkips() {
        assertEquals(PrefetchSkip.NOT_LAST_SCREEN, skipOf(decide(atLastScreen = false)))
    }

    @Test
    fun lastChapterSkips() {
        assertEquals(PrefetchSkip.LAST_CHAPTER, skipOf(decide(chapterIndex = 1, chapterCount = 2)))
        // 单话本：第 0 话就已是最后一话
        assertEquals(PrefetchSkip.LAST_CHAPTER, skipOf(decide(chapterIndex = 0, chapterCount = 1)))
    }

    @Test
    fun onlineNextChapterSkips() {
        assertEquals(PrefetchSkip.ONLINE, skipOf(decide(nextChapterLocal = false)))
    }

    @Test
    fun verticalSkips() {
        assertEquals(PrefetchSkip.VERTICAL, skipOf(decide(vertical = true)))
    }

    @Test
    fun disabledSkips() {
        assertEquals(PrefetchSkip.DISABLED, skipOf(decide(enabled = false)))
    }

    @Test
    fun alreadyPrefetchedSkips() {
        assertEquals(PrefetchSkip.ALREADY, skipOf(decide(alreadyPrefetched = true)))
    }

    @Test
    fun emptyFirstScreenSkips() {
        assertEquals(PrefetchSkip.NO_PAGES, skipOf(decide(firstScreenPages = emptyList())))
    }

    @Test
    fun twoPageFirstScreenTakesBothPages() {
        val start = startOf(decide(firstScreenPages = listOf(0, 1)))
        assertEquals(listOf(0, 1), start.pages)
    }

    @Test
    fun middleChapterPrefetchesTheNextOne() {
        val start = startOf(decide(chapterIndex = 1, chapterCount = 3))
        assertEquals(2, start.chapterIndex)
    }

    @Test
    fun reasonsAreDistinct() {
        val all = PrefetchSkip.entries
        assertEquals(all.size, all.map { it.label }.toSet().size)
        assertTrue(all.all { it.label.isNotBlank() })
    }
}
