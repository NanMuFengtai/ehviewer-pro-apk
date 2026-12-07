package com.hippo.ehviewer.export

import com.ehviewer.core.export.ExportReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 失败原因 → 下一步。
 *
 * 测这个是因为四种失败的下一步完全不同：磁盘满去清空间、目录没了去重选位置、
 * 源图缺了去重新下载。全都写「导出失败」的话，用户只能瞎试。
 */
class ExportFailureGuideTest {
    @Test
    fun noSpaceTellsUserToFreeSpace() {
        assertTrue(ExportFailureGuide.nextStep(ExportReason.NO_SPACE).contains("清理"))
    }

    @Test
    fun targetUnavailableTellsUserToPickAnotherLocation() {
        val step = ExportFailureGuide.nextStep(ExportReason.TARGET_UNAVAILABLE)
        // 原因里已经有「请重新选择位置」，这一步只负责说去哪儿点
        assertTrue("要给出具体入口", step.contains("其他位置"))
    }

    @Test
    fun missingSourceTellsUserToRedownload() {
        assertTrue(ExportFailureGuide.nextStep(ExportReason.NO_SOURCE).contains("重新下载"))
    }

    @Test
    fun targetWritePointsAtTheDirectory() {
        assertTrue(ExportFailureGuide.nextStep(ExportReason.TARGET_WRITE).contains("目录"))
    }

    @Test
    fun everyKnownReasonHasItsOwnNextStep() {
        val known = listOf(
            ExportReason.NO_SOURCE,
            ExportReason.NO_DIRNAME,
            ExportReason.IO_READ,
            ExportReason.TARGET_WRITE,
            ExportReason.TARGET_UNAVAILABLE,
            ExportReason.NO_SPACE,
            ExportReason.CANCELLED,
            ExportReason.SKIPPED_EXISTS,
        )
        val steps = known.map { ExportFailureGuide.nextStep(it) }
        assertTrue("每条都要有文案", steps.none { it.isBlank() })
        assertEquals("四种关键失败不能共用一句话", known.size, steps.toSet().size)
    }

    @Test
    fun describeCarriesBothReasonAndNextStep() {
        val line = ExportFailureGuide.describe(ExportReason.NO_SPACE)
        assertTrue("要带原因", line.startsWith(ExportReason.NO_SPACE))
        assertTrue("要带下一步", line.contains("清理"))
    }

    @Test
    fun unknownReasonStillHasAFallback() {
        assertTrue(ExportFailureGuide.nextStep("某个没见过的原因").isNotBlank())
    }
}
