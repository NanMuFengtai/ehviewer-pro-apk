package com.hippo.ehviewer.ui.main

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource

/**
 * 往下滑时把搜索条与源标签条一起收起的位移状态。
 *
 * E 站的列表页早就有这套逻辑（写在 GalleryListScreen 里），其它五个源的列表页从来没有，
 * 所以之前只有 E 站会「收搜索条、留标签条」。这里抽成一份，五个页共用：
 * 滚动时算出一个 -topPaddingPx..0 的偏移，搜索条和标签条都吃同一个值，一整块滑出去。
 */
class SearchBarScrollHideState {
    /** 0 = 完全展开；-topPaddingPx = 完全收起。 */
    var offsetY by mutableIntStateOf(0)
        internal set

    /** 顶部占位高度（状态栏 + 搜索条 + 标签条），由页面拿到 contentPadding 后回填。 */
    internal var topPaddingPx by mutableIntStateOf(0)

    internal val connection = object : NestedScrollConnection {
        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset {
            val dy = -consumed.y
            if (dy != 0f && topPaddingPx > 0) {
                offsetY = (offsetY - dy.toInt()).coerceIn(-topPaddingPx, 0)
            }
            return Offset.Zero
        }
    }

    fun updateTopPadding(px: Int) {
        if (px != topPaddingPx) topPaddingPx = px
    }
}

@Composable
fun rememberSearchBarScrollHide(): SearchBarScrollHideState = remember { SearchBarScrollHideState() }
