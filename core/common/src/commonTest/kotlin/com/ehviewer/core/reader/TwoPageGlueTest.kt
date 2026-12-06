package com.ehviewer.core.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TwoPageGlueTest {

    private fun glued(layout: TwoPageGlueLayout): TwoPageGlueLayout.Glued {
        assertIs<TwoPageGlueLayout.Glued>(layout)
        return layout
    }

    @Test
    fun `两张同比例页面贴中线且各占一半`() {
        // 1080x2400 的屏，两页都是 3:4
        val layout = glued(TwoPageGlue.compute(1080f, 2400f, listOf(0.75f, 0.75f)))
        assertEquals(2, layout.slots.size)
        assertEquals(1080f, layout.width, 0.01f)
        // 高度受屏宽限制：1080 / 1.5 = 720
        assertEquals(720f, layout.height, 0.01f)
        layout.slots.forEach {
            assertEquals(540f, it.width, 0.01f)
            assertEquals(720f, it.height, 0.01f)
            assertEquals(0.75f, it.aspect, 0.001f)
        }
    }

    @Test
    fun `屏太宽时由高度决定尺寸整块居中`() {
        // 2000x1000 的横屏：两页按屏高撑满 1000，总宽 1500 < 2000
        val layout = glued(TwoPageGlue.compute(2000f, 1000f, listOf(0.75f, 0.75f)))
        assertEquals(1000f, layout.height, 0.01f)
        assertEquals(1500f, layout.width, 0.01f)
        assertTrue(layout.width < 2000f)
        assertEquals(750f, layout.slots[0].width, 0.01f)
        assertEquals(750f, layout.slots[1].width, 0.01f)
    }

    @Test
    fun `不同比例的两页等高且各自保持比例`() {
        val layout = glued(TwoPageGlue.compute(1080f, 2400f, listOf(0.7f, 1.2f)))
        val first = layout.slots[0]
        val second = layout.slots[1]
        assertEquals(first.height, second.height, 0.01f)
        assertEquals(0.7f, first.aspect, 0.001f)
        assertEquals(1.2f, second.aspect, 0.001f)
        // 总和不会超出屏宽
        assertTrue(layout.width <= 1080f + 0.01f)
        // 宽的那页更宽
        assertTrue(second.width > first.width)
    }

    @Test
    fun `一页被挤成细条时回退`() {
        // 0.2 与 4.0，缩放后窄的那页只剩屏宽的 4.7%
        val layout = TwoPageGlue.compute(1080f, 2400f, listOf(0.2f, 4.0f))
        assertEquals(TwoPageGlueLayout.HalfAndHalf, layout)
    }

    @Test
    fun `放宽最窄比例后细条也能贴中线`() {
        val layout = glued(
            TwoPageGlue.compute(1080f, 2400f, listOf(0.2f, 4.0f), minSlotFraction = 0.01f),
        )
        assertTrue(layout.slots[0].width < layout.slots[1].width)
        assertEquals(layout.slots[0].height, layout.slots[1].height, 0.01f)
    }

    @Test
    fun `拿不到尺寸时回退`() {
        assertEquals(
            TwoPageGlueLayout.HalfAndHalf,
            TwoPageGlue.compute(1080f, 2400f, listOf(null, 0.75f)),
        )
        assertEquals(
            TwoPageGlueLayout.HalfAndHalf,
            TwoPageGlue.compute(1080f, 2400f, listOf(0.75f, null)),
        )
    }

    @Test
    fun `脏宽高比一律回退`() {
        listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, 0.001f, 50f).forEach { bad ->
            assertEquals(
                TwoPageGlueLayout.HalfAndHalf,
                TwoPageGlue.compute(1080f, 2400f, listOf(bad, 0.75f)),
                "aspect=$bad",
            )
        }
    }

    @Test
    fun `单张页面不走贴中线`() {
        assertEquals(
            TwoPageGlueLayout.HalfAndHalf,
            TwoPageGlue.compute(1080f, 2400f, listOf(0.7f)),
        )
        assertEquals(
            TwoPageGlueLayout.HalfAndHalf,
            TwoPageGlue.compute(1080f, 2400f, emptyList()),
        )
    }

    @Test
    fun `视口尺寸无效时回退`() {
        assertEquals(
            TwoPageGlueLayout.HalfAndHalf,
            TwoPageGlue.compute(0f, 2400f, listOf(0.75f, 0.75f)),
        )
        assertEquals(
            TwoPageGlueLayout.HalfAndHalf,
            TwoPageGlue.compute(1080f, -1f, listOf(0.75f, 0.75f)),
        )
    }

    @Test
    fun `两张方形页贴中线`() {
        val layout = glued(TwoPageGlue.compute(1080f, 2400f, listOf(1f, 1f)))
        assertEquals(540f, layout.height, 0.01f)
        assertEquals(1080f, layout.width, 0.01f)
        layout.slots.forEach { assertEquals(540f, it.width, 0.01f) }
    }
}
