package com.hippo.ehviewer.picacg

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 删掉某一话之后的处置规则。
 *
 * 这条规则决定「删到一话不剩」时是留下一条空下载、还是把整条记录撤掉。
 * 两种做法在界面上差别很大：留空记录的话卡片还在、点进去是空目录、阅读器打不开，
 * 用户会以为库坏了；所以它值得被锁住。
 */
class PicacgChapterDeleteOutcomeTest {

    @Test
    fun remainingChaptersRefreshPageTotal() {
        assertEquals(PicacgChapterDeleteOutcome.RefreshPageTotal, picacgChapterDeleteOutcome(1))
        assertEquals(PicacgChapterDeleteOutcome.RefreshPageTotal, picacgChapterDeleteOutcome(2))
        assertEquals(PicacgChapterDeleteOutcome.RefreshPageTotal, picacgChapterDeleteOutcome(12))
    }

    @Test
    fun noChapterLeftDropsTheWholeDownloadRecord() {
        assertEquals(PicacgChapterDeleteOutcome.RemoveDownloadRecord, picacgChapterDeleteOutcome(0))
    }

    @Test
    fun negativeCountIsTreatedAsNothingLeft() {
        // 扫描失败时调用方可能拿到 -1 之类的值，按「没有剩下」处理，别留一条空记录
        assertEquals(PicacgChapterDeleteOutcome.RemoveDownloadRecord, picacgChapterDeleteOutcome(-1))
    }
}
