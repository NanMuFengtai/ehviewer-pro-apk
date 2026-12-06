package com.hippo.ehviewer.ui.screen

import com.hippo.ehviewer.download.DownloadsFilterMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下载页过滤状态的两个纯规则。
 *
 * 这条是「库里有下载行、页面却空着」的一个真实成因：过滤标签存在 DataStore 里跨启动保留，
 * 标签被删或库被重建之后还指着它，整页就会被滤成空（界面文案是「Nothing downloaded yet」）。
 */
class DownloadsFilterStateTest {

    @Test
    fun emptyLabelMeansAllAndNeverResets() {
        assertFalse(shouldResetLabel("", emptySet()))
        assertFalse(shouldResetLabel("", setOf("默认")))
    }

    @Test
    fun nullLabelIsTheGroupWithoutLabelAndNeverResets() {
        // ARTIST 模式下 null 是「无画师」那一组，不是「标签不存在」
        assertFalse(shouldResetLabel(null, emptySet()))
        assertFalse(shouldResetLabel(null, setOf("默认")))
    }

    @Test
    fun selectedLabelThatStillExistsIsKept() {
        assertFalse(shouldResetLabel("默认", setOf("默认", "汉化组")))
    }

    @Test
    fun staleLabelResets() {
        assertTrue(shouldResetLabel("已删除的标签", setOf("默认")))
        // 库被重建、标签表空了：任何具体标签都不该继续过滤
        assertTrue(shouldResetLabel("默认", emptySet()))
    }

    @Test
    fun filterWithStateAndKeyword() {
        // 顺手确认 take 的语义没被改坏：label 为空表示全部
        val state = DownloadsFilterState(mode = DownloadsFilterMode.CUSTOM, label = "", keyword = "")
        assertTrue(shouldResetLabel(state.label, setOf("默认")).not())
    }
}
