package com.hippo.ehviewer.database

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导出文件名和导入确认页的文案。
 *
 * 文案也要测，是因为它决定了用户按不按那个按钮：只写「确定导入吗」的话，
 * 用户不知道这是哪个版本的库、有几条数据，覆盖完才发现不对。
 */
class DbTransferUiTest {
    @Test
    fun exportFileNameHasDateAndTime() {
        assertEquals(
            "ehviewer-20261207-205908.db",
            databaseExportFileName(LocalDateTime.of(2026, 12, 7, 20, 59, 8)),
        )
    }

    @Test
    fun exportFileNamePadsSingleDigitFields() {
        assertEquals(
            "ehviewer-20260101-000102.db",
            databaseExportFileName(LocalDateTime.of(2026, 1, 1, 0, 1, 2)),
        )
    }

    @Test
    fun candidateShowsVersionAndRowCount() {
        val verdict = evaluateImportCandidate(
            ImportCandidateInfo(27, 86, mapOf("GALLERIES" to 65, "HISTORY" to 21)),
            27,
        )
        assertTrue(verdict.allowed)
        assertEquals("来自 v27 的备份", verdict.title)
        assertEquals("共 86 条记录", verdict.detail)
    }

    @Test
    fun newerBackupIsRejectedAndSaysBothVersions() {
        val verdict = evaluateImportCandidate(ImportCandidateInfo(99, 86, emptyMap()), 27)
        assertFalse(verdict.allowed)
        assertTrue("要说清是 v99", verdict.detail.contains("v99"))
        assertTrue("要说清当前只到 v27", verdict.detail.contains("v27"))
        assertTrue("要给下一步：先升级 App", verdict.detail.contains("更新到"))
    }

    @Test
    fun unreadableSchemaVersionIsRejected() {
        val verdict = evaluateImportCandidate(ImportCandidateInfo(0, 0, emptyMap()), 27)
        assertFalse(verdict.allowed)
        assertTrue("要给下一步：换个文件", verdict.detail.contains("换一个"))
    }

    @Test
    fun emptyButRecentBackupWarnsAboutDataLoss() {
        val verdict = evaluateImportCandidate(ImportCandidateInfo(27, 0, emptyMap()), 27)
        assertTrue("版本合法所以放行", verdict.allowed)
        assertTrue("但要提醒这是空库", verdict.detail.contains("空库"))
    }
}
