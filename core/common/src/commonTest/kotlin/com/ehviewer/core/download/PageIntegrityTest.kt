package com.ehviewer.core.download

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PageIntegrityTest {

    @Test
    fun exactSizeIsIntact() {
        assertTrue(PageIntegrity.isIntact(1_000L, 1_000L))
    }

    @Test
    fun slightlySmallerStaysIntactWithinTolerance() {
        // 90% 是边界：900/1000 仍然算完好
        assertTrue(PageIntegrity.isIntact(1_000L, 900L))
        assertTrue(PageIntegrity.isIntact(1_000L, 950L))
        // 288/1000 就是截断
        assertFalse(PageIntegrity.isIntact(1_000L, 899L))
    }

    @Test
    fun truncatedFileIsNotIntact() {
        assertFalse(PageIntegrity.isIntact(500_000L, 800L))
    }

    @Test
    fun emptyFileIsNeverIntact() {
        assertFalse(PageIntegrity.isIntact(null, 0L))
        assertFalse(PageIntegrity.isIntact(1_000L, 0L))
    }

    @Test
    fun missingManifestBytesSkipsTheToleranceCheck() {
        // 老清单没有 bytes：只要文件非空就算完好（行为不变）
        assertTrue(PageIntegrity.isIntact(null, 1L))
        assertTrue(PageIntegrity.isIntact(0L, 1L))
    }

    @Test
    fun biggerThanRecordedIsIntact() {
        // 文件被重新压缩变大不算坏（只要没缺）
        assertTrue(PageIntegrity.isIntact(1_000L, 4_000L))
    }
}
