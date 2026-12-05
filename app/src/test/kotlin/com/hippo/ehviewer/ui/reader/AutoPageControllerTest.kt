package com.hippo.ehviewer.ui.reader

import com.ehviewer.core.reader.AutoPageController
import com.ehviewer.core.reader.TwoPagePager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoPageControllerTest {
    @Test
    fun pausedDoesNotAdvance() {
        val controller = AutoPageController(intervalMs = 1_000, loop = false)
        assertFalse(controller.playing)
        assertEquals(AutoPageController.Advance.STOP, controller.onTick(current = 0, last = 5))
    }

    @Test
    fun advancesToLastPageThenStops() = runBlocking {
        val controller = AutoPageController(intervalMs = 1_000, loop = false)
        controller.start()
        val sleeps = mutableListOf<Long>()
        var current = 0
        val reachedEnd = controller.run(
            current = { current },
            last = { 3 },
            sleep = { sleeps += it },
            onNext = {
                current++
                true
            },
            onLoop = { error("loop 模式没开，不该走这里") },
        )
        assertTrue(reachedEnd)
        assertEquals(3, current)
        // 3 次 NEXT + 第 4 次 STOP，每次计时都是 1000ms
        assertEquals(listOf(1_000L, 1_000L, 1_000L, 1_000L), sleeps)
        assertFalse(controller.playing)
    }

    @Test
    fun loopWrapsBackToFirstPage() = runBlocking {
        val controller = AutoPageController(intervalMs = 1_000, loop = true)
        controller.start()
        val loops = mutableListOf<Int>()
        var current = 2
        controller.run(
            current = { current },
            last = { 3 },
            sleep = {},
            onNext = {
                current++
                true
            },
            onLoop = {
                current = 0
                loops += current
                if (loops.size == 2) controller.pause()
                true
            },
        )
        assertEquals(listOf(0, 0), loops)
        assertEquals(0, current)
        assertFalse(controller.playing)
    }

    @Test
    fun doublePageAdvancesByScreenNotPage() = runBlocking {
        // 10 页、封面单独：6 屏（0:[0] 1:[1,2] … 5:[9]）
        val pager = TwoPagePager(pageCount = 10, coverAlone = true)
        assertEquals(6, pager.screenCount)
        val controller = AutoPageController(intervalMs = 1_000, loop = false)
        controller.start()
        var screen = 0
        val visited = mutableListOf(pager.pagesAt(screen))
        controller.run(
            current = { screen },
            last = { pager.screenCount - 1 },
            sleep = {},
            onNext = {
                screen++
                visited += pager.pagesAt(screen)
                true
            },
            onLoop = { error("loop 模式没开，不该走这里") },
        )
        assertEquals(5, screen)
        assertFalse(controller.playing)
        // 每屏都走到，页数正好覆盖全书
        assertEquals(10, visited.flatten().size)
        assertEquals((0 until 10).toList(), visited.flatten().sorted())
    }

    @Test
    fun intervalIsClampedToMinimum() {
        val controller = AutoPageController(intervalMs = 1_000, loop = false)
        controller.setIntervalMs(100)
        assertEquals(AutoPageController.MIN_INTERVAL_MS, controller.intervalMillis())
        controller.setIntervalMs(30_000)
        assertEquals(30_000L, controller.intervalMillis())
    }

    @Test
    fun pauseOnNextStopsAndReportsNotEnd() = runBlocking {
        val controller = AutoPageController(intervalMs = 1_000, loop = false)
        controller.start()
        var current = 0
        val reachedEnd = controller.run(
            current = { current },
            last = { 5 },
            sleep = {},
            onNext = {
                current++
                // 模拟条漫滚到底：没有下一页了
                false
            },
            onLoop = { error("loop 模式没开，不该走这里") },
        )
        assertTrue(reachedEnd)
        assertFalse(controller.playing)
        assertEquals(1, current)
    }
}
