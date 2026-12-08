package com.hippo.ehviewer.download.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下载页对账的两半：页数（xP）和已下页数（finished）。
 *
 * `finished` 那半是质检这轮踩出来的：`DOWNLOADS` 表没有 finished 列，重启后组装恒为 0，
 * 盘上明明 18/24 页、卡片却显示「未启动」，「已暂停」那条文案永远走不到。
 *
 * 另一半是启动崩溃：对账走 DropRecord 时会从 `DownloadManager.downloadInfoList` 移除条目，
 * 直接遍历活集合就是 `ConcurrentModificationException`——每启动崩一次、删掉一条孤儿才前进。
 */
class PageReconcileTest {

    private fun plan(chapters: Int, manifest: Int, existing: Int, dbPages: Int, running: Boolean = false) = reconcilePlan(BookScan(chapters = chapters, manifestPages = manifest, existingPages = existing), dbPages, running)

    @Test
    fun `半话中断：重启后算出 18 比 24`() {
        // 第 1 话 12 页下完、第 2 话 6 页：清单 24 页、盘上 18 页
        val p = plan(chapters = 2, manifest = 24, existing = 18, dbPages = 24)
        assertEquals(24, p.totalPages)
        assertEquals("盘上 18 页就该显示 18，不是 0", 18, p.finishedPages)
        assertEquals(PageTotalAction.Keep, p.pageAction)
    }

    @Test
    fun `整本下完之后重启`() {
        val p = plan(chapters = 2, manifest = 24, existing = 24, dbPages = 24)
        assertEquals(24, p.totalPages)
        assertEquals(24, p.finishedPages)
        assertEquals(PageTotalAction.Keep, p.pageAction)
    }

    @Test
    fun `目录被外部删掉：撤记录`() {
        val p = plan(chapters = 0, manifest = 0, existing = 0, dbPages = 24)
        assertEquals(PageTotalAction.DropRecord, p.pageAction)
    }

    @Test
    fun `任务在跑时不碰进度`() {
        // runner 正在写进度，对账去改就是跟它抢
        val p = plan(chapters = 2, manifest = 24, existing = 6, dbPages = 12, running = true)
        assertEquals(PageTotalAction.SkipRunning, p.pageAction)
        assertEquals("-1 = 别动 finished", -1, p.finishedPages)
    }

    @Test
    fun `清单页数和库里不一致：写回并重算进度`() {
        val p = plan(chapters = 1, manifest = 12, existing = 7, dbPages = 24)
        assertEquals(12, p.totalPages)
        assertEquals(7, p.finishedPages)
        assertEquals(PageTotalAction.WriteBack, p.pageAction)
    }

    @Test
    fun `脏账：盘上页数超过清单时夹住`() {
        val p = plan(chapters = 1, manifest = 12, existing = 30, dbPages = 12)
        assertTrue(p.finishedPages <= 30)
        assertEquals(12, p.totalPages)
    }

    @Test
    fun `对账遍历用快照：遍历中删元素不崩`() {
        // 复现启动崩溃：DropRecord 会在回调里删当前集合的元素
        val live = mutableListOf(1, 2, 3, 4)
        val visited = mutableListOf<Int>()
        val handled = forEachSnapshot(live) { item ->
            visited += item
            live.remove(item) // 正是在遍历中改集合
        }
        assertEquals(listOf(1, 2, 3, 4), visited)
        assertEquals(4, handled)
        assertTrue(live.isEmpty())
    }
}
