package com.hippo.ehviewer.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderBrightnessTest {
    @Test
    fun disabledMeansFollowSystem() {
        assertNull(readerBrightnessOverride(enabled = false, percent = 50))
    }

    @Test
    fun zeroPercentFollowsSystem() {
        assertNull(readerBrightnessOverride(enabled = true, percent = READER_BRIGHTNESS_FOLLOW_SYSTEM))
    }

    @Test
    fun percentMapsToOneHundredth() {
        assertEquals(0.01f, readerBrightnessOverride(enabled = true, percent = 1)!!, 0.0001f)
        assertEquals(0.5f, readerBrightnessOverride(enabled = true, percent = 50)!!, 0.0001f)
        assertEquals(1f, readerBrightnessOverride(enabled = true, percent = 100)!!, 0.0001f)
    }

    @Test
    fun overHundredClampsToOne() {
        assertEquals(1f, readerBrightnessOverride(enabled = true, percent = 150)!!, 0.0001f)
    }

    @Test
    fun negativePercentFollowsSystemInsteadOfBlackScreen() {
        assertNull(readerBrightnessOverride(enabled = true, percent = -30))
    }

    @Test
    fun dragUpBrightens() {
        // 往上滑 100px（占总高 1000px 的 10%）→ 亮 10 个百分点
        assertEquals(60, readerBrightnessAfterDrag(startPercent = 50, totalDy = -100f, heightPx = 1000f))
    }

    @Test
    fun dragDownDims() {
        assertEquals(40, readerBrightnessAfterDrag(startPercent = 50, totalDy = 100f, heightPx = 1000f))
    }

    @Test
    fun fullHeightDragChangesHundredPoints() {
        assertEquals(100, readerBrightnessAfterDrag(startPercent = 1, totalDy = -1000f, heightPx = 1000f))
        assertEquals(1, readerBrightnessAfterDrag(startPercent = 100, totalDy = 1000f, heightPx = 1000f))
    }

    @Test
    fun dragNeverGoesBlack() {
        // 起点 5%，再往下滑 3 屏也只能到底 1%
        assertEquals(1, readerBrightnessAfterDrag(startPercent = 5, totalDy = 3000f, heightPx = 1000f))
    }

    @Test
    fun dragNeverExceedsHundred() {
        assertEquals(100, readerBrightnessAfterDrag(startPercent = 95, totalDy = -3000f, heightPx = 1000f))
    }

    @Test
    fun zeroHeightFallsBackToClampedStart() {
        assertEquals(1, readerBrightnessAfterDrag(startPercent = 0, totalDy = -100f, heightPx = 0f))
        assertEquals(100, readerBrightnessAfterDrag(startPercent = 200, totalDy = -100f, heightPx = 0f))
    }

    @Test
    fun legacyPositiveValueMovesOverAsIs() {
        assertEquals(73, legacyBrightnessToNew(73))
    }

    @Test
    fun legacyNegativeDimmingBecomesOnePercent() {
        // 旧版 -75..-1 靠黑蒙层压暗，新版没有蒙层了，折成窗口最低亮度 1%
        assertEquals(1, legacyBrightnessToNew(-30))
        assertEquals(1, legacyBrightnessToNew(-75))
    }

    @Test
    fun legacyZeroStaysFollowSystem() {
        assertEquals(READER_BRIGHTNESS_FOLLOW_SYSTEM, legacyBrightnessToNew(0))
    }

    @Test
    fun legacyAboveHundredClampsToHundred() {
        assertEquals(100, legacyBrightnessToNew(101))
    }
}
