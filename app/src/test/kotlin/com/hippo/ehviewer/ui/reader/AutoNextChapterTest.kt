package com.hippo.ehviewer.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「读完自动进下一话」的倒计时状态机。
 *
 * 这组测试的价值不在覆盖率，而在**以后别再靠 `input tap` 判这条功能**：
 * 质检连着两轮拿不到干净结论（点三下左缘，2 秒后自动跳走，分不清是点了还是跳了），
 * 所以把判据全压到这里——状态机说得清「为什么没跳」，设备上只要读日志。
 */
class AutoNextChapterTest {
    private val idle = AutoNextChapterState()

    private fun evaluate(
        state: AutoNextChapterState = idle,
        enabled: Boolean = true,
        webtoon: Boolean = false,
        hasNextChapter: Boolean = true,
        atEnd: Boolean = true,
        appBarVisible: Boolean = false,
    ) = autoNextChapterEvaluate(state, enabled, webtoon, hasNextChapter, atEnd, appBarVisible)

    @Test
    fun `停在末屏、有下一话、开关打开时开始倒计时`() {
        val started = evaluate()
        assertTrue(started.running)
        assertEquals(AUTO_NEXT_CHAPTER_STEP_COUNT, started.stepsLeft)
        assertEquals(AUTO_NEXT_CHAPTER_STEP_COUNT * AUTO_NEXT_CHAPTER_STEP_MS, started.remainingMs)
        assertNull(started.cancelReason)
        assertFalse(started.fired)
    }

    @Test
    fun `三档走完才算触发`() {
        var state = evaluate()
        repeat(AUTO_NEXT_CHAPTER_STEP_COUNT - 1) {
            state = autoNextChapterTick(state)
            assertFalse(state.fired)
            assertTrue(state.running)
        }
        state = autoNextChapterTick(state)
        assertTrue(state.fired)
        assertFalse(state.running)
        assertEquals(0L, state.remainingMs)
    }

    @Test
    fun `碰屏取消倒计时，并记下原因`() {
        val running = autoNextChapterTick(evaluate())
        val cancelled = autoNextChapterCancel(running, AutoNextCancelReason.TOUCH)
        assertFalse(cancelled.running)
        assertEquals(AutoNextCancelReason.TOUCH, cancelled.cancelReason)
        // 取消之后再 tick 也不会触发
        assertFalse(autoNextChapterTick(cancelled).fired)
    }

    @Test
    fun `倒计时中翻走会取消`() {
        val running = evaluate()
        val left = evaluate(state = running, atEnd = false)
        assertFalse(left.running)
        assertEquals(AutoNextCancelReason.LEFT_END, left.cancelReason)
    }

    @Test
    fun `最后一话不触发`() {
        val last = evaluate(hasNextChapter = false)
        assertFalse(last.running)
        assertEquals(AutoNextCancelReason.LAST_CHAPTER, last.cancelReason)
    }

    @Test
    fun `开关关着不触发`() {
        val off = evaluate(enabled = false)
        assertFalse(off.running)
        assertEquals(AutoNextCancelReason.DISABLED, off.cancelReason)
        // 倒计时中途关掉开关也要立刻取消
        val running = evaluate()
        val closed = evaluate(state = running, enabled = false)
        assertFalse(closed.running)
        assertEquals(AutoNextCancelReason.DISABLED, closed.cancelReason)
    }

    @Test
    fun `条漫不参与`() {
        val webtoon = evaluate(webtoon = true)
        assertFalse(webtoon.running)
        assertEquals(AutoNextCancelReason.WEBTOON, webtoon.cancelReason)
    }

    @Test
    fun `打开顶栏会取消`() {
        val running = evaluate()
        val withBar = evaluate(state = running, appBarVisible = true)
        assertFalse(withBar.running)
        assertEquals(AutoNextCancelReason.APP_BAR, withBar.cancelReason)
    }

    @Test
    fun `重组不会让倒计时重新起跑`() {
        // 已经走了一档，再来一次条件评估（比如画面重组）应原样保持
        val oneStepIn = autoNextChapterTick(evaluate())
        val again = evaluate(state = oneStepIn)
        assertEquals(oneStepIn, again)
        assertEquals(AUTO_NEXT_CHAPTER_STEP_COUNT - 1, again.stepsLeft)
    }

    @Test
    fun `触发过就不再重新开始`() {
        var state = evaluate()
        repeat(AUTO_NEXT_CHAPTER_STEP_COUNT) { state = autoNextChapterTick(state) }
        assertTrue(state.fired)
        // 切话那一瞬还会有重组，不能让倒计时又起跑（否则会连跳两话）
        assertFalse(evaluate(state = state).running)
    }

    @Test
    fun `与 shouldAutoAdvanceChapter 结论一致`() {
        // 两处判据是同一套语义，改一个忘了另一个的代价是「浮层出现但永远不跳」
        val cases = listOf(
            listOf(true, false, true, true, false),
            listOf(true, true, true, true, false),
            listOf(true, false, false, true, false),
            listOf(false, false, true, true, false),
            listOf(true, false, true, false, false),
            listOf(true, false, true, true, true),
        )
        cases.forEach { (enabled, webtoon, hasNext, atEnd, appBar) ->
            val state = evaluate(
                enabled = enabled,
                webtoon = webtoon,
                hasNextChapter = hasNext,
                atEnd = atEnd,
                appBarVisible = appBar,
            )
            val legacy = !appBar && shouldAutoAdvanceChapter(
                enabled = enabled,
                webtoon = webtoon,
                hasNextChapter = hasNext,
                currentPage = if (atEnd) 2 else 1,
                pageCount = 3,
                twoPage = null,
            )
            assertEquals("参数=$enabled/$webtoon/$hasNext/$atEnd/$appBar", legacy, state.running)
        }
    }
}
