package com.hippo.ehviewer.sync

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncLogFilesTest {
    private val now = 1_000L * 24 * 3600 * 1000
    private val day = 24L * 3600 * 1000

    private fun tempDir(): File = Files.createTempDirectory("sync-log-files").toFile()

    private fun file(dir: File, name: String, ageMs: Long): File = File(dir, name).apply {
        writeText("x")
        setLastModified(now - ageMs)
    }

    @Test
    fun `超过 7 天的备份和临时文件会被清掉`() {
        val dir = tempDir()
        val oldBak = file(dir, "abc.ops.jsonl.bak", 8 * day)
        val oldTmp = file(dir, "abc.ops.jsonl.tmp", 30 * day)
        val newBak = file(dir, "def.ops.jsonl.bak", 2 * day)

        assertEquals(2, SyncLogFiles.cleanupOrphans(dir, now))

        assertTrue(!oldBak.exists())
        assertTrue(!oldTmp.exists())
        assertTrue("7 天内的备份要留着，设置页还要用它还原", newBak.exists())
    }

    @Test
    fun `活文件一个都不碰`() {
        val dir = tempDir()
        val ops = file(dir, "9b25.ops.jsonl", 90 * day)
        val state = file(dir, "9b25.state.json", 90 * day)

        assertEquals(0, SyncLogFiles.cleanupOrphans(dir, now))

        assertTrue(ops.exists())
        assertTrue(state.exists())
    }

    @Test
    fun `目录不存在时不炸`() {
        assertEquals(0, SyncLogFiles.cleanupOrphans(File(tempDir(), "missing"), now))
    }
}
