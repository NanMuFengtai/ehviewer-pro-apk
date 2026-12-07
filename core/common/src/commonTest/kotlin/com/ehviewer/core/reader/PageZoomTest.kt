package com.ehviewer.core.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PageZoomTest {

    private fun zoom(scale: Float) = PageZoom(scale = scale)

    @Test
    fun scaleIsClampedBetweenOneAndFour() {
        assertEquals(PageZoom.MIN_SCALE, PageZoomRules.clampScale(0.2f))
        assertEquals(PageZoom.MAX_SCALE, PageZoomRules.clampScale(9f))
        assertEquals(2f, PageZoomRules.clampScale(2f))
    }

    @Test
    fun zoomInKeepsOffsetInsideBounds() {
        // 1000 宽的 viewport、放大到 2x：每边最多平移 (2-1)/2*1000 = 500
        val result = PageZoomRules.apply(
            current = PageZoom.NONE,
            panX = 900f,
            panY = -900f,
            zoomChange = 2f,
            viewportWidth = 1000f,
            viewportHeight = 2000f,
        )
        assertEquals(2f, result.scale)
        // x 超界被夹到 500；y 的边界是 (2-1)/2*2000 = 1000，900 没超，原样保留
        assertEquals(500f, result.offsetX)
        assertEquals(-900f, result.offsetY)
    }

    @Test
    fun panIsClampedAtEdges() {
        val zoomed = PageZoom(scale = 2f, offsetX = 400f, offsetY = 0f)
        val result = PageZoomRules.apply(
            current = zoomed,
            panX = 900f,
            panY = 0f,
            zoomChange = 1f,
            viewportWidth = 1000f,
            viewportHeight = 2000f,
        )
        assertEquals(500f, result.offsetX)
    }

    @Test
    fun zoomBackToOneClearsOffset() {
        val zoomed = PageZoom(scale = 2f, offsetX = 300f, offsetY = -200f)
        val result = PageZoomRules.apply(
            current = zoomed,
            panX = 0f,
            panY = 0f,
            zoomChange = 0.4f,
            viewportWidth = 1000f,
            viewportHeight = 2000f,
        )
        assertEquals(PageZoom.NONE, result)
    }

    @Test
    fun panIgnoresMovementWhenNotZoomed() {
        val result = PageZoomRules.apply(
            current = PageZoom.NONE,
            panX = 120f,
            panY = 40f,
            zoomChange = 1f,
            viewportWidth = 1000f,
            viewportHeight = 2000f,
        )
        assertEquals(PageZoom.NONE, result)
    }

    @Test
    fun doubleTapTogglesBetweenOneAndTwoPointFive() {
        val zoomed = PageZoomRules.doubleTap(PageZoom.NONE)
        assertEquals(PageZoom.DOUBLE_TAP_SCALE, zoomed.scale)
        assertTrue(zoomed.zoomed)

        val restored = PageZoomRules.doubleTap(zoomed)
        assertEquals(PageZoom.NONE, restored)
        assertFalse(restored.zoomed)
    }

    @Test
    fun zoomedSuppressesPageTurnEvenAtEdge() {
        val atEdge = PageZoom(scale = 2f, offsetX = 500f, offsetY = 0f)
        assertTrue(PageZoomRules.suppressesPageTurn(atEdge))
        assertTrue(PageZoomRules.suppressesPageTurn(PageZoom(scale = 1.5f)))
        assertFalse(PageZoomRules.suppressesPageTurn(PageZoom.NONE))
    }

    @Test
    fun resetGoesBackToOne() {
        assertEquals(PageZoom.NONE, PageZoomRules.reset())
    }

    @Test
    fun maxOffsetIsZeroWhenNotZoomed() {
        assertEquals(0f, PageZoomRules.maxOffset(1f, 1000f))
        assertEquals(0f, PageZoomRules.maxOffset(0.9f, 1000f))
        assertEquals(500f, PageZoomRules.maxOffset(2f, 1000f))
    }

    @Test
    fun zoomOutBelowOneIsTreatedAsReset() {
        val result = PageZoomRules.apply(
            current = PageZoom(scale = 1.2f, offsetX = 20f, offsetY = 0f),
            panX = 0f,
            panY = 0f,
            zoomChange = 0.5f,
            viewportWidth = 1000f,
            viewportHeight = 2000f,
        )
        assertEquals(PageZoom.NONE, result)
    }
}
