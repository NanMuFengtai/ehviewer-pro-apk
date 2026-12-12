package com.hippo.ehviewer.ui.screen.research

import com.hippo.ehviewer.ui.destinations.SourceResearchScreenDestination
import com.hippo.ehviewer.util.AppLog
import com.ramcosta.composedestinations.navigation.DestinationsNavigator

private const val TAG = "UnifiedSearch"

/**
 * 所有入口共用的一条：搜一个词就去「全部源」结果页（用户 12-12 定的口径：
 * 点搜索就行，不用先挑站）。[origin] 只是结果页里默认高亮哪个源，不限制搜索范围。
 */
fun DestinationsNavigator.openUnifiedSearch(origin: String, query: String) {
    val text = query.trim()
    if (text.isEmpty()) return
    AppLog.i(TAG, "open origin=$origin query=$text")
    navigate(SourceResearchScreenDestination(source = origin, query = text))
}
