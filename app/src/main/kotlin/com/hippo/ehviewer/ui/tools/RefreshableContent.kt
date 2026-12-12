package com.hippo.ehviewer.ui.tools

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 列表页的下拉刷新容器。
 *
 * 为什么不用 `isRefreshing = vm.loading` 直接接：几个源（hitomi / htmanga / picacg）的 `reload()`
 * 会先把 `items` 清空再拉，卡片的「加载中」和下拉指示器语义不同；而且未登录时 `reload()`
 * 可能直接返回、`loading` 根本不翻转，指示器就会一直转。
 *
 * 这里的做法：下拉后先等「加载真的开始」（最多 800ms），确认开始了就等它结束再收指示器；
 * 800ms 内都没开始（比如未登录直接返回），立刻收起，不让用户对着一个永远转的圈。
 */
@Composable
fun RefreshableContent(
    isLoading: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    var refreshing by remember { mutableStateOf(false) }

    LaunchedEffect(refreshing) {
        if (!refreshing) return@LaunchedEffect
        val started = withTimeoutOrNull(REFRESH_START_TIMEOUT_MS) {
            snapshotFlow { isLoading }.first { it }
        }
        if (started == null) {
            refreshing = false
            return@LaunchedEffect
        }
        snapshotFlow { isLoading }.first { !it }
        refreshing = false
    }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            refreshing = true
            onRefresh()
        },
        modifier = modifier,
    ) {
        content()
    }
}

private const val REFRESH_START_TIMEOUT_MS = 800L
