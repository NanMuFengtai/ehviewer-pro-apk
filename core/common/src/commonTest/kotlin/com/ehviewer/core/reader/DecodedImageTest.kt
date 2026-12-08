package com.ehviewer.core.reader

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DecodedImageTest {

    @Test
    fun normalPageIsUsable() {
        assertTrue(DecodedImage.isUsable(1200, 1800))
        assertTrue(DecodedImage.isUsable(2, 2))
    }

    @Test
    fun oneByOneIsRejected() {
        // 截断的 jpg 常见退化：解出 1×1，不能当成功
        assertFalse(DecodedImage.isUsable(1, 1))
        assertFalse(DecodedImage.isUsable(1, 800))
        assertFalse(DecodedImage.isUsable(800, 1))
    }

    @Test
    fun hugeDimensionsAreRejectedBeforeDecoding() {
        assertFalse(DecodedImage.isUsable(10_000, 10_000))
        assertFalse(DecodedImage.isUsable(30_000, 100))
    }

    @Test
    fun longStripStaysUsable() {
        // 条漫的长条：单边可以很长，只要总像素没超
        assertTrue(DecodedImage.isUsable(1200, 12_000))
    }
}
