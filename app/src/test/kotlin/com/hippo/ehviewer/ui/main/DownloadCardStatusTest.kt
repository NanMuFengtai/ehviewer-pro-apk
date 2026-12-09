package com.hippo.ehviewer.ui.main

import com.ehviewer.core.database.model.DownloadInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 卡片「已暂停 · 18/24」的判据。
 *
 * 质检 5554 上抓到的两条：数据是对的（盘上 18/24 页），但卡片首帧显示 Idle、
 * 而且就算更新了也只有「已暂停」两个字、没有进度。这里先把「什么时候算已暂停、
 * 显示多少」钉死，展示层只负责拼字符串。
 */
class DownloadCardStatusTest {

    private val none = DownloadInfo.STATE_NONE

    @Test
    fun `一页没下时就是未启动`() {
        assertNull(downloadPausedProgress(none, finished = 0, pages = 24))
    }

    @Test
    fun `下了一半算已暂停，带进度`() {
        val paused = downloadPausedProgress(none, finished = 18, pages = 24)
        assertEquals(18, paused?.finished)
        assertEquals(24, paused?.pages)
    }

    @Test
    fun `满页但没结算也算停下来，显示 24 比 24`() {
        // 杀在最后一页之后：任务没结算成 FINISH，但盘上确实齐了
        val paused = downloadPausedProgress(none, finished = 24, pages = 24)
        assertEquals(24, paused?.finished)
        assertEquals(24, paused?.pages)
    }

    @Test
    fun `页数未知时不硬拼分数`() {
        assertNull(downloadPausedProgress(none, finished = 3, pages = 0))
    }

    @Test
    fun `真正在跑或已完成时不走这条`() {
        assertNull(downloadPausedProgress(DownloadInfo.STATE_DOWNLOAD, finished = 18, pages = 24))
        assertNull(downloadPausedProgress(DownloadInfo.STATE_FINISH, finished = 24, pages = 24))
        assertNull(downloadPausedProgress(DownloadInfo.STATE_FAILED, finished = 18, pages = 24))
    }
}
