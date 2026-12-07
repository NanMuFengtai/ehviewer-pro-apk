package com.hippo.ehviewer.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 错误页的暗底。
 *
 * 2026-12-08 异常路径审计时发现：坏图（截断的 jpg）让页面进 `PageStatus.Error`，
 * 但文案是白色、又没预览图当底，浅色主题下整个页面一片白，看起来像「卡住了」。
 */
class ErrorBackdropTest {
    @Test
    fun noPreviewNeedsScrim() {
        assertEquals(0.55f, errorBackdropAlpha(hasPreview = false))
    }

    @Test
    fun previewAlreadyHasItsOwnScrim() {
        // PreviewBackdrop 自己有 0.45 的黑，不再叠一层
        assertEquals(0f, errorBackdropAlpha(hasPreview = true))
    }
}
