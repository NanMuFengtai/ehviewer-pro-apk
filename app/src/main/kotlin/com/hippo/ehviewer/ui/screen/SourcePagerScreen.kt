package com.hippo.ehviewer.ui.screen

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.runtime.Composable
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.main.SourcePager
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator

/**
 * 主内容页：六个源连成一条可左右滑的页面。
 *
 * 原来是「一个源一个目的地」，切源等于整页换掉；现在所有源都在这一页里，切源只有位移。
 * 这一页同时是 NavHost 的起点，切源不再触发图重建。
 */
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.SourcePagerScreen(navigator: DestinationsNavigator) = Screen(navigator) {
    SourcePager(navigator = navigator)
}
