package com.hippo.ehviewer.ui.reader

import com.ehviewer.core.reader.AutoNextChapterState
import com.ehviewer.core.reader.autoNextChapterEvaluate
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * core 的自动衔接状态机（`com.ehviewer.core.reader.AutoNextChapter`）和 app 侧旧的
 * `shouldAutoAdvanceChapter` **结论一致**。
 *
 * 状态机本体和它的十来个用例已经搬进 core（两端共用）；这条必须留在 app，
 * 因为 `shouldAutoAdvanceChapter` 是 Android 阅读器的旧判据、依赖 `lastPagerIndex`。
 * 两处判据是同一套语义，改一个忘了另一个的代价是「浮层出现但永远不跳」。
 */
class AutoNextChapterConsistencyTest {

    @Test
    fun `与 shouldAutoAdvanceChapter 结论一致`() {
        val cases = listOf(
            listOf(true, false, true, true, false),
            listOf(true, true, true, true, false),
            listOf(true, false, false, true, false),
            listOf(false, false, true, true, false),
            listOf(true, false, true, false, false),
            listOf(true, false, true, true, true),
        )
        cases.forEach { (enabled, webtoon, hasNext, atEnd, appBar) ->
            val state = autoNextChapterEvaluate(
                state = AutoNextChapterState(),
                enabled = enabled,
                webtoon = webtoon,
                hasNextChapter = hasNext,
                atEnd = atEnd,
                appBarVisible = appBar,
            )
            val legacy = !appBar && shouldAutoAdvanceChapter(
                enabled = enabled,
                webtoon = webtoon,
                hasNextChapter = hasNext,
                currentPage = if (atEnd) 2 else 1,
                pageCount = 3,
                twoPage = null,
            )
            assertEquals("参数=$enabled/$webtoon/$hasNext/$atEnd/$appBar", legacy, state.running)
        }
    }
}
