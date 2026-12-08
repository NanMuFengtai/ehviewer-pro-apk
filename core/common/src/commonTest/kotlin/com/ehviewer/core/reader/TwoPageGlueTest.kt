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

    // ---------- 尺寸 → 宽高比（iOS 从解码结果取，不从清单猜） ----------

    @Test
    fun `像素尺寸换算宽高比`() {
        assertEquals(0.7105f, TwoPageGlue.aspectOf(1080, 1520)!!, 0.001f)
        assertEquals(1.5428f, TwoPageGlue.aspectOf(1080, 700)!!, 0.001f)
        assertEquals(2.126f, TwoPageGlue.aspectOf(1080, 508)!!, 0.001f)
    }

    @Test
    fun `尺寸无效时拿不到宽高比`() {
        listOf(
            0 to 1520,
            1080 to 0,
            -1080 to 1520,
            1080 to -1,
            // 1×100000 这种长条：比例 1e-5，超出合理范围
            1 to 100000,
            // 100000×1 同理
            100000 to 1,
        ).forEach { (w, h) ->
            assertEquals(null, TwoPageGlue.aspectOf(w, h), "size=$w x $h")
        }
    }

    /**
     * iPhone 竖屏（1206 px 宽、阅读区约 2100 px 高）下，哪些混比例对**能贴**、哪些按规则回退。
     *
     * 这条是实拍选图的依据：码匠举例的 1080×1520 + 1080×508 在这块视口里会回退——
     * 等高一算，窄的那页只剩屏宽的 25%，低于 28% 的下限（Android 同一条规则）。
     * 所以实拍用 1080×1520 + 1080×700（窄页 31.5%），另留一条 508 的对子专门验回退。
     */
    @Test
    fun `iPhone 视口下混比例对的能贴与回退`() {
        val viewportW = 1206f
        val viewportH = 2100f
        // 能贴：1080x1520（0.7105）+ 1080x700（1.5428）
        val gluedLayout = glued(
            TwoPageGlue.compute(
                viewportW,
                viewportH,
                listOf(TwoPageGlue.aspectOf(1080, 1520), TwoPageGlue.aspectOf(1080, 700)),
            ),
        )
        assertEquals(gluedLayout.slots[0].height, gluedLayout.slots[1].height, 0.01f)
        assertEquals(viewportW, gluedLayout.width, 0.5f)
        // 高度受屏宽限制：1206 / 2.2533 ≈ 535.2
        assertEquals(535.2f, gluedLayout.height, 0.5f)
        // 窄页 380 / 屏宽 = 31.5%，高于 28% 下限
        assertTrue(gluedLayout.slots[0].width / viewportW > TwoPageGlue.MIN_SLOT_FRACTION)

        // 回退：把 700 换成 508（2.126），窄页只剩 25%
        val fallback = TwoPageGlue.compute(
            viewportW,
            viewportH,
            listOf(TwoPageGlue.aspectOf(1080, 1520), TwoPageGlue.aspectOf(1080, 508)),
        )
        assertEquals(TwoPageGlueLayout.HalfAndHalf, fallback)
    }
}
