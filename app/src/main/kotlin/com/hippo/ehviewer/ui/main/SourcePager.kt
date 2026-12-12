package com.hippo.ehviewer.ui.main

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.Sites
import com.hippo.ehviewer.ui.screen.HomePageScreen
import com.hippo.ehviewer.ui.screen.hitomi.HitomiListScreen
import com.hippo.ehviewer.ui.screen.htmanga.HtmangaListScreen
import com.hippo.ehviewer.ui.screen.jm.JmListScreen
import com.hippo.ehviewer.ui.screen.nhentai.NhentaiListScreen
import com.hippo.ehviewer.ui.screen.picacg.PicacgListScreen
import com.hippo.ehviewer.ui.screen.hitomi.HITOMI_MODE_LATEST
import com.hippo.ehviewer.ui.screen.hitomi.HitomiListArgs
import com.hippo.ehviewer.ui.screen.htmanga.HtmangaListArgs
import com.hippo.ehviewer.ui.screen.nhentai.NhentaiListArgs
import com.hippo.ehviewer.ui.screen.picacg.PicacgListArgs
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.launch

/** 标签条上六个源的顺序（也是 pager 的页序）。 */
internal val SOURCE_PAGER_ORDER = intArrayOf(
    Sites.EH,
    Sites.NHENTAI,
    Sites.HITOMI,
    Sites.HTMANGA,
    Sites.JM,
    Sites.PICACG,
)

/**
 * 连页切源的把柄：内容页里的源标签条只认这个，不再直接写 `Settings.contentSource`。
 *
 * [currentSite] 是碰得到 pager 状态的快照读，标签条据此高亮；[switchTo] 让标签点击变成
 * 一次横向滑动，而不是换掉整页。
 */
interface SourcePagerHandle {
    val currentSite: Int
    fun switchTo(site: Int)
}

/** pager 不在时是 null，标签条退回「直接写设置」的老行为（非连页的页面用）。 */
val LocalSourcePager = compositionLocalOf<SourcePagerHandle?> { null }

/**
 * 六个内容源连成一页：左右滑切源，点标签是滑过去，不是新开一页（用户 12-12 的要求）。
 *
 * 每页直接把对应站的列表页整页装进去（各页自带搜索条与顶部标签条），所以切源时
 * 各页自己的滚动位置、列表数据、搜索词都留着，滑回来不重新加载。
 * 只保留当前页与相邻一页，避免六个站同时打网络。
 */
@Composable
fun SourcePager(
    navigator: DestinationsNavigator,
    modifier: Modifier = Modifier,
) {
    val order = SOURCE_PAGER_ORDER
    val initialPage = order.indexOf(Settings.contentSource.value).coerceIn(0, order.lastIndex)
    val pagerState = rememberPagerState(initialPage = initialPage) { order.size }
    val scope = rememberCoroutineScope()
    val handle = remember(pagerState, scope) {
        object : SourcePagerHandle {
            override val currentSite: Int
                get() = order[pagerState.currentPage.coerceIn(0, order.lastIndex)]
            override fun switchTo(site: Int) {
                val index = order.indexOf(site)
                if (index >= 0 && index != pagerState.currentPage) {
                    scope.launch { pagerState.animateScrollToPage(index) }
                }
            }
        }
    }

    // 当前页记进设置：其它地方（详情页默认源、下载、上报）仍按这个值工作。
    // MainActivity 的图起点已经固定成这一页，改设置不会重建 NavHost。
    LaunchedEffect(pagerState.currentPage) {
        val site = order[pagerState.currentPage]
        if (Settings.contentSource.value != site) Settings.contentSource.value = site
    }

    CompositionLocalProvider(LocalSourcePager provides handle) {
        HorizontalPager(
            state = pagerState,
            modifier = modifier.fillMaxSize(),
            // 只保留当前页：六个整页同时组合太重（模拟器上直接 ANR）。
            // 各页的数据在 ViewModel 里、作用域挂在 SourcePagerScreen 这个导航项上，
            // 页面被回收不会丢数据，滑回来不重新请求。
            beyondViewportPageCount = 0,
        ) { page ->
            // 各站的列表页签名都是 AnimatedVisibilityScope 的扩展，这里给一个恒可见的
            // 作用域把它们原样装进来；不做进出场动画，切源只有 pager 自己的位移。
            AnimatedVisibility(
                visible = true,
                enter = EnterTransition.None,
                exit = ExitTransition.None,
            ) {
                when (order[page]) {
                    Sites.NHENTAI -> NhentaiListScreen(navigator = navigator, args = NhentaiListArgs())
                    Sites.HITOMI -> HitomiListScreen(navigator = navigator, args = HitomiListArgs(HITOMI_MODE_LATEST))
                    Sites.HTMANGA -> HtmangaListScreen(navigator = navigator, args = HtmangaListArgs())
                    Sites.JM -> JmListScreen(navigator = navigator)
                    Sites.PICACG -> PicacgListScreen(navigator = navigator, args = PicacgListArgs())
                    else -> HomePageScreen(navigator)
                }
            }
        }
    }
}
