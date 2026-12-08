package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ehviewer.core.reader.AUTO_NEXT_CHAPTER_STEP_MS
import com.ehviewer.core.reader.AutoNextCancelReason
import com.ehviewer.core.reader.AutoNextChapterState
import com.ehviewer.core.reader.AutoPageController
import com.ehviewer.core.reader.PageZoom
import com.ehviewer.core.reader.PageZoomRules
import com.ehviewer.core.reader.PrefetchDecision
import com.ehviewer.core.reader.PrefetchSkip
import com.ehviewer.core.reader.TwoPagePager
import com.ehviewer.core.reader.autoNextChapterCancel
import com.ehviewer.core.reader.autoNextChapterEvaluate
import com.ehviewer.core.reader.autoNextChapterTick
import com.ehviewer.core.reader.decideNextChapterPrefetch
import com.hippo.ehviewer.ios.download.DownloadStore
import com.hippo.ehviewer.ios.net.IosLog
import com.hippo.ehviewer.ios.source.ReadProgress
import com.hippo.ehviewer.ios.source.Site
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * iOS 阅读器。
 *
 * 第二批能力都在这里编排：双页、自动翻页、点按区域、自定义亮度、可隐藏底栏。
 * 分屏和计时两个纯逻辑来自 core（`com.ehviewer.core.reader`），和 Android 共用；
 * iOS 独有的是传输/渲染（每页一次 Coil 请求，没有 PageLoader）。
 *
 * 进度一律存「逻辑页号」，双页时用 [TwoPagePager.screenToFirstPage] 换算后落盘，
 * 单页/双页切换不会丢进度。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    site: Site,
    galleryId: Long,
    title: String,
    pageRefs: List<PageRef>,
    onBack: () -> Unit,
    /**
     * 下载目录的键（字符串 gallery id）。
     *
     * 一般等于 `galleryId.toString()`；picacg 的 id 是 24 位十六进制、装不进 Long，
     * 下载目录用的是完整字符串（`GID_TEXT`），所以阅读器得能分开「进度用的 Long」和
     * 「找目录用的字符串」。别的源不传就是老行为。
     */
    galleryKey: String = galleryId.toString(),
    /**
     * 是否优先读下载目录里的本地文件（默认 true）。
     *
     * 只有冒烟的「离线对照组」会传 false：那一路故意不带本地路径、只能走网络，
     * 用来证明断网时「能出图」确实是本地文件的功劳，而不是 Coil 缓存或别的兜底。
     */
    allowLocalFiles: Boolean = true,
    /** 多话本：当前是第几话（0 基）。单话本传 0。 */
    chapterIndex: Int = 0,
    /** 多话本的章节名；单话本传空列表（底栏不显示章节行）。 */
    chapterTitles: List<String> = emptyList(),
    /** 点章节 chip / 「下一話」时回调；没传就是只读展示。 */
    onSelectChapter: ((Int) -> Unit)? = null,
    /**
     * 冒烟专用：启动后模拟一次边缘轻点（`"left"` / `"right"`），走和手势**完全相同**的
     * `resolveTapAction` + `turn`，用来验证 RTL 下有效翻页方向没被任何入口抢走。
     * 正式包恒为 null。
     */
    smokeTap: String? = null,
    /**
     * 下一话首屏预取的开关。
     *
     * 正式包恒为 true；冒烟的「改前对照」路线传 false，这样同一份构建、同一个夹具里
     * 能跑出「预取 / 不预取」两组耗时，不用跨构建比。
     */
    prefetchEnabled: Boolean = true,
    /**
     * 双页「贴中线」开关（默认 true，和 Android 一致）。
     *
     * 正式包不暴露这个参数：Android 也没有设置项，贴不贴由 core 的 [com.ehviewer.core.reader.TwoPageGlue]
     * 按两页比例自己判断。这里留一个入口只给冒烟拍「贴之前」的对照图，否则没有可比的老图。
     */
    twoPageGlue: Boolean = true,
    /**
     * 冒烟专用：停在末屏 N 毫秒后自动切下一话（正式包恒 null）。
     *
     * 走的是和底栏「下一話」完全相同的 `onSelectChapter`，不绕过切话逻辑。
     */
    smokeNextAfterMs: Long? = null,
    /**
     * 冒烟专用：进阅读器 N 毫秒后自动返回（正式包恒 null）。
     *
     * 用来验「退出阅读器放掉预取缓存」——走的是和返回按钮同一个 `onBack`。
     */
    smokeBackAfterMs: Long? = null,
    /**
     * 冒烟专用：启动后 2s 模拟一次双击缩放，2.5s 后翻一页（正式包恒 false）。
     *
     * 真双指捏合没法用冒烟注入，这条只验「双击 → 缩放态 → 翻页 → 复位」这条链。
     */
    smokeZoom: Boolean = false,
    /**
     * 冒烟专用：启动后按脚本逐项改阅读器设置，每次改完打一行**当时**的派生状态（正式包恒 false）。
     *
     * 判据是「改完不离开阅读器，下一行日志里的派生值就变了」——这正是书虫在 Android 上做的九项审计。
     * 日志里的值取自 [liveState]（每次组合 `SideEffect` 刷新），**不是**启动时固化的快照。
     */
    smokePrefs: Boolean = false,
    /**
     * 冒烟专用：进阅读器 N 毫秒后把「封面独占」切一次（正式包恒 null）。
     *
     * 用来证明这项设置是**立刻生效**的：同一个进程里切前切后各截一张，
     * 第一屏的页数应当从 1 变 2（或反过来），而不是退出重进才变。
     */
    smokeCoverToggleMs: Long? = null,
    /**
     * 冒烟专用：进阅读器 N 毫秒后模拟**碰屏**（正式包恒 null）。
     *
     * 走的是和真实手势同一个 [onUserTouchedScreen]：取消自动衔接倒计时 + 放掉下一话预取。
     * 这样「碰屏取消倒计时」验的是产品那条路径，不是直接改状态。
     */
    smokeTouchAfterMs: Long? = null,
    modifier: Modifier = Modifier,
) {
    // 切话耗时观测：章节变了才重新起跑（判据见 NextChapterPrefetch.kt 的 ReaderPerf）
    ReaderPerf.ensureChapter(chapterIndex)

    // ---------- 设置（改了立刻写回 Prefs） ----------
    var horizontal by remember { mutableStateOf(ReaderPrefs.horizontal) }
    var twoPage by remember { mutableStateOf(ReaderPrefs.twoPage) }
    var twoPageReversed by remember { mutableStateOf(ReaderPrefs.twoPageReversed) }
    // 封面独占：默认 true（和 Android 同一个语义，缺省也是 true）
    var coverAlone by remember { mutableStateOf(ReaderPrefs.twoPageCoverAlone) }
    var autoEnabled by remember { mutableStateOf(ReaderPrefs.autoPage) }
    var autoInterval by remember { mutableIntStateOf(ReaderPrefs.autoPageInterval) }
    var autoLoop by remember { mutableStateOf(ReaderPrefs.autoPageLoop) }
    var brightnessOn by remember { mutableStateOf(ReaderPrefs.brightness) }
    var brightnessValue by remember { mutableStateOf(ReaderPrefs.brightnessValue) }
    var tapPreset by remember { mutableStateOf(TapPreset.fromValue(ReaderPrefs.tapPreset)) }
    var tapInvert by remember { mutableStateOf(TapInvert.fromValue(ReaderPrefs.tapInvert)) }
    var barsVisible by remember { mutableStateOf(true) }
    // iOS 进阅读器默认就带顶栏/底栏（Android 是沉浸式），所以不能直接拿 barsVisible 当「用户打开了菜单」：
    // 只有用户**自己**把栏切出来过才算 appbar 打开，否则一进阅读器自动衔接永远起不来。
    var barsToggledByUser by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<String?>(null) }
    // 读完自动进下一话（默认关，缺省值和 Android 的 reader_auto_next_chapter 一致）
    var autoNextEnabled by remember { mutableStateOf(ReaderPrefs.autoNextChapter) }

    val vertical = !horizontal
    // 本地优先：这本已经下载完就直接读盘（离线也能看），没下完的一页不改、照旧走网络
    val pages = remember(pageRefs, site, galleryId, galleryKey, allowLocalFiles, chapterIndex) {
        val local = if (allowLocalFiles) {
            DownloadStore.chapterLocalPages(site, galleryKey, chapterIndex)
        } else {
            null
        }
        if (local == null || local.size != pageRefs.size) {
            pageRefs
        } else {
            pageRefs.mapIndexed { index, ref -> ref.copy(localPath = local[index]) }
        }
    }
    // 纵向连续滚动不支持双页（和 Android 一致：退回单页）
    val twoPageActive = twoPage && !vertical
    val pager = remember(pages.size, twoPageActive, twoPageReversed, coverAlone) {
        if (twoPageActive) {
            TwoPagePager(pageCount = pages.size, coverAlone = coverAlone, reversed = twoPageReversed)
        } else {
            null
        }
    }
    val screenCount = pager?.screenCount ?: pages.size

    // ---------- 进度 ----------
    // key 和详情页的「續讀」共用 ReadProgress，别在两处各拼一遍字符串
    // 多话本的进度按话分开：第 1 话读到第 3 页，不该让第 2 话也从第 3 页开始
    val chapterKey = if (chapterTitles.size > 1) chapterIndex else null
    val progressKey = ReadProgress.keyOf(site, galleryId, chapterKey)
    val startPage = remember(galleryId, pages.size) {
        ReadProgress.resumePage(site, galleryId, pages.size, chapterKey) ?: 0
    }
    val pagerState = rememberPagerState(
        initialPage = pager?.pageToScreen(startPage) ?: startPage,
    ) { screenCount }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = startPage)

    val shownPage = if (vertical) {
        listState.firstVisibleItemIndex
    } else {
        pager?.screenToFirstPage(pagerState.currentPage) ?: pagerState.currentPage
    }
    // 首帧的 currentPage 可能还是 0（pager 尚未按 initialPage 落位），
    // 这时候写进度会把用户的阅读位置覆盖成第 1 页 —— 所以等一小会儿再开始记
    var progressArmed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(400)
        progressArmed = true
    }
    LaunchedEffect(shownPage, progressKey) {
        if (progressArmed) ReadProgress.write(site, galleryId, shownPage, chapterKey)
    }
    // 退出时再落一次：LaunchedEffect 有可能赶不上销毁（用户直接点返回、或系统回收），
    // 所以这里用 rememberUpdatedState 抓最新页号，DisposableEffect 里补一刀。
    val latestPage by rememberUpdatedState(shownPage)
    val latestArmed by rememberUpdatedState(progressArmed)
    DisposableEffect(Unit) {
        onDispose {
            // 还没 arm 就被关掉（刚进来就退出）时不要写，否则会把原进度覆盖成第 1 页
            if (latestArmed) ReadProgress.write(site, galleryId, latestPage, chapterKey)
        }
    }

    // 切模式时对齐到当前页（单页 ↔ 双页屏号换算）
    LaunchedEffect(horizontal, twoPageActive) {
        if (horizontal) {
            pagerState.scrollToPage(pager?.pageToScreen(shownPage) ?: shownPage)
        }
    }

    // 封面独占开/关会换掉整张「屏号 ↔ 页号」表：同一个屏号在新规则下可能是另外两页。
    // 所以关掉开关时不能原地不动（用户会从第 1 页跳到第 2 页），要按新规则滚回原来的逻辑页。
    var pendingCoverRealign by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(coverAlone) {
        val target = pendingCoverRealign ?: return@LaunchedEffect
        pendingCoverRealign = null
        if (twoPageActive) {
            val screen = (pager?.pageToScreen(target) ?: target)
                .coerceIn(0, (screenCount - 1).coerceAtLeast(0))
            pagerState.scrollToPage(screen)
            IosLog.append("[cover] realign page=$target -> screen=$screen coverAlone=$coverAlone")
        }
    }

    // ---------- 亮度：进阅读器设，退出还原 ----------
    val originalBrightness = remember { ScreenBrightness.current() }
    LaunchedEffect(brightnessOn, brightnessValue) {
        if (brightnessOn) ScreenBrightness.set(brightnessValue)
    }
    DisposableEffect(Unit) {
        onDispose { ScreenBrightness.restore(originalBrightness) }
    }

    // ---------- 自动翻页 ----------
    val scope = rememberCoroutineScope()
    val autoController = remember { AutoPageController(autoInterval * 1000L, autoLoop) }
    // core 的控制器只有普通 var，UI 自己镜像 Compose state
    var autoPlaying by remember { mutableStateOf(autoEnabled) }

    // ---------- 审计用的实时快照 ----------
    // 书虫那两轮被「闭包固化了首次组合的值」坑过（effectiveReadingMode / screenCount / brightness），
    // iOS 这边同样存在这个风险：LaunchedEffect 的 lambda 捕获的是**组合时的 val**（`vertical`、`pager`）。
    // 所以审计日志一律读这个由 SideEffect 每次组合刷新的字符串，不读捕获的 val。
    val liveState = remember { mutableStateOf("") }
    SideEffect {
        val verticalNow = !horizontal
        val twoPageNow = twoPage && !verticalNow
        val next =
            "horizontal=$horizontal vertical=$verticalNow twoPage=$twoPage " +
                "twoPageActive=$twoPageNow reversed=$twoPageReversed coverAlone=$coverAlone glue=$twoPageGlue " +
                "screenCount=${if (twoPageNow) (pager?.screenCount ?: -1) else pages.size} " +
                "screen0Pages=${if (twoPageNow) (pager?.pagesAt(0)?.size ?: -1) else 1} " +
                "page=${pagerState.currentPage} tapPreset=${tapPreset.name} tapInvert=${tapInvert.name} " +
                "auto=$autoEnabled/${autoInterval}s playing=$autoPlaying autoNext=$autoNextEnabled " +
                "brightness=$brightnessOn/$brightnessValue"
        if (liveState.value != next) liveState.value = next
    }

    LaunchedEffect(autoInterval, autoLoop) {
        autoController.setIntervalMs(autoInterval * 1000L)
        autoController.setLoop(autoLoop)
    }
    fun pauseAuto(showHint: Boolean) {
        autoController.pause()
        autoPlaying = false
        if (showHint) hint = "自动翻页已暂停"
    }

    // ---------- 设置项的应用入口 ----------
    // 弹窗和冒烟都走这几个函数，不各写一遍：否则「冒烟改了状态但没写回 Prefs」这种假绿验不出来。
    fun applyHorizontal(on: Boolean) {
        horizontal = on
        ReaderPrefs.horizontal = on
    }

    fun applyTwoPage(on: Boolean) {
        twoPage = on
        ReaderPrefs.twoPage = on
    }

    fun applyTwoPageReversed(on: Boolean) {
        twoPageReversed = on
        ReaderPrefs.twoPageReversed = on
    }

    /**
     * 封面独占（双页时第 1 页单独一屏）。
     *
     * 改完立刻生效：`pager` 的 remember key 里有 [coverAlone]，分屏表当场重建；
     * 同时把当前逻辑页记下来，重建后按新表滚回同一页（见上面的 pendingCoverRealign）。
     */
    fun applyCoverAlone(on: Boolean) {
        if (on == coverAlone) return
        pendingCoverRealign = shownPage
        coverAlone = on
        ReaderPrefs.twoPageCoverAlone = on
    }

    fun applyAutoPage(on: Boolean) {
        autoEnabled = on
        ReaderPrefs.autoPage = on
        // 这个开关就是播放开关：关掉要立刻停（否则「关了它还在翻」就是没生效）
        if (on) {
            autoPlaying = true
        } else if (autoPlaying) {
            pauseAuto(showHint = false)
        }
    }

    fun applyAutoInterval(value: Int) {
        autoInterval = value
        ReaderPrefs.autoPageInterval = value
    }

    fun applyAutoLoop(on: Boolean) {
        autoLoop = on
        ReaderPrefs.autoPageLoop = on
    }

    fun applyBrightness(on: Boolean) {
        brightnessOn = on
        ReaderPrefs.brightness = on
        if (!on) ScreenBrightness.restore(originalBrightness)
    }

    fun applyBrightnessValue(value: Float) {
        brightnessValue = value
        ReaderPrefs.brightnessValue = value
    }

    fun applyTapPreset(preset: TapPreset) {
        tapPreset = preset
        ReaderPrefs.tapPreset = preset.value
    }

    /** 读完自动进下一话（默认关）。改完立刻生效：状态机下一帧重新评估。 */
    fun applyAutoNextChapter(on: Boolean) {
        autoNextEnabled = on
        ReaderPrefs.autoNextChapter = on
    }

    fun applyTapInvert(invert: TapInvert) {
        tapInvert = invert
        ReaderPrefs.tapInvert = invert.value
    }

    // 冒烟：进阅读器 N 毫秒后切一次「封面独占」（正式包恒 null）。
    // 一个进程里前后各截一张，判据是「不退出阅读器，第一屏就从 1 页变 2 页」——
    // 只截两张不同进程的图证明不了「立刻生效」，那可能是重启才起的效。
    LaunchedEffect(smokeCoverToggleMs) {
        val wait = smokeCoverToggleMs ?: return@LaunchedEffect
        delay(wait)
        val before = coverAlone
        val pageBefore = shownPage
        applyCoverAlone(!before)
        // 等一帧让 SideEffect 刷新派生值，把**切换后**的 screenCount / screen0Pages 记下来：
        // 判据是 1 → 2（第一屏页数），不用只看截图
        delay(800)
        IosLog.append("[cover] smoke toggle coverAlone $before -> $coverAlone page=$pageBefore | ${liveState.value}")
    }


    LaunchedEffect(autoPlaying, autoInterval, autoLoop, horizontal, twoPageActive) {
        if (!autoPlaying) return@LaunchedEffect
        if (vertical) {
            // 条漫没有「下一页」，自动翻页只对横向有效
            autoPlaying = false
            hint = "纵向滚动模式不支持自动翻页"
            return@LaunchedEffect
        }
        autoController.start()
        val ended = autoController.run(
            current = { pagerState.currentPage },
            last = { pagerState.pageCount - 1 },
            onNext = {
                val next = pagerState.currentPage + 1
                if (next >= pagerState.pageCount) {
                    false
                } else {
                    pagerState.animateScrollToPage(next)
                    true
                }
            },
            onLoop = {
                pagerState.scrollToPage(0)
                true
            },
        )
        // run 在到末尾或被暂停时自己 pause 了，这里同步 UI
        autoPlaying = false
        hint = if (ended) "已到最后一页" else hint
    }

    // ---------- 点按区域 ----------
    fun turn(delta: Int) {
        if (autoPlaying) pauseAuto(showHint = false)
        scope.launch {
            if (vertical) {
                val target = (listState.firstVisibleItemIndex + delta)
                    .coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                listState.animateScrollToItem(target)
            } else {
                val target = (pagerState.currentPage + delta).coerceIn(0, (screenCount - 1).coerceAtLeast(0))
                pagerState.animateScrollToPage(target)
            }
        }
    }

    // 「下一話」的边界按**屏**算（双页一屏两页，末屏不等于末页）：和 Android 的 lastPagerIndex 同口径
    val lastScreenIndex = if (vertical) {
        (pages.size - 1).coerceAtLeast(0)
    } else {
        (screenCount - 1).coerceAtLeast(0)
    }
    val currentScreenIndex = if (vertical) listState.firstVisibleItemIndex else pagerState.currentPage
    val atLastScreen = currentScreenIndex >= lastScreenIndex

    // ---------- 读完自动进下一话（默认关，判据全在 core） ----------
    // 语义和缺省值对齐 Android 的 `Settings.autoNextChapter`（`reader_auto_next_chapter`，默认 false）：
    // 停在末屏两秒（三档 × 700ms）就切下一话第 1 页；碰屏/开顶栏/翻走/最后一话/条漫都取消或不启动。
    // 判据用 core 的 `AutoNextChapter`——2026-12-08 从 app 搬进 core 的同一份，iOS 不写第二遍。
    var autoNextState by remember { mutableStateOf(AutoNextChapterState()) }
    // 「有没有下一话」和 `hasNextChapter` 不同：后者还要求「已经在末屏」，而状态机自己收 atEnd
    val autoNextHasNext = chapterIndex + 1 < chapterTitles.size && onSelectChapter != null
    // 「菜单打开」= 设置弹窗在，或者用户自己把栏切出来了（见 barsToggledByUser 的注释）
    val autoNextAppBar = settingsOpen || (barsVisible && barsToggledByUser)

    fun logAutoNext(event: String) {
        val state = autoNextState
        IosLog.append(
            "[auto-next] $event chapter=${chapterIndex + 1}/${chapterTitles.size.coerceAtLeast(1)} " +
                "title=${chapterTitles.getOrNull(chapterIndex)?.ifBlank { "-" } ?: "-"} " +
                "screen=${currentScreenIndex + 1}/${lastScreenIndex + 1} atEnd=$atLastScreen " +
                "countdown=${state.remainingMs}ms reason=${state.cancelReason?.label ?: "-"} fired=${state.fired}",
        )
    }

    /**
     * 用户碰屏：取消自动衔接倒计时，并放掉下一话预取。
     *
     * 真实手势和冒烟（`smokeTouchAfterMs`）都走这一条，不各写一份——
     * 否则验出来的是「冒烟能取消、真手不能」这种假绿。
     */
    fun onUserTouchedScreen() {
        if (autoNextState.running) {
            autoNextState = autoNextChapterCancel(autoNextState, AutoNextCancelReason.TOUCH)
            logAutoNext("cancel")
        }
        NextChapterPrefetch.clear("碰屏")
    }

    // 自动衔接：末屏倒计时。四类中断（碰屏 / 开顶栏 / 翻走 / 关开关）都由 core 的 evaluate 判，
    // 这里只负责「按 700ms 走三档、走完切话」——和 Android 的 LaunchedEffect 同结构。
    LaunchedEffect(autoNextEnabled, chapterIndex, atLastScreen, vertical, autoNextAppBar) {
        val evaluated = autoNextChapterEvaluate(
            state = autoNextState,
            enabled = autoNextEnabled,
            webtoon = vertical,
            hasNextChapter = autoNextHasNext,
            atEnd = atLastScreen,
            appBarVisible = autoNextAppBar,
        )
        if (evaluated != autoNextState) {
            autoNextState = evaluated
            logAutoNext(if (evaluated.running) "start" else "skip")
        }
        if (!evaluated.running) return@LaunchedEffect
        while (true) {
            delay(AUTO_NEXT_CHAPTER_STEP_MS)
            // 期间碰了屏幕：状态机已经被 onUserTouchedScreen 取消
            if (!autoNextState.running) return@LaunchedEffect
            val ticked = autoNextChapterTick(autoNextState)
            autoNextState = ticked
            logAutoNext(if (ticked.fired) "fire" else "tick")
            if (ticked.fired) break
            if (!ticked.running) return@LaunchedEffect
        }
        val next = chapterIndex + 1
        IosLog.append("[auto-next] switch chapter=${chapterIndex + 1} -> ${next + 1}")
        // 走的是和底栏「下一話」完全相同的回调；切话后 chapterIndex 变，新话从第 1 页开始
        onSelectChapter?.invoke(next)
    }

    // ---------- 缩放 ----------
    // 缩放态**按屏一份**（core 的 `zoomOwnerOf`）：单页模式一页一屏、双页模式一屏两页共用。
    // 纵向条漫是「一根长条」，整根一份，不跟着滚动位置重置。
    val zoomKey = if (vertical) -1 else pagerState.currentPage
    val pageZoom = remember(zoomKey, pages) { mutableStateOf(PageZoom.NONE) }
    // 三种模式现在都能缩放：横向单页、双页一屏（整屏）、纵向条漫（只横向平移）

    val gestureModifier = Modifier.pointerInput(tapPreset, tapInvert, vertical, twoPageActive) {
        detectTapGestures(
            onDoubleTap = { _ ->
                onUserTouchedScreen()
                val before = pageZoom.value
                pageZoom.value = PageZoomRules.doubleTap(before)
                IosLog.append(
                    "[zoom] double-tap screen=$zoomKey pagesPerScreen=${
                        if (twoPageActive) (pager?.pagesAt(pagerState.currentPage)?.size ?: 1) else 1
                    } ${before.scale} -> ${pageZoom.value.scale}",
                )
            },
        ) { offset ->
            // 碰屏：取消自动衔接倒计时 + 放掉预取（和 Android 的 NextChapterPrefetchGate.onTouch 同语义）：
            // 用户已经动手了，接着可能翻走或退出，别在后台占着内存
            onUserTouchedScreen()
            // 缩放中单点 = 出/收菜单，不翻页：Android 手势矩阵里验过这条
            // （缩放中单点中心出菜单、点边不翻页），这边跟着对齐。
            if (pageZoom.value.zoomed) {
                barsVisible = !barsVisible
                barsToggledByUser = true
                return@detectTapGestures
            }
            val width = size.width.toFloat().takeIf { it > 0f } ?: return@detectTapGestures
            val height = size.height.toFloat().takeIf { it > 0f } ?: return@detectTapGestures
            val action = resolveTapAction(
                preset = tapPreset,
                vertical = vertical,
                x = offset.x / width,
                y = offset.y / height,
                invert = tapInvert,
            )
            when (action) {
                TapAction.PREV -> turn(-1)
                TapAction.NEXT -> turn(1)
                TapAction.MENU -> {
                    barsVisible = !barsVisible
                    barsToggledByUser = true
                }
                TapAction.NONE -> Unit
            }
        }
    }

    // 提示 HUD 两秒后自动消失
    LaunchedEffect(hint) {
        if (hint != null) {
            delay(2_000)
            hint = null
        }
    }

    // 冒烟：首屏模拟一次边缘轻点。和手势走同一条解析路径，不绕过 resolveTapAction，
    // 所以「点下去没翻页/跳错话」这种问题能在这里复现出来。
    LaunchedEffect(smokeTap) {
        val edge = smokeTap ?: return@LaunchedEffect
        delay(1_500)
        // 真实手势的第一件事就是放掉预取 + 取消自动衔接，冒烟也照做，否则验出来的是「假点击」
        onUserTouchedScreen()
        IosLog.append("[smoke] smoke-tap edge=$edge")
        val x = if (edge == "left") 0.05f else 0.95f
        // 注意别用上面的 `vertical`（组合期算出来的 val，会是启动时的快照）：
        // 这里从 state 现算，和真实手势同口径
        val action = resolveTapAction(
            preset = tapPreset,
            vertical = !horizontal,
            x = x,
            y = 0.5f,
            invert = tapInvert,
        )
        when (action) {
            TapAction.PREV -> turn(-1)
            TapAction.NEXT -> turn(1)
            TapAction.MENU -> barsVisible = !barsVisible
            TapAction.NONE -> Unit
        }
        hint = "冒烟${edge}缘 → ${action.name}"
    }
    val hasNextChapter = atLastScreen && chapterIndex + 1 < chapterTitles.size && onSelectChapter != null
    val chapterLabel = chapterTitles.getOrNull(chapterIndex)

    // ---------- 切话：pager/list 回到新话第 1 页 ----------
    // rememberPagerState 只在首次组合时用 initialPage；章节变了它还停在原来的屏号，
    // 于是「末屏点下一話」会落到新话的末屏。这里自己对齐（Android 是靠重建 ReaderScreen）。
    var lastChapter by remember { mutableStateOf(chapterIndex) }
    LaunchedEffect(chapterIndex) {
        if (lastChapter == chapterIndex) return@LaunchedEffect
        lastChapter = chapterIndex
        // 上一话触发过 fired=true，不复位的话新话末屏永远不会再倒计时
        autoNextState = AutoNextChapterState()
        pagerState.scrollToPage(0)
        listState.scrollToItem(0)
        IosLog.append("[reader] switch chapter=${chapterIndex + 1} -> page 1")
    }

    // ---------- 下一话首屏预取 ----------
    // 停在末屏（「下一話」出现）时，把下一话第一屏的本地文件读进来 + 解码，
    // 切话后 LocalPageImage 直接取缓存。判据在 core，和 Android 同口径。
    LaunchedEffect(chapterIndex, hasNextChapter, vertical, prefetchEnabled, twoPageActive) {
        val firstScreenPages = if (twoPageActive) (pager?.pagesAt(0) ?: listOf(0)) else listOf(0)
        val localPages = if (atLastScreen && onSelectChapter != null) {
            runCatching { DownloadStore.chapterLocalPages(site, galleryKey, chapterIndex + 1) }.getOrNull()
        } else {
            null
        }
        val decision = decideNextChapterPrefetch(
            atLastScreen = atLastScreen,
            vertical = vertical,
            enabled = prefetchEnabled && onSelectChapter != null,
            chapterIndex = chapterIndex,
            chapterCount = chapterTitles.size,
            nextChapterLocal = localPages != null,
            alreadyPrefetched = NextChapterPrefetch.isReadyFor(chapterIndex + 1),
            firstScreenPages = firstScreenPages,
        )
        when (decision) {
            is PrefetchDecision.Skip -> {
                IosLog.append("[prefetch] skip reason=${decision.reason.label} chapter=${chapterIndex + 1}")
                when (decision.reason) {
                    // 翻走 / 离开末屏：这次预取作废，放掉
                    PrefetchSkip.NOT_LAST_SCREEN -> NextChapterPrefetch.clear("离开末屏")
                    PrefetchSkip.DISABLED -> NextChapterPrefetch.clear("预取已关")
                    else -> Unit
                }
            }

            is PrefetchDecision.Start -> NextChapterPrefetch.prefetch(
                site = site,
                galleryKey = galleryKey,
                chapterIndex = decision.chapterIndex,
                pageIndices = decision.pages,
            )
        }
    }

    // 冒烟：N 毫秒后碰一下屏幕（走真实手势同一条 onUserTouchedScreen）
    LaunchedEffect(smokeTouchAfterMs) {
        val wait = smokeTouchAfterMs ?: return@LaunchedEffect
        delay(wait)
        IosLog.append("[smoke] auto-next touch at ${wait}ms")
        onUserTouchedScreen()
    }

    // 设置即时生效冒烟：逐项改，每改一项打一行「当时的派生状态」
    LaunchedEffect(smokePrefs) {
        if (!smokePrefs) return@LaunchedEffect
        delay(2_000)
        applyTwoPage(true)
        delay(500)
        IosLog.append("[prefs] twoPage=true -> ${liveState.value}")

        delay(1_200)
        applyTwoPageReversed(true)
        delay(500)
        IosLog.append("[prefs] twoPageReversed=true -> ${liveState.value}")

        delay(1_200)
        applyAutoPage(true)
        applyAutoInterval(3)
        delay(500)
        IosLog.append("[prefs] autoPage=true(3s) -> ${liveState.value}")
        // 3 秒一动，等 4 秒看页号有没有自己往前走
        delay(4_000)
        IosLog.append("[prefs] autoPage tick -> ${liveState.value}")
        applyAutoPage(false)

        delay(1_200)
        applyTapInvert(TapInvert.HORIZONTAL)
        delay(500)
        IosLog.append("[prefs] tapInvert=水平 -> ${liveState.value}")
        // 用**当前**的 tapInvert 解析一次左缘：反转后左缘应该是下一页
        val action = resolveTapAction(
            preset = tapPreset,
            vertical = !horizontal,
            x = 0.05f,
            y = 0.5f,
            invert = tapInvert,
        )
        IosLog.append("[prefs] tap 左缘 -> action=$action")

        delay(800)
        applyBrightness(true)
        applyBrightnessValue(0.35f)
        delay(1_000)
        IosLog.append(
            "[prefs] brightness=on(0.35) screen=${ScreenBrightness.current()} -> ${liveState.value}",
        )
        applyBrightness(false)

        delay(800)
        applyTwoPage(false)
        applyTwoPageReversed(false)
        delay(500)
        IosLog.append("[prefs] twoPage=false -> ${liveState.value}")

        delay(800)
        applyHorizontal(false)
        delay(600)
        IosLog.append("[prefs] horizontal=false -> ${liveState.value}")
    }

    // 缩放冒烟：2s 双击放大 → 2.5s 后翻一页（新页应该是 1f）
    LaunchedEffect(smokeZoom) {
        if (!smokeZoom) return@LaunchedEffect
        delay(2_000)
        pageZoom.value = PageZoomRules.doubleTap(pageZoom.value)
        // zoomKey 是组合期算的 val，这里现算一次（同一类「快照固化」风险）
        val zoomKeyNow = if (!horizontal) -1 else pagerState.currentPage
        IosLog.append("[zoom] smoke double-tap key=$zoomKeyNow scale=${pageZoom.value.scale}")
        delay(2_500)
        if (vertical) {
            // 条漫：缩放后还要能上下滚（这条是这个模式的判据）
            val before = listState.firstVisibleItemIndex
            val target = (before + 2).coerceAtMost((pages.size - 1).coerceAtLeast(0))
            listState.animateScrollToItem(target)
            delay(600)
            IosLog.append(
                "[zoom] vertical scroll $before -> ${listState.firstVisibleItemIndex} " +
                    "scale=${pageZoom.value.scale}",
            )
        } else {
            turn(1)
        }
    }
    LaunchedEffect(pagerState.currentPage, smokeZoom) {
        if (!smokeZoom) return@LaunchedEffect
        IosLog.append(
            "[zoom] page=${pagerState.currentPage} scale=${pageZoom.value.scale} " +
                "offset=${pageZoom.value.offsetX.toInt()}",
        )
    }

    // 冒烟：停在末屏 N 毫秒后自动切下一话，走和底栏「下一話」同一条回调
    LaunchedEffect(smokeNextAfterMs, chapterIndex) {
        val wait = smokeNextAfterMs ?: return@LaunchedEffect
        delay(wait)
        val next = chapterIndex + 1
        if (next < chapterTitles.size) {
            IosLog.append("[smoke] auto-next chapter=${chapterIndex + 1} -> ${next + 1}")
            onSelectChapter?.invoke(next)
        }
    }

    // 冒烟：N 毫秒后自动返回（走和返回按钮同一个 onBack）
    LaunchedEffect(smokeBackAfterMs) {
        val wait = smokeBackAfterMs ?: return@LaunchedEffect
        delay(wait)
        IosLog.append("[smoke] smoke-back from chapter=${chapterIndex + 1}")
        onBack()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = Color(0xFF111111),
        topBar = {
            if (barsVisible) {
                TopAppBar(
                    title = {
                        Text(
                            if (chapterLabel != null) "$title · $chapterLabel  (${pages.size})"
                            else "$title  (${pages.size})",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
                )
            }
        },
        bottomBar = {
            if (barsVisible) {
                ReaderBottomBar(
                    page = shownPage,
                    total = pages.size,
                    onSeek = { target ->
                        if (autoPlaying) pauseAuto(showHint = false)
                        scope.launch {
                            if (vertical) {
                                listState.scrollToItem(target.coerceIn(0, (pages.size - 1).coerceAtLeast(0)))
                            } else {
                                pagerState.scrollToPage(
                                    (pager?.pageToScreen(target) ?: target)
                                        .coerceIn(0, (screenCount - 1).coerceAtLeast(0)),
                                )
                            }
                        }
                    },
                    autoPlaying = autoPlaying,
                    autoSupported = !vertical,
                    onToggleAuto = {
                        if (autoPlaying) pauseAuto(showHint = true) else autoPlaying = true
                    },
                    onOpenSettings = { settingsOpen = true },
                    chapterTitles = chapterTitles,
                    currentChapter = chapterIndex,
                    onSelectChapter = onSelectChapter,
                    hasNextChapter = hasNextChapter,
                    onNextChapter = {
                        if (autoPlaying) pauseAuto(showHint = false)
                        onSelectChapter?.invoke(chapterIndex + 1)
                    },
                )
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(Color(0xFF111111))
                .then(gestureModifier),
        ) {
            when {
                vertical -> LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    itemsIndexed(pages) { index, page ->
                        val zoom = pageZoom.value
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .graphicsLayer {
                                    scaleX = zoom.scale
                                    scaleY = zoom.scale
                                    // 条漫不做纵向平移：上下是滚动，不是挪内容
                                    translationX = zoom.offsetX
                                }
                                .then(Modifier.pageZoomGestures(pageZoom, vertical = true)),
                        ) {
                            ReaderPageColumn(page, index)
                        }
                    }
                }

                pager != null -> TwoPagePagerView(
                    pagerState = pagerState,
                    pages = pages,
                    reversed = twoPageReversed,
                    pager = pager,
                    zoom = pageZoom,
                    glueEnabled = twoPageGlue,
                    modifier = Modifier.fillMaxSize(),
                )

                else -> HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize(),
                    // 缩放态下 pager 自己不许滚：这时单指拖动是平移（和 Android 同一条）
                    userScrollEnabled = !pageZoom.value.zoomed,
                ) { index ->
                    val current = index == pagerState.currentPage
                    val zoom = if (current) pageZoom.value else PageZoom.NONE
                    Box(
                        modifier = Modifier.fillMaxSize().background(Color(0xFF111111)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = zoom.scale
                                    scaleY = zoom.scale
                                    translationX = zoom.offsetX
                                    translationY = zoom.offsetY
                                }
                                .then(
                                    if (current) Modifier.pageZoomGestures(pageZoom) else Modifier,
                                ),
                        ) {
                            ReaderPageView(
                                page = pages[index],
                                index = index,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Fit,
                            )
                        }
                    }
                }
            }

            // 自动衔接倒计时：只有真在倒计时才出现；碰屏立刻消失（状态机被取消，displaySecond 变 null）
            autoNextState.displaySecond?.let { second ->
                Surface(
                    color = Color(0xCC000000),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 24.dp),
                ) {
                    Text(
                        text = "下一話 · $second",
                        color = Color(0xFFFFFFFF),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }

            hint?.let { text ->
                Surface(
                    color = Color(0xCC000000),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 72.dp),
                ) {
                    Text(
                        text = text,
                        color = Color(0xFFEEEEEE),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }

    if (settingsOpen) {
        ReaderSettingsDialog(
            horizontal = horizontal,
            onHorizontal = { applyHorizontal(it) },
            twoPage = twoPage,
            onTwoPage = { applyTwoPage(it) },
            autoPage = autoEnabled,
            onAutoPage = { applyAutoPage(it) },
            autoInterval = autoInterval,
            onAutoInterval = { applyAutoInterval(it) },
            autoLoop = autoLoop,
            onAutoLoop = { applyAutoLoop(it) },
            brightness = brightnessOn,
            onBrightness = { applyBrightness(it) },
            brightnessValue = brightnessValue,
            onBrightnessValue = { applyBrightnessValue(it) },
            twoPageReversed = twoPageReversed,
            onTwoPageReversed = { applyTwoPageReversed(it) },
            coverAlone = coverAlone,
            onCoverAlone = { applyCoverAlone(it) },
            tapPreset = tapPreset,
            onTapPreset = { applyTapPreset(it) },
            tapInvert = tapInvert,
            onTapInvert = { applyTapInvert(it) },
            autoNextChapter = autoNextEnabled,
            onAutoNextChapter = { applyAutoNextChapter(it) },
            onDismiss = { settingsOpen = false },
        )
    }
}
