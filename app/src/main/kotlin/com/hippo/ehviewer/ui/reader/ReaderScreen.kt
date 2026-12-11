package com.hippo.ehviewer.ui.reader

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.MutatorMutex
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import arrow.core.Either
import arrow.core.Either.Companion.catch
import arrow.core.raise.ensure
import arrow.core.right
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.model.GalleryInfo.Companion.NOT_FAVORITED
import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.reader.AUTO_NEXT_CHAPTER_STEP_MS
import com.ehviewer.core.reader.AutoNextCancelReason
import com.ehviewer.core.reader.AutoNextChapterState
import com.ehviewer.core.reader.AutoPageController
import com.ehviewer.core.reader.TwoPagePager
import com.ehviewer.core.reader.autoNextChapterCancel
import com.ehviewer.core.reader.autoNextChapterEvaluate
import com.ehviewer.core.reader.autoNextChapterTick
import com.ehviewer.core.ui.util.Await
import com.ehviewer.core.ui.util.asyncInVM
import com.ehviewer.core.ui.util.rememberSystemUiController
import com.ehviewer.core.ui.util.thenIf
import com.ehviewer.core.util.launch
import com.ehviewer.core.util.launchIO
import com.ehviewer.core.util.unreachable
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.download.archiveFile
import com.hippo.ehviewer.gallery.NextChapterPrefetchGate
import com.hippo.ehviewer.gallery.NextChapterPrefetcher
import com.hippo.ehviewer.gallery.Page
import com.hippo.ehviewer.gallery.PageLoader
import com.hippo.ehviewer.gallery.PagePrefetchCache
import com.hippo.ehviewer.gallery.PageStatus
import com.hippo.ehviewer.gallery.shouldPrefetchNextChapter
import com.hippo.ehviewer.gallery.status
import com.hippo.ehviewer.gallery.unblock
import com.hippo.ehviewer.gallery.useArchivePageLoader
import com.hippo.ehviewer.gallery.useEhPageLoader
import com.hippo.ehviewer.hitomi.useHitomiPageLoader
import com.hippo.ehviewer.htmanga.useHtmangaPageLoader
import com.hippo.ehviewer.jm.useJmPageLoader
import com.hippo.ehviewer.nhentai.useNhentaiPageLoader
import com.hippo.ehviewer.picacg.usePicacgPageLoader
import com.hippo.ehviewer.ui.MainActivity
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.common.QuickAction
import com.hippo.ehviewer.ui.common.QuickActionBar
import com.hippo.ehviewer.ui.common.QuickActionId
import com.hippo.ehviewer.ui.common.buildQuickActions
import com.hippo.ehviewer.ui.destinations.HitomiDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.HtmangaDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.JmDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.NhentaiDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.PicacgDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.ReaderScreenDestination
import com.hippo.ehviewer.ui.destinations.SourceResearchScreenDestination
import com.hippo.ehviewer.ui.screen.asDst
import com.hippo.ehviewer.ui.screen.hitomi.HitomiDetailArgs
import com.hippo.ehviewer.ui.screen.htmanga.HtmangaDetailArgs
import com.hippo.ehviewer.ui.screen.jm.JmDetailArgs
import com.hippo.ehviewer.ui.screen.nhentai.NhentaiDetailArgs
import com.hippo.ehviewer.ui.screen.research.ResearchSource
import com.hippo.ehviewer.ui.screen.research.siteKey
import com.hippo.ehviewer.ui.startDownload
import com.hippo.ehviewer.ui.theme.EhTheme
import com.hippo.ehviewer.ui.toggleFavoriteQuick
import com.hippo.ehviewer.ui.tools.DialogState
import com.hippo.ehviewer.ui.tools.awaitInputText
import com.hippo.ehviewer.ui.tools.dialog
import com.hippo.ehviewer.util.AppLog
import com.hippo.ehviewer.util.FavouriteStatusRouter
import com.hippo.ehviewer.util.displayString
import com.hippo.ehviewer.util.hasAds
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import eu.kanade.tachiyomi.ui.reader.PageIndicatorText
import eu.kanade.tachiyomi.ui.reader.ReaderAppBars
import eu.kanade.tachiyomi.ui.reader.ReaderContentOverlay
import eu.kanade.tachiyomi.ui.reader.ReaderPageSheetMeta
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeType
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import moe.tarsin.coroutines.runSuspendCatching
import moe.tarsin.snackbar
import moe.tarsin.string
import okio.Path.Companion.toPath

@Serializable
sealed interface ReaderScreenArgs {
    @Serializable
    data class Gallery(val info: BaseGalleryInfo, val page: Int) : ReaderScreenArgs

    @Serializable
    data class Archive(val path: String) : ReaderScreenArgs

    /**
     * nhentai 的书：只需要 gallery id，页表由 [com.hippo.ehviewer.nhentai.NhentaiPageLoader] 自己拉。
     */
    @Serializable
    data class Nhentai(val id: Long, val page: Int = 0) : ReaderScreenArgs

    /**
     * 禁漫的一话：本子 id + 章节 id；页表和打乱参数由 [com.hippo.ehviewer.jm.JmPageLoader] 自己拉。
     */
    @Serializable
    data class Jm(val albumId: Long, val chapterId: Long, val page: Int = 0) : ReaderScreenArgs

    /**
     * hitomi 的一本：页表和带 Referer 的图片地址由详情接口一次给全。
     */
    @Serializable
    data class Hitomi(val id: String, val page: Int = 0) : ReaderScreenArgs

    /**
     * 绅士漫画的一本：整本图片表在详情页就能拿全（带当天有效的 verify 签名）。
     */
    @Serializable
    data class Htmanga(val id: String, val page: Int = 0) : ReaderScreenArgs

    /**
     * 哔咔的一本：本子 id + 话（[SourceChapter.id]，从 "1" 开始）；页表由
     * [com.hippo.ehviewer.picacg.PicacgPageLoader] 按话自己拉，进度按 (id, chapter) 记。
     */
    @Serializable
    data class Picacg(val id: String, val chapter: String = "1", val page: Int = 0) : ReaderScreenArgs
}

/**
 * 阅读方向：默认值（0）在没有 webtoon 标签时是**从右往左**，这是漫画的默认方向。
 *
 * 抽成纯函数是为了让单测钉住这条语义：点按区域、左右滑的「下一页」方向全都由它决定，
 * RTL 下点右缘是**上一页**，别再把「第 1 页点右缘没反应」当成翻页坏了。
 */
fun resolveReadingMode(preference: Int, webtoon: Boolean): ReadingModeType {
    val mode = ReadingModeType.fromPreference(preference)
    return if (mode == ReadingModeType.DEFAULT) {
        if (webtoon) ReadingModeType.WEBTOON else ReadingModeType.RIGHT_TO_LEFT
    } else {
        mode
    }
}

/**
 * 切话后要显示的那句话名。
 *
 * 切话会重建整个 ReaderScreen（外层 `key(loader)`），本实例里的 `autoPageHint` 会随之销毁，
 * 所以先把提示存这里，新实例第一次组合时取走。
 */
internal object ReaderChapterHint {
    @Volatile
    var pending: String? = null
}

@Composable
private fun Background(
    color: Color,
    content: @Composable () -> Unit,
) = Box(Modifier.fillMaxSize().background(color), contentAlignment = Alignment.Center) {
    EhTheme(useDarkTheme = color != Color.White, content = content)
}

@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.ReaderScreen(args: ReaderScreenArgs, navigator: DestinationsNavigator) = Screen(navigator) {
    val bgColor by collectBackgroundColorAsState()
    val uiController = rememberSystemUiController()
    DisposableEffect(uiController) {
        val lightStatusBar = uiController.statusBarDarkContentEnabled
        uiController.statusBarDarkContentEnabled = bgColor == Color.White
        onDispose {
            uiController.statusBarDarkContentEnabled = lightStatusBar
        }
    }

    Await(
        block = asyncInVM(args) { alive ->
            suspendCancellableCoroutine { cont ->
                with(alive) {
                    launchIO {
                        catch {
                            usePageLoader(args) { loader ->
                                cont.resume(loader.right())
                                awaitCancellation()
                            }
                        }.let { result ->
                            // 阅读器交出去之后（第一次 resume 之后）再抛异常，不能拿来二次 resume，
                            // 否则 double-resume 会把整个进程带崩；这种只能记日志。
                            if (cont.isActive) {
                                cont.resume(result)
                            } else {
                                result.leftOrNull()?.let {
                                    AppLog.w("ReaderScreen", "loader failed after handoff", it)
                                }
                            }
                        }
                    }
                }
            }
        }.value.run {
            { await() }
        },
        placeholder = {
            Background(bgColor) {
                CircularWavyProgressIndicator()
            }
        },
    ) { result ->
        when (result) {
            is Either.Left -> Background(bgColor) {
                Text(
                    text = result.value.displayString(),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.titleLarge,
                )
            }
            is Either.Right -> {
                val loader = result.value
                val info = (args as? ReaderScreenArgs.Gallery)?.info
                // 快捷条的「换源」「详情」要按站点走：阅读器参数里只有 E 站带 info，
                // 其它源要靠 args 自己拼路由，所以在这里一次性算好传下去
                val sourceKey = readerSourceKeyOf(args)
                val openDetail = readerDetailNav(args, navigator)
                val openSourceResearch: ((String, String) -> Unit)? = { source, query ->
                    navigator.navigate(SourceResearchScreenDestination(source = source, query = query))
                }
                key(loader) {
                    // 错误页的「回列表」：在这里注入一次，PagerItem 直接取，不用穿四层参数
                    CompositionLocalProvider(
                        LocalReaderExit provides { navigator.popBackStack() },
                    ) {
                        ReaderScreen(loader, info, sourceKey, openDetail, openSourceResearch)
                    }
                }
            }
        }
    }
}

@Composable
context(activity: MainActivity, _: SnackbarHostState, _: DialogState, _: CoroutineScope, _: DestinationsNavigator)
fun ReaderScreen(
    pageLoader: PageLoader,
    info: BaseGalleryInfo?,
    /** 当前源的 [SiteKey]；换源重搜要用，archive 没有源所以是 null。 */
    sourceKey: String? = null,
    /** 打开详情页；各源的详情路由不一样，由外层按 [ReaderScreenArgs] 拼好。 */
    onOpenDetail: (() -> Unit)? = null,
    /** 换源重搜（source, query）；同样由外层拼路由——这里拿不到 navigator（匿名 context receiver）。 */
    onSwitchSource: ((String, String) -> Unit)? = null,
) {
    LaunchedEffect(Unit) {
        val orientation = activity.requestedOrientation
        Settings.orientationMode.valueFlow()
            .onCompletion { activity.requestedOrientation = orientation }
            .collect { activity.setOrientation(it) }
    }
    LaunchedEffect(pageLoader) {
        with(Settings) {
            merge(cropBorder.changesFlow(), stripExtraneousAds.changesFlow()).collect {
                pageLoader.restart()
            }
        }
    }
    // 退出阅读器时保存进度（E 站写 Room，nhentai 写自己的历史）
    DisposableEffect(pageLoader) {
        onDispose { pageLoader.saveProgress() }
    }
    // 一进来就按 30 页一批铺预览图，翻到哪儿都有东西看
    LaunchedEffect(pageLoader) {
        pageLoader.startPreviewWarmup()
        // 独立于预取窗口的后台补页，避免滚过窗口后彻底没流量
        pageLoader.startFillWorker()
    }
    val webtoon = remember(info, pageLoader) {
        // Tags in database may or may not have the prefix "other:"
        pageLoader.defaultWebtoon || info?.simpleTags?.any { it.endsWith("webtoon") } == true
    }
    val showSeekbar by Settings.showReaderSeekbar.collectAsState()
    val readingMode by Settings.readingMode.collectAsState { resolveReadingMode(it, webtoon) }
    // 排查用对照：同一个 pref 用「不带 transform」的方式再订阅一次
    val rawReadingMode by Settings.readingMode.collectAsState()
    // 阅读模式的四路对照（排查用，2 秒一行）：state=Composable 的值，raw=同一 pref 的无 transform 订阅，
    // stored=runBlocking 读盘，flow=另一个独立订阅收到的最后一个值。
    // 2026-12-07 就是靠这一行发现「改模式不生效」其实是 ReaderHarness 快照捕获了旧值。
    LaunchedEffect(Unit) {
        var flowValue = Int.MIN_VALUE
        val collectJob = launch { Settings.readingMode.valueFlow().collect { flowValue = it } }
        while (true) {
            val stored = withContext(Dispatchers.Default) { Settings.readingMode.value }
            AppLog.i(
                "READER-MODE",
                "state=$readingMode raw=$rawReadingMode stored=$stored flow=$flowValue " +
                    "webtoon=$webtoon settings=${System.identityHashCode(Settings)}",
            )
            delay(2000)
        }
        collectJob.cancel()
    }
    val coverAlone by Settings.twoPageCoverAlone.collectAsState()
    val isTwoPageSelected = readingMode == ReadingModeType.TWO_PAGE || readingMode == ReadingModeType.TWO_PAGE_REVERSED
    // 条漫是长条图，塞进双页会被压扁；退回单页显示并提示一次，不改用户设置
    val effectiveReadingMode = if (webtoon && isTwoPageSelected) ReadingModeType.RIGHT_TO_LEFT else readingMode
    // harness 的 handle 在 DisposableEffect 里创建，闭包会捕获普通 val 的旧值；
    // 用 State 包一层，读的时候才取最新的（2026-12-07：就是这里让快照一直报旧模式，
    // 被误判成「改设置不生效」）
    val effectiveReadingModeNow = rememberUpdatedState(effectiveReadingMode)

    LaunchedEffect(webtoon, isTwoPageSelected) {
        if (webtoon && isTwoPageSelected) {
            snackbar("条漫不支持双页模式，已按单页显示")
        }
    }
    val volumeKeysEnabled by Settings.readWithVolumeKeys.collectAsState()
    val volumeKeysInverted by Settings.readWithVolumeKeysInverted.collectAsState()
    val fullscreen by Settings.fullscreen.collectAsState()
    val cutoutShort by Settings.cutoutShort.collectAsState()
    val keepScreenOn by Settings.keepScreenOn.collectAsState()
    // 阅读器亮度：只改本窗口的亮度覆盖值，0 表示跟随系统
    val brightnessEnabled by Settings.readerCustomBrightness.collectAsState()
    val brightnessPercent by Settings.readerBrightness.collectAsState()
    // 竖滑过程中的临时值（松手才落盘，避免每帧写 DataStore）
    var brightnessDrag by remember { mutableStateOf<Int?>(null) }
    var brightnessDragStart by remember { mutableStateOf(50) }
    val brightness = readerBrightnessOverride(brightnessEnabled, brightnessDrag ?: brightnessPercent)
    // 同 readingMode：普通 val 在 DisposableEffect 的闭包里会被固化，快照要读最新的
    val brightnessNow = rememberUpdatedState(brightness)
    // 旧版「自定义亮度」搬到新设置，只跑一次
    LaunchedEffect(Unit) { migrateLegacyReaderBrightness() }
    LaunchedEffect(brightness) { activity.setWindowBrightness(brightness) }
    DisposableEffect(Unit) {
        onDispose { activity.setWindowBrightness(null) }
    }
    val uiController = rememberSystemUiController()
    DisposableEffect(uiController) {
        uiController.showTransientSystemBarsBySwipe = true
        onDispose {
            uiController.isSystemBarsVisible = true
            uiController.showTransientSystemBarsBySwipe = false
        }
    }
    val lazyListState = rememberLazyListState(LazyLayoutCacheWindow(SCROLL_FRACTION, SCROLL_FRACTION), pageLoader.startPage)
    val twoPage = remember(pageLoader, effectiveReadingMode, coverAlone) {
        when (effectiveReadingMode) {
            ReadingModeType.TWO_PAGE -> TwoPagePager(pageLoader.size, coverAlone, reversed = false)
            ReadingModeType.TWO_PAGE_REVERSED -> TwoPagePager(pageLoader.size, coverAlone, reversed = true)
            else -> null
        }
    }
    val pagerState = rememberPagerState(displayIndexOf(pageLoader.startPage, twoPage)) {
        // 双页的 pager 单位是「屏」，单页/条漫还是逻辑页
        twoPage?.screenCount ?: pageLoader.size
    }
    // 切换阅读模式后 pager 的单位会变（页 ↔ 屏），按当前逻辑页重新对齐一次。
    // 页数也作为 key：换章节后 pageLoader 是新的（外层 key(loader) 会重建整个 ReaderScreen），
    // 但同一 loader 的 size 变化（源分页补全）时也要重新对齐。
    LaunchedEffect(twoPage, pageLoader.size) {
        val target = displayIndexOf(pageLoader.startPage, twoPage)
        if (pagerState.currentPage != target) pagerState.scrollToPage(target)
    }
    val syncState = rememberSliderPagerDoubleSyncState(lazyListState, pagerState, pageLoader)
    var appbarVisible by remember { mutableStateOf(false) }

    // ---- 统一快捷操作条（收藏 / 下载 / 分享 / 换源 / 详情） ----
    // 组件在 ui/common/QuickActionBar.kt，五处共用；这里只负责「谁呼出、点下去做什么」。
    // 手势选了长按：阅读器里横滑已经是翻页、双击是缩放，拿走任一个都会破坏阅读手感。
    var quickBarVisible by remember { mutableStateOf(false) }
    var quickBarPage by remember { mutableStateOf<Page?>(null) }
    val quickGallery = info as? GalleryInfo
    // 收藏状态订阅同一条 FavouriteStatusRouter：详情页改了这边跟着变，这边改了详情页跟着变
    val favouriteState: State<Boolean> = if (quickGallery != null) {
        FavouriteStatusRouter.collectAsState(quickGallery) {
            it.favoriteSlot != NOT_FAVORITED || it.localFavorited
        }
    } else {
        remember { mutableStateOf(false) }
    }
    val favouriteLock = remember { MutatorMutex() }
    val currentPageIndex = (syncState.sliderValue - 1).coerceIn(0, (pageLoader.size - 1).coerceAtLeast(0))
    // 换源重搜只支持 E / N / H / 绅士漫画 / 哔咔；禁漫本来就不进这个页面（见 ResearchSources.kt）
    val canSwitchSource = sourceKey != null &&
        ResearchSource.entries.any { it.siteKey == sourceKey } &&
        pageLoader.title.isNotBlank()
    val quickActions = buildQuickActions(
        favoriteLabel = stringResource(R.string.favourite),
        downloadLabel = stringResource(R.string.download),
        shareLabel = stringResource(R.string.action_share),
        switchSourceLabel = stringResource(R.string.quick_action_switch_source),
        detailLabel = stringResource(R.string.quick_action_detail),
        favoriteSelected = favouriteState.value,
        favoriteEnabled = quickGallery != null,
        downloadEnabled = quickGallery != null,
        shareEnabled = pageLoader.size > 0,
        switchSourceEnabled = canSwitchSource && onSwitchSource != null,
        detailEnabled = onOpenDetail != null,
    )
    // 写成 lambda 而不是局部函数：context receiver（navigator / DialogState / SnackbarHostState）
    // 不会传进局部函数，lambda 里才拿得到
    val onQuickAction: (QuickAction) -> Unit = handler@{ action ->
        when (action.id) {
            QuickActionId.FAVORITE -> {
                val gallery = info as? GalleryInfo ?: return@handler
                launchIO {
                    favouriteLock.mutate {
                        runSuspendCatching { toggleFavoriteQuick(gallery) }
                            .onSuccess { added ->
                                snackbar(
                                    if (added) {
                                        string(R.string.add_to_favorite_success)
                                    } else {
                                        string(R.string.remove_from_favorite_success)
                                    },
                                )
                            }
                            .onFailure { snackbar(string(R.string.add_to_favorite_failure)) }
                    }
                }
            }
            QuickActionId.DOWNLOAD -> {
                val gallery = info ?: return@handler
                launch { startDownload(false, gallery) }
            }
            QuickActionId.SHARE -> {
                // 分享的是「当前这一页的图」，和长按页面菜单里的分享是同一条路径
                val page = pageLoader.pages.getOrNull(currentPageIndex) ?: return@handler
                launchIO { with(pageLoader) { shareImage(page, info) } }
            }
            QuickActionId.SWITCH_SOURCE -> {
                val source = sourceKey ?: return@handler
                val open = onSwitchSource ?: return@handler
                val query = quickSourceQuery(source, pageLoader.title)
                if (query.isEmpty()) return@handler
                quickBarVisible = false
                open(source, query)
            }
            QuickActionId.DETAIL -> {
                val open = onOpenDetail ?: return@handler
                quickBarVisible = false
                open()
            }
        }
    }
    val isWebtoon by rememberUpdatedState(ReadingModeType.isWebtoon(effectiveReadingMode))
    // 自动翻页：进入阅读器时按设置决定要不要直接开跑；底栏也有开关
    val autoPageInterval by Settings.autoPageInterval.collectAsState()
    val autoPageLoop by Settings.autoPageLoop.collectAsState()
    val autoPageController = remember {
        AutoPageController(Settings.autoPageInterval.value * 1000L, Settings.autoPageLoop.value).apply {
            if (Settings.autoPage.value) start()
        }
    }
    LaunchedEffect(autoPageInterval, autoPageLoop) {
        autoPageController.setIntervalMs(autoPageInterval * 1000L)
        autoPageController.setLoop(autoPageLoop)
    }
    // core 的 AutoPageController 是纯逻辑（playing 是普通 var，不带 Compose state），
    // 这里镜像一份 Compose state 供 UI 重组
    var autoPagePlaying by remember { mutableStateOf(autoPageController.playing) }
    var autoPageHint by remember { mutableStateOf<String?>(null) }
    // 跨话自动衔接：末屏倒计时状态机（判据与日志都在 AutoNextChapter.kt）；切换后新阅读器用这个提示话名
    var autoNextState by remember { mutableStateOf(AutoNextChapterState()) }
    // 下一话预加载的开关状态：碰屏取消、翻页后恢复
    val prefetchGate = remember { NextChapterPrefetchGate() }
    // 「翻到头了」：单页/双页用 pager 的页号（双页时是屏幕号），条漫看滚动
    val atEnd by remember(isWebtoon, pageLoader, twoPage) {
        derivedStateOf {
            if (isWebtoon) {
                !lazyListState.canScrollForward
            } else {
                // 双页模式下 pager 的单位是「屏」，不是逻辑页：拿 pageLoader.size 比永远到不了
                pagerState.currentPage == lastPagerIndex(twoPage, pageLoader.size)
            }
        }
    }
    val autoNextStateNow = rememberUpdatedState(autoNextState)

    // 自动衔接的状态日志：话号/标题、屏号、是否末屏、剩余毫秒、取消原因都在一行里。
    // 质检判断「跳了没、为什么没跳」只看这一行，不再依赖截图时刻。
    fun logAutoNext(event: String) {
        val state = autoNextState
        val chapters = pageLoader.chapters
        val index = pageLoader.currentChapterIndex
        val title = chapters.getOrNull(index)?.title.orEmpty()
        val chapterCount = chapters.size.takeIf { it > 0 } ?: 1
        val screens = twoPage?.screenCount ?: pageLoader.size
        AppLog.i(
            "AUTO-NEXT",
            "$event chapter=${index + 1}/$chapterCount title=${title.ifBlank { "-" }}" +
                " screen=${pagerState.currentPage + 1}/$screens atEnd=$atEnd" +
                " countdown=${state.remainingMs}ms reason=${state.cancelReason?.label ?: "-"}" +
                " fired=${state.fired}",
        )
    }

    // 用户碰屏幕：取消倒计时和下一话预加载。pointerInput 与 ReaderHarness 共用这一条路径，
    // 测试走的就是真实触摸的处理逻辑，不是「直接改状态」的捷径。
    fun onUserTouchedScreen() {
        if (autoNextState.running) {
            autoNextState = autoNextChapterCancel(autoNextState, AutoNextCancelReason.TOUCH)
            logAutoNext("cancel")
        }
        prefetchGate.onTouch()
    }
    LaunchedEffect(Unit) {
        ReaderChapterHint.pending?.let {
            ReaderChapterHint.pending = null
            autoPageHint = it
        }
    }
    fun startAutoPage() {
        autoPageController.start()
        autoPagePlaying = true
    }
    fun stopAutoPage(message: String) {
        autoPageController.pause()
        autoPagePlaying = false
        autoPageHint = message
    }
    val isAutoPagePlaying by rememberUpdatedState(autoPagePlaying)
    LaunchedEffect(autoPagePlaying, autoPageInterval, autoPageLoop, isWebtoon) {
        if (!autoPagePlaying) return@LaunchedEffect
        autoPageHint = "自动翻页已开始"
        val reachedEnd = autoPageController.run(
            // 单页/双页用 pager 的页号（双页时是屏幕号），条漫用滚动
            current = { if (isWebtoon) 0 else pagerState.currentPage },
            last = { if (isWebtoon) Int.MAX_VALUE else pagerState.pageCount - 1 },
            onNext = {
                if (isWebtoon) {
                    if (!lazyListState.canScrollForward) {
                        false
                    } else {
                        lazyListState.scrollDown()
                        true
                    }
                } else {
                    pagerState.moveToNext()
                    true
                }
            },
            onLoop = {
                if (isWebtoon) {
                    false
                } else {
                    pagerState.scrollToPage(0)
                    true
                }
            },
        )
        if (reachedEnd) autoPageHint = "已到最后一页"
        // run 结束时控制器自己已经 pause 了（到末尾或被暂停），这里同步 UI state
        autoPagePlaying = false
    }
    // 音量键：Compose 的 onPreviewKeyEvent 收不到系统音量键（WindowManager 先消费），
    // 所以在 MainActivity.dispatchKeyEvent 里拦，这里只负责注册/注销和翻页动作。
    val volumeKeyHintEnabled by Settings.volumeKeyHint.collectAsState()
    DisposableEffect(volumeKeysEnabled, volumeKeysInverted, appbarVisible, volumeKeyHintEnabled) {
        fun onVolumeKey(keyCode: Int): Boolean {
            if (!volumeKeysEnabled || appbarVisible) return false
            val direction = volumeKeyAction(keyCode, volumeKeysInverted) ?: return false
            // 音量键翻页算手动操作：先暂停自动翻页
            if (autoPagePlaying) {
                autoPageController.pause()
                autoPagePlaying = false
            }
            if (volumeKeyHintEnabled) {
                autoPageHint = if (direction == PageTurnDirection.NEXT) "音量键：下一页" else "音量键：上一页"
            }
            launch {
                if (isWebtoon) {
                    if (direction == PageTurnDirection.NEXT) lazyListState.scrollDown() else lazyListState.scrollUp()
                } else {
                    if (direction == PageTurnDirection.NEXT) pagerState.moveToNext() else pagerState.moveToPrevious()
                }
            }
            return true
        }
        MainActivity.readerVolumeKeyHandler = ::onVolumeKey
        onDispose {
            MainActivity.readerVolumeKeyHandler = null
        }
    }
    // 熄屏 / 切后台自动暂停：ON_PAUSE 同时覆盖这两种情况
    // 亮度同理：切后台先还回系统亮度，回到前台再盖上阅读器亮度，别的界面不受影响
    val currentBrightness = rememberUpdatedState(brightness)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    if (isAutoPagePlaying) stopAutoPage("已切到后台，自动翻页暂停")
                    activity.setWindowBrightness(null)
                }
                Lifecycle.Event.ON_RESUME -> activity.setWindowBrightness(currentBrightness.value)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val focusRequester = remember { FocusRequester() }
    Box(
        Modifier.keyEventHandler(
            volumeKeysEnabled = { volumeKeysEnabled && !appbarVisible },
            volumeKeysInverted = { volumeKeysInverted },
            movePrevious = {
                if (autoPagePlaying) stopAutoPage("自动翻页已暂停")
                launch { if (isWebtoon) lazyListState.scrollUp() else pagerState.moveToPrevious() }
            },
            moveNext = {
                if (autoPagePlaying) stopAutoPage("自动翻页已暂停")
                launch { if (isWebtoon) lazyListState.scrollDown() else pagerState.moveToNext() }
            },
        ).focusRequester(focusRequester).focusable().thenIf(keepScreenOn) { keepScreenOn() },
    ) {
        LaunchedEffect(Unit) {
            focusRequester.requestFocus()
        }
        syncState.Sync(isWebtoon, twoPage) {
            appbarVisible = false
            // nhentai 每翻一页就落一次进度，不依赖退出阅读器时才存
            if (pageLoader.autoSaveProgress) pageLoader.saveProgress()
        }
        val bgColor by collectBackgroundColorAsState()
        val isDarkTheme = isSystemInDarkTheme()
        LaunchedEffect(isDarkTheme) {
            snapshotFlow { appbarVisible }.collect {
                uiController.isSystemBarsVisible = it || !fullscreen
                uiController.statusBarDarkContentEnabled = if (it) !isDarkTheme else bgColor == Color.White
            }
        }
        var showNavigationOverlay by remember {
            val showOnStart = Settings.showNavigationOverlayNewUser.value || Settings.showNavigationOverlayOnStart.value
            Settings.showNavigationOverlayNewUser.value = false
            mutableStateOf(showOnStart)
        }
        // 页面级动作（重试 / 原图 / 分享 / 复制 / 保存）单独抽出来：
        // 长按现在先出统一快捷条，这一组挂在条下面那行「本页操作」里。
        val openPageSheet: (Page) -> Unit = { page ->
            launch {
                val blocked = page.status is PageStatus.Blocked
                dialog { cont ->
                    fun dispose() {
                        // Material3 的 sheet 会在「用户 dismiss」和「收起动画结束」各回调一次，
                        // 不判重就会二次 resume 续体，直接抛 IllegalStateException 闪退
                        if (cont.isActive) cont.resume(Unit)
                    }
                    val state = rememberBottomSheetState(SheetValue.Hidden)
                    ModalBottomSheet(
                        onDismissRequest = { dispose() },
                        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
                        sheetState = state,
                        contentWindowInsets = { WindowInsets() },
                    ) {
                        ReaderPageSheetMeta(
                            retry = { pageLoader.retryPage(page.index) },
                            retryOrigin = { pageLoader.retryPage(page.index, true) },
                            share = { launchIO { with(pageLoader) { shareImage(page, info) } } },
                            copy = { launchIO { with(pageLoader) { copy(page) } } },
                            save = { launchIO { with(pageLoader) { save(page) } } },
                            saveTo = { launchIO { with(pageLoader) { saveTo(page) } } },
                            showAds = { page.unblock() }.takeIf { blocked },
                            dismiss = { launch { state.hide().also { dispose() } } },
                        )
                    }
                }
            }
        }
        val onSelectPage = { page: Page ->
            // 长按：呼出统一快捷条。收藏/下载/分享/换源/详情五处共用同一组图标和顺序，
            // 页面级的保存/复制/重试放在条下面「本页操作」里（readerLongTapAction 关掉就不显示）。
            // 顶栏先收起来：条贴在底部，顶栏和底栏同时在场会互相压住（截图上「本页操作」被页码盖住）。
            appbarVisible = false
            quickBarPage = page
            quickBarVisible = true
            if (isAutoPagePlaying) stopAutoPage("自动翻页已暂停")
            onUserTouchedScreen()
        }
        EhTheme(useDarkTheme = bgColor != Color.White) {
            val insets = if (fullscreen) {
                if (cutoutShort) {
                    WindowInsets()
                } else {
                    WindowInsets.displayCutout
                }
            } else {
                WindowInsets.systemBars
            }
            Box(
                Modifier.background(bgColor).fillMaxSize().thenIf(!appbarVisible) {
                    // 左边缘竖滑调亮度：只在「明显竖着划」时吞事件，点按和横滑照旧
                    Modifier.readerBrightnessGesture(
                        onStart = {
                            brightnessDragStart = if (brightnessPercent == 0) 50 else brightnessPercent
                        },
                        onDrag = { totalDy, heightPx ->
                            brightnessDrag = readerBrightnessAfterDrag(brightnessDragStart, totalDy, heightPx)
                        },
                        onEnd = {
                            brightnessDrag?.let {
                                Settings.readerBrightness.value = it
                                // 手动滑过就算打开了自定义亮度，不用先去设置页开开关
                                Settings.readerCustomBrightness.value = true
                            }
                            brightnessDrag = null
                        },
                    )
                },
            ) {
                GalleryPager(
                    type = effectiveReadingMode,
                    twoPage = twoPage,
                    pagerState = pagerState,
                    lazyListState = lazyListState,
                    pageLoader = pageLoader,
                    showNavigationOverlay = showNavigationOverlay,
                    onNavigationModeChange = { showNavigationOverlay = true },
                    onSelectPage = onSelectPage,
                    onMenuRegionClick = { appbarVisible = !appbarVisible },
                    modifier = Modifier.pointerInput(syncState) {
                        awaitEachGesture {
                            waitForUpOrCancellation()
                            syncState.reset()
                            showNavigationOverlay = false
                            // 用户一碰屏幕就暂停自动翻页，别和手动翻页打架
                            if (isAutoPagePlaying) stopAutoPage("自动翻页已暂停")
                            // 也取消「读完自动进下一话」的倒计时和下一话预加载
                            onUserTouchedScreen()
                        }
                    }.fillMaxSize().windowInsetsPadding(insets),
                )
            }
        }
        val colorOverlayEnabled by Settings.colorFilter.collectAsState()
        val colorOverlay by Settings.colorFilterValue.collectAsState()
        val colorOverlayMode by Settings.colorFilterMode.collectAsState {
            when (it) {
                0 -> BlendMode.SrcOver
                1 -> BlendMode.Multiply
                2 -> BlendMode.Screen
                3 -> BlendMode.Overlay
                4 -> BlendMode.Lighten
                5 -> BlendMode.Darken
                else -> unreachable()
            }
        }
        autoPageHint?.let { hint ->
            LaunchedEffect(hint) {
                delay(2_000)
                autoPageHint = null
            }
            Box(
                Modifier.align(Alignment.TopCenter)
                    .padding(top = 24.dp)
                    .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(text = hint, color = Color.White, style = MaterialTheme.typography.labelLarge)
            }
        }
        // 末屏自动进下一话的倒计时；碰一下屏幕就取消（见上面的 pointerInput）
        autoNextState.displaySecond?.let { second ->
            Box(
                Modifier.align(Alignment.TopCenter)
                    .padding(top = 24.dp)
                    .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "下一话 · $second",
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        // 竖滑调亮度时中间浮一个百分比，松手就消失
        brightnessDrag?.let { percent ->
            Box(
                Modifier.align(Alignment.Center)
                    .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    text = stringResource(R.string.reader_brightness_hud, percent),
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
        ReaderContentOverlay(
            color = { colorOverlay }.takeIf { colorOverlayEnabled },
            colorBlendMode = colorOverlayMode,
        )
        val showPageNumber by Settings.showPageNumber.collectAsState()
        if (showPageNumber && !appbarVisible) {
            CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.bodySmall) {
                PageIndicatorText(
                    currentPage = syncState.sliderValue,
                    totalPages = pageLoader.size,
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding(),
                )
            }
        }
        // N 站：右下角刷新键。点一下把当前页前后各 10 页里还没出原图的重新拉一遍，
        // 已经是原图的跳过，连点几次也不会白白重下看过的页。
        if (pageLoader.supportsManualRefresh) {
            ReaderRefreshButton(
                visible = !appbarVisible,
                onClick = {
                    val count = pageLoader.refreshAround(syncState.sliderValue - 1, REFRESH_RADIUS)
                    launch {
                        snackbar(if (count > 0) "已刷新 $count 页" else "附近的图都已经加载好了")
                    }
                },
            )
        }
        // 多话本：滚/翻到两头时，左右边缘浮出「上一话 / 下一话」，点一下就换话
        val atStart by remember(isWebtoon, pageLoader) {
            derivedStateOf {
                if (isWebtoon) !lazyListState.canScrollBackward else pagerState.currentPage == 0
            }
        }
        // 读完自动进下一话（默认关）：停在末屏两秒就切，期间碰屏幕取消。
        // 判据在 autoNextChapterEvaluate（双页的单位是屏，不是逻辑页）。
        val autoNextChapter by Settings.autoNextChapter.collectAsState()
        LaunchedEffect(autoNextChapter, pageLoader, twoPage, pagerState.currentPage, appbarVisible, isWebtoon) {
            val evaluated = autoNextChapterEvaluate(
                state = autoNextState,
                enabled = autoNextChapter,
                webtoon = isWebtoon,
                hasNextChapter = pageLoader.hasNextChapter,
                atEnd = atEnd,
                appBarVisible = appbarVisible,
            )
            if (evaluated != autoNextState) {
                autoNextState = evaluated
                logAutoNext(if (evaluated.running) "start" else "skip")
            }
            if (!evaluated.running) return@LaunchedEffect
            while (true) {
                delay(AUTO_NEXT_CHAPTER_STEP_MS)
                // 期间碰了屏幕：状态机已被 onUserTouchedScreen 取消
                if (!autoNextState.running) return@LaunchedEffect
                val ticked = autoNextChapterTick(autoNextState)
                autoNextState = ticked
                logAutoNext(if (ticked.fired) "fire" else "tick")
                if (ticked.fired) break
                if (!ticked.running) return@LaunchedEffect
            }
            val nextIndex = pageLoader.currentChapterIndex + 1
            val nextTitle = pageLoader.chapters.getOrNull(nextIndex)?.title?.takeIf { it.isNotBlank() }
            AppLog.i("AUTO-NEXT", "switch chapter=${pageLoader.currentChapterIndex + 1} -> ${nextIndex + 1}")
            // 切话会重建整个阅读器（外层 key(loader)），提示先寄存，新实例来取
            ReaderChapterHint.pending = nextTitle ?: "第 ${nextIndex + 1} 话"
            pageLoader.saveProgress()
            pageLoader.nextChapterId()?.let(pageLoader::switchChapter)
        }
        // 浮层贴在「这个方向翻页本来就没页」的那条边，别把有效的点按翻页抢走（RTL 左右相反）
        val readerIsRtl = effectiveReadingMode == ReadingModeType.RIGHT_TO_LEFT ||
            effectiveReadingMode == ReadingModeType.TWO_PAGE_REVERSED
        fun hintAlignment(isPrevious: Boolean) = chapterHintAlignment(isPrevious, readerIsRtl)
        // 下一话预加载：停在末屏时把下一话第一屏解好，切过去第一帧就是图（只对本地多话本）。
        // 碰屏 / 离开末屏 / 退出阅读器都会取消，没被取走的图在取消时释放。
        LaunchedEffect(pagerState.currentPage) { prefetchGate.onPageChanged() }
        LaunchedEffect(atEnd, pageLoader, twoPage, isWebtoon, prefetchGate.suppressed) {
            if (isWebtoon || !atEnd) return@LaunchedEffect
            val prefetcher = pageLoader as? NextChapterPrefetcher ?: return@LaunchedEffect
            val scope = prefetcher.nextChapterPrefetchScope() ?: return@LaunchedEffect
            val indexes = firstScreenPageIndexes(twoPage)
            val already = indexes.all { PagePrefetchCache.contains(scope, it) }
            val should = prefetchGate.shouldRun(
                atEnd = true,
                hasNextChapter = pageLoader.hasNextChapter,
                nextChapterLocal = prefetcher.isNextChapterLocal(),
                alreadyPrefetched = already,
            )
            if (!should) return@LaunchedEffect
            try {
                val decoded = prefetcher.prefetchNextChapterFirstScreen(indexes)
                if (decoded > 0) AppLog.i("ReaderScreen", "prefetched next chapter first screen: $decoded page(s)")
            } finally {
                // 被取消（碰屏、翻走、退出）时把还没人取走的图解掉，别占内存
                if (!currentCoroutineContext().isActive) PagePrefetchCache.discardScope(scope)
            }
        }
        DisposableEffect(Unit) {
            onDispose {
                // 退出阅读器（切话重建也会走到这里）：还在倒计时就记一行，日志能解释「为什么没跳」
                val state = autoNextStateNow.value
                if (state.running) {
                    AppLog.i(
                        "AUTO-NEXT",
                        "leave-reader countdown=${state.remainingMs}ms reason=${AutoNextCancelReason.LEAVE_READER.label}",
                    )
                }
                PagePrefetchCache.clear()
            }
        }
        // instrumentation 控制通道（ReaderHarness）：动作直接落在真实状态上——
        // 翻末屏走 pagerState.scrollToPage、碰屏走 onUserTouchedScreen，和手动操作同一条路径。
        val harnessScope = rememberCoroutineScope()
        // 快捷条的动作列表每次重组都会重建，句柄是 DisposableEffect 里建的，必须走 rememberUpdatedState
        val quickActionsNow = rememberUpdatedState(quickActions)
        val quickActionClickNow = rememberUpdatedState<(QuickAction) -> Unit> { action -> onQuickAction(action) }
        DisposableEffect(pageLoader) {
            val handle = object : ReaderHarness.Handle {
                override fun snapshot() = ReaderHarnessSnapshot(
                    chapterIndex = pageLoader.currentChapterIndex,
                    chapterCount = pageLoader.chapters.size,
                    chapterTitle = pageLoader.chapters.getOrNull(pageLoader.currentChapterIndex)?.title.orEmpty(),
                    screen = pagerState.currentPage,
                    // pagerState.pageCount 就是当前的「屏数」（双页）或页数（单页），实时
                    screenCount = pagerState.pageCount,
                    atEnd = atEnd,
                    appBarVisible = appbarVisible,
                    countdownMs = autoNextStateNow.value.remainingMs,
                    fired = autoNextStateNow.value.fired,
                    cancelReason = autoNextStateNow.value.cancelReason?.label,
                    readingMode = effectiveReadingModeNow.value.name,
                    savedPage = pageLoader.startPage,
                    brightness = brightnessNow.value,
                    quickBar = quickBarStateOf(quickBarVisible, quickActionsNow.value),
                )

                override fun turnToScreen(screen: Int) {
                    val last = pagerState.pageCount - 1
                    harnessScope.launch { pagerState.scrollToPage(screen.coerceIn(0, last.coerceAtLeast(0))) }
                }

                override fun lastScreen() = turnToScreen(pagerState.pageCount - 1)

                override fun switchChapter(index: Int) {
                    pageLoader.saveProgress()
                    pageLoader.chapters.getOrNull(index)?.let { pageLoader.switchChapter(it.id) }
                }

                override fun toggleAppBar() {
                    appbarVisible = !appbarVisible
                }

                override fun touch() = onUserTouchedScreen()

                override fun openQuickBar() {
                    quickBarVisible = true
                }

                override fun closeQuickBar() {
                    quickBarVisible = false
                }

                override fun clickQuickAction(id: String): Boolean {
                    val action = quickActionsNow.value.firstOrNull {
                        it.id.name.equals(id, ignoreCase = true)
                    } ?: return false
                    if (!action.enabled) return false
                    quickActionClickNow.value(action)
                    return true
                }
            }
            ReaderHarness.attach(handle)
            onDispose { ReaderHarness.detach(handle) }
        }
        if (!appbarVisible) {
            if (pageLoader.hasPreviousChapter && atStart) {
                ChapterSwitchHint(
                    text = "上一话",
                    modifier = Modifier.align(hintAlignment(isPrevious = true)),
                ) {
                    pageLoader.saveProgress()
                    pageLoader.previousChapterId()?.let(pageLoader::switchChapter)
                }
            }
            if (pageLoader.hasNextChapter && atEnd) {
                ChapterSwitchHint(
                    text = "下一话",
                    modifier = Modifier.align(hintAlignment(isPrevious = false)),
                ) {
                    pageLoader.saveProgress()
                    pageLoader.nextChapterId()?.let(pageLoader::switchChapter)
                }
            }
        }
        ReaderAppBars(
            visible = appbarVisible,
            autoPagePlaying = autoPagePlaying,
            onToggleAutoPage = {
                if (autoPagePlaying) stopAutoPage("自动翻页已暂停") else startAutoPage()
            },
            title = pageLoader.title,
            isRtl = effectiveReadingMode == ReadingModeType.RIGHT_TO_LEFT ||
                effectiveReadingMode == ReadingModeType.TWO_PAGE_REVERSED,
            showSeekBar = showSeekbar,
            currentPage = syncState.sliderValue,
            totalPages = pageLoader.size,
            onSliderValueChange = syncState::sliderScrollTo,
            onClickChapters = pageLoader.chapters.takeIf { it.isNotEmpty() }?.let {
                {
                    launch {
                        dialog { cont ->
                            fun dispose() {
                                // Material3 的 sheet 会在「用户 dismiss」和「收起动画结束」各回调一次，
                                // 不判重就会二次 resume 续体，直接抛 IllegalStateException 闪退
                                if (cont.isActive) cont.resume(Unit)
                            }
                            ModalBottomSheet(
                                onDismissRequest = { dispose() },
                                modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
                                dragHandle = null,
                                contentWindowInsets = { WindowInsets() },
                            ) {
                                ChapterListSheet(
                                    chapters = pageLoader.chapters,
                                    currentIndex = pageLoader.currentChapterIndex,
                                    onSelect = { chapterId ->
                                        dispose()
                                        launch {
                                            pageLoader.saveProgress()
                                            pageLoader.switchChapter(chapterId)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            },
            onClickSettings = {
                launch {
                    dialog { cont ->
                        fun dispose() {
                            // Material3 的 sheet 会在「用户 dismiss」和「收起动画结束」各回调一次，
                            // 不判重就会二次 resume 续体，直接抛 IllegalStateException 闪退
                            if (cont.isActive) cont.resume(Unit)
                        }
                        var isColorFilter by remember { mutableStateOf(false) }
                        val scrim by animateColorAsState(
                            targetValue = if (isColorFilter) Color.Transparent else BottomSheetDefaults.ScrimColor,
                            label = "ScrimColor",
                        )
                        ModalBottomSheet(
                            onDismissRequest = { dispose() },
                            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
                            // Yeah, I know color state should not be read here, but we have to do it...
                            scrimColor = scrim,
                            dragHandle = null,
                            contentWindowInsets = { WindowInsets() },
                        ) {
                            SettingsPager(isWebtoon = isWebtoon, modifier = Modifier.fillMaxSize()) { page ->
                                isColorFilter = page == 2
                                appbarVisible = !isColorFilter
                            }
                        }
                    }
                }
            },
        )
        // 统一快捷条：底部滑上来，160ms 缓入缓出，不用弹簧、不回弹过冲。
        // 先铺一层透明点击区，只负责「点画面收起」——不铺白色/半透明遮罩。
        if (quickBarVisible) {
            Box(
                Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { quickBarVisible = false },
                    ),
            )
        }
        AnimatedVisibility(
            visible = quickBarVisible,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 20.dp),
            enter = slideInVertically(
                initialOffsetY = { it + 24 },
                animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
            ) + fadeIn(tween(durationMillis = 120)),
            exit = slideOutVertically(
                targetOffsetY = { it + 24 },
                animationSpec = tween(durationMillis = 130, easing = FastOutSlowInEasing),
            ) + fadeOut(tween(durationMillis = 100)),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                QuickActionBar(actions = quickActions, onAction = onQuickAction)
                // 页面级的保存/复制/重试还在这条下面，默认不藏起来（老用户的长按菜单不受影响）；
                // 设置里关掉「长按动作」就只剩五个统一动作，条更干净。
                // 单独给一层底色：文字直接压在图上有时候看不清（深色页、乱背景）。
                if (Settings.readerLongTapAction.value) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        tonalElevation = 2.dp,
                        shadowElevation = 4.dp,
                    ) {
                        TextButton(
                            enabled = quickBarPage != null,
                            onClick = { quickBarPage?.let(openPageSheet) },
                        ) {
                            Text(
                                text = stringResource(R.string.quick_action_page_actions),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }
        }
        // 返回键先收条，别一脚退回列表
        BackHandler(enabled = quickBarVisible) { quickBarVisible = false }
    }
}

context(_: Context, _: DialogState, nav: DestinationsNavigator)
suspend inline fun <T> usePageLoader(args: ReaderScreenArgs, crossinline block: suspend (PageLoader) -> T) = when (args) {
    is ReaderScreenArgs.Gallery -> {
        val info = args.info
        val page = args.page.takeUnless { it == -1 } ?: EhDB.getReadProgress(info.site, info.gid)
        val archive = DownloadManager.getDownloadInfo(info.site, info.gid)?.archiveFile
        if (archive != null) {
            useArchivePageLoader(archive, info, page, info.hasAds, { error("Managed Archive have password???") }, block)
        } else {
            useEhPageLoader(info, page, block)
        }
    }
    is ReaderScreenArgs.Archive -> useArchivePageLoader(
        args.path.toPath(),
        passwdProvider = { invalidator ->
            awaitInputText(
                title = string(R.string.archive_need_passwd),
                hint = string(R.string.archive_passwd),
                onUserDismiss = { nav.popBackStack() },
            ) { text ->
                ensure(text.isNotBlank()) { string(R.string.passwd_cannot_be_empty) }
                ensure(invalidator(text)) { string(R.string.passwd_wrong) }
            }
        },
        block = block,
    )
    is ReaderScreenArgs.Nhentai -> useNhentaiPageLoader(args.id, args.page, block)
    is ReaderScreenArgs.Hitomi -> useHitomiPageLoader(args.id, args.page, block)
    is ReaderScreenArgs.Htmanga -> useHtmangaPageLoader(args.id, args.page, block)
    is ReaderScreenArgs.Picacg -> usePicacgPageLoader(
        id = args.id,
        chapter = args.chapter,
        startPage = args.page,
        onSwitchChapter = { nextChapter ->
            nav.popBackStack()
            nav.navigate(
                ReaderScreenDestination(ReaderScreenArgs.Picacg(args.id, nextChapter, 0)),
            ) {
                launchSingleTop = true
            }
        },
        block = block,
    )
    is ReaderScreenArgs.Jm -> useJmPageLoader(
        albumId = args.albumId,
        chapterId = args.chapterId,
        startPage = args.page,
        onSwitchChapter = { nextChapterId ->
            // 先把阅读器退出栈，再进下一话的首屏，栈里不会越堆越深
            nav.popBackStack()
            nav.navigate(
                ReaderScreenDestination(ReaderScreenArgs.Jm(args.albumId, nextChapterId, 0)),
            ) {
                launchSingleTop = true
            }
        },
        block = block,
    )
}

/** 首/末页时贴在屏幕边缘的半透明「上一话 / 下一话」，点一下切话。 */
@Composable
private fun BoxScope.ChapterSwitchHint(
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(52.dp)
            .background(Color.Black.copy(alpha = 0.28f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text.toCharArray().joinToString("\n"),
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

/** 底部「章节」按钮弹出来的章节表。 */
@Composable
private fun ChapterListSheet(
    chapters: List<PageLoader.ChapterEntry>,
    currentIndex: Int,
    onSelect: (Long) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = "章节（共 ${chapters.size} 话）",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
        )
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(0.75f)) {
            items(chapters.size) { i ->
                val item = chapters[i]
                val selected = i == currentIndex
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(item.id) }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                )
            }
        }
    }
}

@Composable
private fun collectBackgroundColorAsState(): State<Color> {
    val grey = colorResource(com.hippo.ehviewer.R.color.reader_background_dark)
    val dark = isSystemInDarkTheme()
    return Settings.readerTheme.collectAsState { theme ->
        when (theme) {
            0 -> Color.White
            2 -> grey
            3 -> if (dark) grey else Color.White
            else -> Color.Black
        }
    }
}

/** 手动刷新覆盖当前页前后多少页。 */
private const val REFRESH_RADIUS = 10

/**
 * 阅读器右下角的半透明刷新键。
 *
 * 只放在 N 站，因为那边是逐页懒加载：翻太快时后面的页经常停在预览图上，
 * 手动刷一下比等自动补页快得多。已经是原图的页不会被重下。
 */
@Composable
private fun BoxScope.ReaderRefreshButton(
    visible: Boolean,
    onClick: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .navigationBarsPadding()
            .padding(end = 12.dp, bottom = 96.dp),
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.34f))
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = "刷新附近页面",
                tint = Color.White.copy(alpha = 0.92f),
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

/**
 * 阅读器参数 → 站点键（[SiteKey]）。
 *
 * 快捷条的「换源重搜」按站点起搜，`ReaderScreenArgs.Gallery` 里带了 site，
 * 其它源只能从参数的子类型推。archive 是本地压缩包，没有源。
 */
internal fun readerSourceKeyOf(args: ReaderScreenArgs): String? = when (args) {
    is ReaderScreenArgs.Gallery -> args.info.site
    is ReaderScreenArgs.Nhentai -> SiteKey.NHENTAI
    is ReaderScreenArgs.Jm -> SiteKey.JM
    is ReaderScreenArgs.Hitomi -> SiteKey.HITOMI
    is ReaderScreenArgs.Htmanga -> SiteKey.HTMANGA
    is ReaderScreenArgs.Picacg -> SiteKey.PICACG
    is ReaderScreenArgs.Archive -> null
}

/**
 * 阅读器 → 该书的详情页。
 *
 * 必须按 [ReaderScreenArgs] 分站拼路由：一律当 E 站会拿别的站的 id 去请求，必 404
 * （下载页缩略图踩过同一个坑，见 `navToDetail` 的注释）。拿不到路由时返回 null，
 * 快捷条上的「详情」就置灰，而不是点了没反应。
 */
internal fun readerDetailNav(args: ReaderScreenArgs, navigator: DestinationsNavigator): (() -> Unit)? = when (args) {
    is ReaderScreenArgs.Gallery -> ({ navigator.navigate(args.info.asDst()) })
    is ReaderScreenArgs.Nhentai -> ({ navigator.navigate(NhentaiDetailScreenDestination(NhentaiDetailArgs(args.id))) })
    is ReaderScreenArgs.Jm -> ({ navigator.navigate(JmDetailScreenDestination(JmDetailArgs(args.albumId))) })
    is ReaderScreenArgs.Hitomi -> ({ navigator.navigate(HitomiDetailScreenDestination(HitomiDetailArgs(args.id))) })
    is ReaderScreenArgs.Htmanga -> ({ navigator.navigate(HtmangaDetailScreenDestination(HtmangaDetailArgs(args.id))) })
    is ReaderScreenArgs.Picacg -> ({ navigator.navigate(PicacgDetailScreenDestination(args.id)) })
    is ReaderScreenArgs.Archive -> null
}

/**
 * 换源重搜的搜索词。
 *
 * E 站的标题是「[社团] 名字 [语言] (角色)」这种完整格式，整串拿去 N/H 搜基本搜不到；
 * 用 `EhUtils.extractTitle` 剥出作品名。别的源标题本来就干净，原样用。
 */
internal fun quickSourceQuery(sourceKey: String?, title: String): String {
    val raw = title.trim()
    if (raw.isEmpty()) return ""
    return if (sourceKey == SiteKey.EH) (EhUtils.extractTitle(raw) ?: raw).trim() else raw
}
