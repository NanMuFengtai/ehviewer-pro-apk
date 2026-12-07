package com.ehviewer.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/**
 * 本机日志的并发写一致性。
 *
 * 一次同步要几十秒（2.4MB 日志来回搬），这期间另一个进程可能往同一个
 * `<deviceId>.ops.jsonl` 追加 op。`saveOps` 是整份覆盖，所以「落盘前对账」
 * 是这层唯一的防线——这些用例钉的就是它。
 */
class SyncLocalLogTest {
    private val deviceId = "devA"
    private val now = 1_000L

    /** ops 可随时改，模拟「另一个进程往同一个文件里追加」。 */
    private class FakeStore(var ops: List<SyncOp> = emptyList()) : SyncLogStore {
        var saves = 0
        var lastSaved: List<SyncOp> = emptyList()

        override suspend fun loadOps(deviceId: String): List<SyncOp> = ops

        override suspend fun saveOps(deviceId: String, ops: List<SyncOp>) {
            this.ops = ops
            lastSaved = ops
            saves++
        }

        override suspend fun loadState(deviceId: String): Map<String, String> = emptyMap()

        override suspend fun saveState(deviceId: String, state: Map<String, String>) = Unit
    }

    private class FakeSource(
        private val data: Map<String, Map<String, Map<String, Any?>>>,
    ) : SyncSource {
        override suspend fun snapshot(entity: String): Map<String, Map<String, Any?>> = data[entity].orEmpty()
    }

    private fun op(seq: Long, title: String, dev: String = deviceId) = SyncOp(
        seq = seq,
        dev = dev,
        ts = now,
        e = SyncEntity.GALLERY,
        k = gallerySyncKey("eh", 100),
        op = SyncOpType.SET,
        d = SyncLocalLog.toJsonObject(mapOf("title" to title)),
    )

    private fun library(title: String): FakeSource = FakeSource(
        mapOf(
            SyncEntity.GALLERY to mapOf(
                syncSlot(SyncEntity.GALLERY, "eh", 100) to mapOf("title" to title),
            ),
        ),
    )

    private val options = SyncOptions(entities = listOf(SyncEntity.GALLERY))

    @Test
    fun `同步期间外部追加的 op 不会被整份覆盖`() = runTest {
        val external = op(50, "外部脚本写的", dev = "devA")
        val store = FakeStore(ops = emptyList())
        val log = SyncLocalLog(store)

        // 先把内存缓存建立起来（真实路径：同步开始时读一次文件）
        assertTrue(log.allOps(deviceId).isEmpty())

        // 同步跑着的这几十秒里，另一个进程往文件尾部追加了一条
        store.ops = listOf(external)

        // 本机这时有新变更，要落盘
        val newOps = log.collectLocalChanges(library("本机的"), options, deviceId, knownMaxSeq = 0, now = now)
        assertEquals(1, newOps.size)

        val saved = store.lastSaved.map { it.seq to it.dev }.toSet()
        assertTrue((50L to "devA") in saved, "外部追加的那条被抹掉了：$saved")
        assertEquals(2, store.lastSaved.size, "本地新 op + 外部 op")
    }

    @Test
    fun `外部追加的大 seq 会让新 op 继续往后排`() = runTest {
        val store = FakeStore(ops = emptyList())
        val log = SyncLocalLog(store)
        assertTrue(log.allOps(deviceId).isEmpty())
        store.ops = listOf(op(100, "外部脚本写的"))

        // knownMaxSeq 还是 0：如果先算 seq 再对账，新 op 会拿到 1，永久排在外部那条前面
        val newOps = log.collectLocalChanges(library("本机的"), options, deviceId, knownMaxSeq = 0, now = now)
        assertEquals(101, newOps.single().seq)
        assertTrue(store.lastSaved.any { it.seq == 100L }, "外部那条仍要在盘上")
    }

    @Test
    fun `对账是幂等的，同一批外部 op 不会并两次`() = runTest {
        val store = FakeStore(ops = emptyList())
        val log = SyncLocalLog(store)
        assertTrue(log.allOps(deviceId).isEmpty())
        store.ops = listOf(op(100, "外部脚本写的"))

        log.collectLocalChanges(library("第一版"), options, deviceId, knownMaxSeq = 0, now = now)
        assertEquals(1, store.lastSaved.count { it.seq == 100L })

        log.collectLocalChanges(library("第二版"), options, deviceId, knownMaxSeq = 200, now = now)
        assertEquals(1, store.lastSaved.count { it.seq == 100L }, "第二次不该把同一条外部 op 再并一遍")
        assertEquals(3, store.lastSaved.size, "外部 1 + 第一版 1 + 第二版 1")
    }

    @Test
    fun `落盘顺序按 seq 和 dev 排好`() = runTest {
        val store = FakeStore(ops = emptyList())
        val log = SyncLocalLog(store)
        assertTrue(log.allOps(deviceId).isEmpty())
        // 外部追加的几条乱序（多进程各写各的）
        store.ops = listOf(op(30, "c", dev = "devB"), op(20, "b", dev = "devC"), op(20, "a", dev = "devB"))

        log.collectLocalChanges(library("本机的"), options, deviceId, knownMaxSeq = 0, now = now)
        val seqs = store.lastSaved.map { it.seq to it.dev }
        assertEquals(seqs.sortedWith(compareBy({ it.first }, { it.second })), seqs)
    }

    @Test
    fun `absorb 之前也先对账，外部 op 不会被远端并回覆盖`() = runTest {
        val store = FakeStore(ops = emptyList())
        val log = SyncLocalLog(store)
        assertTrue(log.allOps(deviceId).isEmpty())
        store.ops = listOf(op(10, "外部脚本写的"))

        // 远端比本地多（本地被截断的场景），absorb 会整份重写本机文件
        val added = log.absorb(deviceId, listOf(op(200, "远端捡回来的", dev = "devA")))
        assertEquals(1, added)
        val seqs = store.lastSaved.map { it.seq }.toSet()
        assertEquals(setOf(10L, 200L), seqs, "外部那条不能被 absorb 的整份写抹掉")
    }
}
