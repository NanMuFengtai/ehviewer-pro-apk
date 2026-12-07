package com.hippo.ehviewer.sync

import com.ehviewer.core.sync.SyncCodec
import com.ehviewer.core.sync.SyncOp
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 本机日志落盘：原子替换 + 无残留。
 *
 * 这份文件是同步的「真相源」，写到一半被杀会留下半份 JSONL——下次同步会把它
 * 当作「本地丢了尾部」，反过来去远端捡一遍。所以这里必须整份换、不能原地截断写。
 */
class FileSyncLogStoreTest {
    private fun tempDir(): File = Files.createTempDirectory("synclog-test").toFile()

    private fun op(seq: Long, title: String) = SyncOp(
        seq = seq,
        dev = "devA",
        ts = 1_000,
        e = "gallery",
        k = "eh:100",
        op = "set",
        d = com.ehviewer.core.sync.SyncLocalLog.toJsonObject(mapOf("title" to title)),
    )

    @Test
    fun `保存后读回内容一致且不留临时文件`() = runBlocking {
        val dir = tempDir()
        try {
            val store = FileSyncLogStore(dir)
            val ops = listOf(op(1, "一"), op(2, "二"))
            store.saveOps("devA", ops)

            assertEquals(SyncCodec.encodeAll(ops), store.opsFileFor("devA").readText())
            assertEquals(ops.size, store.loadOps("devA").size)
            val leftovers = dir.listFiles().orEmpty().map { it.name }.filter { it.endsWith(".tmp") }
            assertTrue("落盘后不该留 .tmp：$leftovers", leftovers.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `文件已存在时整份替换而不是追加`() = runBlocking {
        val dir = tempDir()
        try {
            val store = FileSyncLogStore(dir)
            store.saveOps("devA", listOf(op(1, "一"), op(2, "二")))
            store.saveOps("devA", listOf(op(3, "三")))

            val back = store.loadOps("devA")
            assertEquals(1, back.size)
            assertEquals(3, back.single().seq)
            assertTrue("旧内容不该残留", !store.opsFileFor("devA").readText().contains("\"title\":\"一\""))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `残留的坏临时文件不影响读取和下一次保存`() = runBlocking {
        val dir = tempDir()
        try {
            val store = FileSyncLogStore(dir)
            store.saveOps("devA", listOf(op(1, "一")))
            // 上一次写到一半被杀：半条 JSON 留在 .tmp 里
            File(dir, "devA.ops.jsonl.tmp").writeText("{\"seq\":2,\"dev\":\"devA\"}} 半行")

            assertEquals("读只看活文件，不碰 .tmp", 1, store.loadOps("devA").size)
            store.saveOps("devA", listOf(op(1, "一"), op(2, "二")))
            assertEquals(2, store.loadOps("devA").size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `文件不存在时读回空列表`() = runBlocking {
        val dir = tempDir()
        try {
            assertTrue(FileSyncLogStore(dir).loadOps("nobody").isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
