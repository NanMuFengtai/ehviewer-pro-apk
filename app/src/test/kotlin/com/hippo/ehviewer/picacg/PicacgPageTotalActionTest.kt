package com.hippo.ehviewer.picacg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「盘上页数 vs 下载记录页数」的处置规则。
 *
 * 这条规则来自一个真 bug：两话下完卡片写 24P，删掉一话盘上只剩 12 页，卡片还写 24P。
 * 写回动作本身要经过 `DownloadManager`（改 info.pages → 写库 → notifyFlow），
 * 那条链路上任何一步静默失败，界面就会一直停在旧数字上。所以判据抽成纯函数锁住，
 * 失败时至少日志能说明「该写回却没写」。
 */
class PicacgPageTotalActionTest {

    private fun action(leftChapters: Int, diskPages: Int, dbPages: Int, running: Boolean = false) = picacgPageTotalAction(leftChapters, diskPages, dbPages, running)

    @Test
    fun `盘上比记录少时写回`() {
        // 删掉一话：2 话 24 页 → 1 话 12 页，记录还写 24
        assertEquals(PicacgPageTotalAction.WriteBack, action(leftChapters = 1, diskPages = 12, dbPages = 24))
    }

    @Test
    fun `盘上比记录多时也写回`() {
        // 续传/外部拷进来的文件：卡片写着 12P，盘上其实 24 页
        assertEquals(PicacgPageTotalAction.WriteBack, action(leftChapters = 2, diskPages = 24, dbPages = 12))
    }

    @Test
    fun `一致时什么都不做`() {
        assertEquals(PicacgPageTotalAction.Keep, action(leftChapters = 2, diskPages = 24, dbPages = 24))
        // 单话本同理
        assertEquals(PicacgPageTotalAction.Keep, action(leftChapters = 1, diskPages = 12, dbPages = 12))
    }

    @Test
    fun `一话不剩时撤记录`() {
        // 留一条 0P 的下载比「没下过」更让人以为坏了
        assertEquals(PicacgPageTotalAction.DropRecord, action(leftChapters = 0, diskPages = 0, dbPages = 24))
        assertEquals(PicacgPageTotalAction.DropRecord, action(leftChapters = -1, diskPages = 0, dbPages = 0))
    }

    @Test
    fun `话目录还在但页数记成 0 时不改成 0P`() {
        // 清单坏了 / 扫失败：把卡片写成 0P 等于替用户宣布「下载没了」，不如留着异常让人看到
        assertEquals(PicacgPageTotalAction.Keep, action(leftChapters = 1, diskPages = 0, dbPages = 12))
    }

    @Test
    fun `任务在跑时一律不碰页数`() {
        // 下载中的进度条分母归 runner 管，中途改 pages 会让分母跳
        assertEquals(PicacgPageTotalAction.SkipRunning, action(leftChapters = 0, diskPages = 0, dbPages = 24, running = true))
        assertEquals(PicacgPageTotalAction.SkipRunning, action(leftChapters = 1, diskPages = 12, dbPages = 24, running = true))
    }

    @Test
    fun `章节行的整话判据`() {
        assertTrue(PicacgChapterDownload(downloaded = 12, total = 12).complete)
        assertTrue(PicacgChapterDownload(downloaded = 13, total = 12).complete)
        assertFalse(PicacgChapterDownload(downloaded = 11, total = 12).complete)
        // 没下载过（total 0）不算整话，免得计划层跳过它
        assertFalse(PicacgChapterDownload(downloaded = 0, total = 0).complete)
    }
}
