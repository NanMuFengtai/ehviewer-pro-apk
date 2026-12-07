package com.ehviewer.core.database

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DbImportGuardTest {
    @Test
    fun `比当前版本新的备份直接拒绝`() {
        val decision = DbImportGuard.check(candidateVersion = 28, currentVersion = 27)
        assertTrue(!decision.allowed)
        assertTrue(decision.reason!!.contains("v28"))
        assertTrue(decision.reason!!.contains("v27"))
    }

    @Test
    fun `同版本和旧版本都放行 旧的走迁移链`() {
        assertTrue(DbImportGuard.check(27, 27).allowed)
        assertTrue(DbImportGuard.check(24, 27).allowed)
        assertTrue(DbImportGuard.check(17, 27).allowed)
    }

    @Test
    fun `读不出版本的文件当非法`() {
        assertTrue(!DbImportGuard.check(0, 27).allowed)
        assertTrue(!DbImportGuard.check(-1, 27).allowed)
    }

    @Test
    fun `候选里有的表导完不能是空`() {
        val candidate = mapOf("GALLERIES" to 12, "DOWNLOADS" to 3, "FILTERS" to 0)
        assertEquals(
            listOf("DOWNLOADS", "GALLERIES"),
            DbImportGuard.verifyTables(candidate, mapOf("GALLERIES" to 0, "DOWNLOADS" to 0, "FILTERS" to 5)),
        )
    }

    @Test
    fun `候选为空的表不算失败 当前库更多也不算`() {
        val candidate = mapOf("GALLERIES" to 0, "DOWNLOADS" to 3)
        val current = mapOf("GALLERIES" to 50, "DOWNLOADS" to 9)
        assertTrue(DbImportGuard.verifyTables(candidate, current).isEmpty())
    }
}
