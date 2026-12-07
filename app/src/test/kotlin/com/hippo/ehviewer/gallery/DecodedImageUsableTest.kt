package com.hippo.ehviewer.gallery

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 解码结果可用性。
 *
 * 截断的 jpg 会被 BitmapFactory「宽容地」解成一张空白小图，状态变成 Ready，
 * 界面上是一片白，用户和日志都看不出是坏图。
 */
class DecodedImageUsableTest {
    @Test
    fun normalImageIsUsable() {
        assertTrue(isDecodedImageUsable(1200, 1800))
        assertTrue(isDecodedImageUsable(2, 2))
    }

    @Test
    fun degenerateImageIsNotUsable() {
        assertFalse(isDecodedImageUsable(0, 0))
        assertFalse(isDecodedImageUsable(1, 1))
        assertFalse(isDecodedImageUsable(1, 2000))
        assertFalse(isDecodedImageUsable(2000, 1))
    }
}
