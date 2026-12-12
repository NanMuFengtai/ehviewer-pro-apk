package com.hippo.ehviewer.ui.main

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.Sites
import com.hippo.ehviewer.ui.LocalNavDrawerState
import com.hippo.ehviewer.ui.screen.HomePageScreen
import com.hippo.ehviewer.ui.screen.hitomi.HITOMI_MODE_LATEST
import com.hippo.ehviewer.ui.screen.hitomi.HitomiListArgs
import com.hippo.ehviewer.ui.screen.hitomi.HitomiListScreen
import com.hippo.ehviewer.ui.screen.htmanga.HtmangaListArgs
import com.hippo.ehviewer.ui.screen.htmanga.HtmangaListScreen
import com.hippo.ehviewer.ui.screen.jm.JmListScreen
import com.hippo.ehviewer.ui.screen.nhentai.NhentaiListArgs
import com.hippo.ehviewer.ui.screen.nhentai.NhentaiListScreen
import com.hippo.ehviewer.ui.screen.picacg.PicacgListArgs
import com.hippo.ehviewer.ui.screen.picacg.PicacgListScreen
import com.hippo.ehviewer.ui.screen.research.openUnifiedSearch
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.launch

/** 标签条上六个源的顺序（也是 pager 的页序）：E → N → hitomi → 绅士 → 哔咔 → 禁漫。 */
internal val SOURCE_PAGER_ORDER = intArrayOf(
    Sites.EH,
    Sites.NHENTAI,
    Sites.HITOMI,
    Sites.HTMANGA,
    Sites.PICACG,
    Sites.JM,
)

/**
 * 连页切源的把柄：内容页里的源标签条只认这个，不再直接写 `Settings.contentSource`。
 */
interface SourcePagerHandle {
    val currentSite: Int
    fun switchTo(site: Int)
}

/** pager 不在时是 null，标签条退回「直接写设置」的老行为（非连页的页面用）。 */
val LocalSourcePager = compositionLocalOf<SourcePagerHandle?> { null }

/**
 * 宿主模式标记：非 null 时，各站列表页里的 `SearchBarScreen` 只交出内容、不再自己画顶栏。
 *
 * 顶栏（搜索条 + 源标签条）由连页宿主统一画一份并固定住，左右滑切只动内容
 * （用户 12-12 下午：搜索栏不能跟着整页滑走）。
 */
val LocalSourcePagerHostPadding = compositionLocalOf<PaddingValues?> { null }

/** 页面把「顶栏该不该收起」报给宿主；只有当前页会被组合，所以收到的一定是当前页。 */
val LocalSourcePagerHostScroll = compositionLocalOf<((Boolean) -> Unit)?> { null }

/**
 * 六个内容源连成一页：顶栏固定，只有下面的内容左右滑。
 *
 * 与旧版的区别：旧版把每个站的整页（含自己的搜索条）塞进 pager，滑的时候连搜索条一起滑走。
 */
@Composable
context(_: com.hippo.ehviewer.ui.tools.DialogState, _: DestinationsNavigator)
fun SourcePager(
    navigator: DestinationsNavigator,
    modifier: Modifier = Modifier,
) {
    val order = SOURCE_PAGER_ORDER
    val initialPage = order.indexOf(Settings.contentSource.value).coerceIn(0, order.lastIndex)
    val pagerState = rememberPagerState(initialPage = initialPage) { order.size }
    val scope = rememberCoroutineScope()
    var headerHidden by remember { mutableStateOf(false) }
    var lastHiddenPage by remember { mutableIntStateOf(-1) }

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

    LaunchedEffect(pagerState.currentPage) {
        val site = order[pagerState.currentPage]
        if (Settings.contentSource.value != site) Settings.contentSource.value = site
        // 换了一页就先把顶栏放出来，别让上一页的收起状态带过来
        if (lastHiddenPage != pagerState.currentPage) {
            headerHidden = false
            lastHiddenPage = pagerState.currentPage
        }
    }

    CompositionLocalProvider(LocalSourcePager provides handle) {
        com.hippo.ehviewer.ui.screen.SearchBarScreen(
            onApplySearch = { query ->
                if (query.isNotBlank()) {
                    navigator.openUnifiedSearch(Sites.keyOf(order[pagerState.currentPage]), query)
                }
            },
            expanded = false,
            onExpandedChange = {},
            title = "HentaiWorld",
            searchFieldHint = "搜索全部源",
            // 左上角不再放汉堡：用户 12-12 下午明确说「别放左上角」，抽屉改走左边缘
            showMenuButton = false,
            searchBarOffsetY = { if (headerHidden) -600 else 0 },
            // 顶栏两行：源标签条 + 当前源自己的二级页（订阅/热门/排行/收藏…）。
            // 二级页原来是抽屉里的「更多」弹窗，得先选源再选页；现在跟着当前页走。
            topStrip = {
                Column {
                    SourceTabStrip()
                    SourceSubTabStrip(site = order[pagerState.currentPage], navigator = navigator)
                }
            },
        ) { padding ->
            Box(modifier.fillMaxSize()) {
                CompositionLocalProvider(
                    LocalSourcePagerHostPadding provides padding,
                    LocalSourcePagerHostScroll provides { hidden -> headerHidden = hidden },
                ) {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                        beyondViewportPageCount = 0,
                    ) { page ->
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

                val drawerState = LocalNavDrawerState.current

                // 左下角圆按钮：明确、好点、不占左上角（用户 12-12：入口别放左上角）。
                // 放左边而不是右边：E 站列表页右下角有一组自己的 FabLayout（随机/刷新/跳页/末页），
                // 两个叠在一起既点不准也难看；左边还正好是抽屉出来的那一侧。
                // 抽屉开着的时候自己消失，别压在抽屉上。左边缘横滑那条通道还留着，两种开法并存。
                if (!drawerState.isOpen) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                            .padding(start = 16.dp, bottom = 16.dp)
                            .size(44.dp)
                            // 浮在列表上，给一点阴影，别让它看起来像贴在卡片上的色块
                            .shadow(6.dp, CircleShape)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer)
                            .clickable {
                                scope.launch { drawerState.open() }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Menu,
                            contentDescription = "打开导航菜单",
                            modifier = Modifier.size(22.dp),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }

                // 左边缘 28dp 专门留给抽屉：pager 会把横向拖动抢走，
                // 不单独开一条通道的话，从左边划永远是换站、抽屉滑不出来（用户 12-12 下午）。
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .fillMaxHeight()
                        .width(28.dp)
                        .pointerInput(drawerState) {
                            var dragged = 0f
                            detectHorizontalDragGestures(
                                onDragStart = { dragged = 0f },
                                onDragEnd = {
                                    if (dragged > 40f) scope.launch { drawerState.open() }
                                    dragged = 0f
                                },
                                onHorizontalDrag = { _, delta -> dragged += delta },
                            )
                        },
                )
            }
        }
    }
}
