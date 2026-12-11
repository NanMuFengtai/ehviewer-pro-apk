package com.hippo.ehviewer.ui.reader

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * harness 快照的一行文本。
 *
 * 2026-12-07 的教训是「快照里的模式在读的时候被固化成旧值」，导致「改设置不生效」被误判。
 * 这里钉住的是快照**必须把每个字段都打出来**——以后加字段忘了加，判读日志的人就会
 * 少一个可用信号。
 */
class ReaderHarnessSnapshotTest {
    private val snapshot = ReaderHarnessSnapshot(
        chapterIndex = 1,
        chapterCount = 2,
        chapterTitle = "测试多话本 第二话",
        screen = 1,
        screenCount = 3,
        atEnd = false,
        appBarVisible = false,
        countdownMs = 0,
        fired = false,
        cancelReason = null,
        readingMode = "TWO_PAGE",
        savedPage = 1,
        brightness = 0.9f,
        quickBar = "visible:favorite:on:sel",
    )

    @Test
    fun formatCarriesEveryField() {
        val line = snapshot.format()
        listOf(
            "chapter=2/2",
            "title=测试多话本 第二话",
            "screen=2/3",
            "atEnd=false",
            "appBar=false",
            "countdown=0ms",
            "fired=false",
            "reason=-",
            "mode=TWO_PAGE",
            "savedPage=2",
            "brightness=0.9",
            "quickBar=visible:favorite:on:sel",
        ).forEach { field ->
            assertTrue("缺少 $field: $line", line.contains(field))
        }
    }

    @Test
    fun missingTitleFallsBackToDash() {
        val line = snapshot.copy(chapterTitle = "").format()
        assertTrue(line.contains("title=-"))
    }
}
