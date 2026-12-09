package com.ehviewer.core.download

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 下载队列的状态机（iOS 下载页多选批量用；Android 有自己的下载管理器，暂时不用这份）。
 *
 * 这组用例就是码匠要的五条判据：入队去重、运行中再入队、暂停后继续、失败不阻塞后续、取消清队。
 */
class DownloadQueueTest {

    private fun item(gid: String, site: String = "hitomi", title: String = "t$gid") = QueueItem(site = site, galleryId = gid, title = title)

    private fun state(vararg gids: String) = DownloadQueueState(items = gids.map { item(it) })

    @Test
    fun `入队去重且保持顺序`() {
        val queued = DownloadQueues.enqueue(
            DownloadQueueState(),
            listOf(item("1"), item("2"), item("1")),
        )
        assertEquals(listOf("1", "2"), queued.items.map { it.galleryId })
        assertEquals(2, queued.total)
        assertEquals(2, queued.pending)
        assertEquals(QueueItemStatus.PENDING, queued.items[0].status)
    }

    @Test
    fun `同一 gid 不同站点不算重复`() {
        val queued = DownloadQueues.enqueue(
            DownloadQueueState(),
            listOf(item("999", site = "hitomi"), item("999", site = "picacg")),
        )
        assertEquals(2, queued.total)
        assertEquals(listOf("hitomi:999", "picacg:999"), queued.items.map { it.key })
    }

    @Test
    fun `运行中再入队只追加到队尾`() {
        var s = DownloadQueues.enqueue(state("1", "2"), listOf())
        s = DownloadQueues.startNext(s)
        assertEquals("1", s.running?.galleryId)
        val appended = DownloadQueues.enqueue(s, listOf(item("3")))
        assertEquals(listOf("1", "2", "3"), appended.items.map { it.galleryId })
        // 正在跑的那本不受影响，序号也不跳
        assertEquals("1", appended.running?.galleryId)
        assertEquals(1, appended.runningIndex)
        assertEquals(3, appended.total)
        // 已经在队列里的再加一次不会变成 4 本
        assertEquals(3, DownloadQueues.enqueue(appended, listOf(item("2"))).total)
    }

    @Test
    fun `一本跑完才取下一本`() {
        var s = DownloadQueues.startNext(state("1", "2"))
        assertEquals(1, s.runningIndex)
        // 还在跑的时候再取，不换人
        s = DownloadQueues.startNext(s)
        assertEquals("1", s.running?.galleryId)
        s = DownloadQueues.markDone(s, "hitomi:1")
        assertEquals(1, s.done)
        assertNull(s.running)
        s = DownloadQueues.startNext(s)
        assertEquals("2", s.running?.galleryId)
        assertEquals(2, s.runningIndex)
    }

    @Test
    fun `暂停把在跑的退回排队，继续后从断点接着跑`() {
        var s = DownloadQueues.startNext(state("1", "2"))
        s = DownloadQueues.pause(s)
        assertTrue(s.paused)
        // 「退回排队」：不是失败，也不会丢
        assertNull(s.running)
        assertEquals(2, s.pending)
        assertEquals(0, s.failed)
        // 暂停中取不到下一本
        assertEquals(s, DownloadQueues.startNext(s))
        s = DownloadQueues.resume(s)
        assertFalse(s.paused)
        s = DownloadQueues.startNext(s)
        assertEquals("1", s.running?.galleryId)
        // 第二次尝试：attempts 记成 2，UI 能说「已重试 1 次」
        assertEquals(2, s.running?.attempts)
    }

    @Test
    fun `一本失败不阻塞后面的`() {
        var s = DownloadQueues.startNext(state("1", "2", "3"))
        s = DownloadQueues.markFailed(s, "hitomi:1")
        assertEquals(1, s.failed)
        assertNull(s.running)
        // 队列继续取下一本，不是整队停
        s = DownloadQueues.startNext(s)
        assertEquals("2", s.running?.galleryId)
        s = DownloadQueues.markDone(s, "hitomi:2")
        s = DownloadQueues.startNext(s)
        assertEquals("3", s.running?.galleryId)
        assertEquals(1, s.failed)
        assertEquals(1, s.done)
    }

    @Test
    fun `失败的可重试且重试后回到队尾之前的位置`() {
        var s = DownloadQueues.startNext(state("1", "2"))
        s = DownloadQueues.markFailed(s, "hitomi:1")
        s = DownloadQueues.startNext(s)
        s = DownloadQueues.markDone(s, "hitomi:2")
        assertFalse(s.active)
        val retried = DownloadQueues.retryFailed(s)
        assertEquals(listOf(QueueItemStatus.PENDING, QueueItemStatus.DONE), retried.items.map { it.status })
        assertEquals(1, retried.pending)
        assertTrue(retried.active)
    }

    @Test
    fun `取消清空整队`() {
        var s = DownloadQueues.startNext(state("1", "2"))
        s = DownloadQueues.cancel(s)
        assertEquals(0, s.total)
        assertTrue(s.cancelled)
        assertFalse(s.active)
        // 清空后再入队：cancelled 标记被清掉，可以重新开始
        val again = DownloadQueues.enqueue(s, listOf(item("9")))
        assertFalse(again.cancelled)
        assertEquals(1, again.total)
    }

    @Test
    fun `显示序号跟着处理进度走`() {
        var s = DownloadQueues.startNext(state("1", "2", "3"))
        // 第 1 本在跑：1/3
        assertEquals(1, s.displayIndex)
        assertEquals(1, s.runningIndex)
        s = DownloadQueues.markDone(s, "hitomi:1")
        // 第 2 本开跑：2/3
        s = DownloadQueues.startNext(s)
        assertEquals(2, s.displayIndex)
        s = DownloadQueues.markFailed(s, "hitomi:2")
        s = DownloadQueues.startNext(s)
        assertEquals(3, s.displayIndex)
        s = DownloadQueues.markDone(s, "hitomi:3")
        assertEquals(3, s.displayIndex)
        assertEquals(3, s.processed)
    }

    @Test
    fun `空队列不进运行态`() {
        val empty = DownloadQueueState()
        assertFalse(empty.active)
        assertNull(empty.running)
        assertEquals(0, empty.displayIndex)
        assertEquals(empty, DownloadQueues.startNext(empty))
    }
}
