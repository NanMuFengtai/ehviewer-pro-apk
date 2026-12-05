# 阅读器增强（第二批）改造方案

状态：**方案稿，待码匠拍板后再动代码**
范围：双页、自动翻页、音量键翻页、点按区域可调、亮度调节（系统亮度 + 手势）
参考：PicaComic `lib/pages/reader/`（reading_type / reading_logic / image_view / reading_settings）
依据代码：`origin/main` → `2c70cc0`（worktree `D:\dev\EhViewerPro-reader`，分支 `docs/reader-phase2`）

---

## 0. 先说结论

**五个功能里，三个已经有半成品，两个是缺的。**

| 功能 | 现状 | 结论 |
|---|---|---|
| 音量键翻页 | `Settings.readWithVolumeKeys` + `KeyEventHandler` 已有，但分发链路有缺口（见 1.7） | 补 Activity 拦截，设置沿用 |
| 点按区域可调 | `ViewerNavigation` 5 种预设 + 4 种反转已有，比例不可调 | 加「自定义」第 6 种：3 个区域动作 + 左右热区宽度 |
| 亮度调节 | `customBrightness` + `customBrightnessValue(-75..100)` 已接系统窗口亮度，退出恢复 | 补手势，系统亮度部分不动 |
| 双页 | 无 | 新增阅读模式枚举 + `TwoPageViewer`，分页算法独立纯函数 |
| 自动翻页 | 无 | 定时器 + 底栏播放/暂停 + 间隔设置 |

**三条开工前必须知道的事：**

1. **音量键大概率要改 Activity，不是改 Compose。** PicaComic 在 `MainActivity.dispatchKeyEvent` 拦 `KEYCODE_VOLUME_UP/DOWN` 再通过 EventChannel 传给 Flutter（`D:\dev\PicaComic\android\app\src\main\kotlin\...\MainActivity.kt:100-120`），说明 Flutter 层拿不到这两个键。Compose 同理：`onPreviewKeyEvent` 大概率收不到系统音量键。实现第一步先用 `adb shell input keyevent 24` 验一次，不触发就按 2.3 补 `dispatchKeyEvent`，不要在这上面猜。
2. **双页不要碰 `PageLoader`。** `PageLoader.size` 永远是逻辑页数，双页只在渲染层做「屏幕 ↔ 逻辑页」的映射。这样 E 站 / nhentai / JM / 以后的 hitomi 全部自动支持双页，零改造。
3. **hitomi 的阅读器接入只需要「页地址 + headers + 下载函数」三样东西**（见第 3 节），不要等 core 的 `Source` 接口演进，也不要跟渔夫的 UI 文件重叠。

工作量合计约 **4.5–5.5 人日**，拆成 6 个可独立合入的提交（第 7 节）。

---

## 1. 现有阅读器架构梳理

### 1.1 入口与生命周期

```
ReaderScreenArgs (Gallery / Archive / Nhentai / Jm)
  → AnimatedVisibilityScope.ReaderScreen(args)            ReaderScreen.kt:159
       Await(asyncInVM) { usePageLoader(args) { loader -> … } }
            Gallery  → useEhPageLoader / useArchivePageLoader   EhPageLoader.kt:21
            Nhentai  → useNhentaiPageLoader                      NhentaiPageLoader.kt:159
            Jm       → useJmPageLoader
  → ReaderScreen(pageLoader, info)                         ReaderScreen.kt:216
       GalleryPager(type, pagerState, lazyListState, pageLoader, …)   GalleryPager.kt:36
            isPagerType  → PagerViewer(HorizontalPager / VerticalPager)   PagerViewer.kt:56
            else         → WebtoonViewer(LazyColumn)                       WebtoonViewer.kt:34
```

`usePageLoader` 是 `inline suspend`：loader 在 block 里活着，退出时 `PageLoader.close()`（清内存缓存、pin 的预览图、落进度）。

### 1.2 PageLoader：一个基类管掉所有页加载

`app/src/main/kotlin/com/hippo/ehviewer/gallery/PageLoader.kt`（686 行）是所有源的公共底座，子类只实现下面这几个抽象的加载方法：

```kotlin
abstract fun prefetchPages(pages: List<Int>, bounds: IntRange)
abstract fun onRequest(index: Int, force: Boolean = false, orgImg: Boolean = false)
abstract val title: String
protected abstract fun getImageExtension(index: Int): String?
abstract fun openSource(index: Int): ImageSource
abstract fun save(index: Int, file: Path): Boolean
```

基类负责的、这次改造**不能破坏**的部分：

| 机制 | 实现位置 | 关键数字 |
|---|---|---|
| 内存缓存 | `SieveCache<Int, Image>`，`sizeOf = allocationSize` | 256–512 MB（`totalMemory/8`） |
| 预览先行 | `startPreviewWarmup()`：先铺当前位置 90 页，30 页一批 | `PREVIEW_WARMUP_LIMIT=90`、`PREVIEW_BATCH=30`、预览并发 3 |
| 翻页预取 | `request()` 里按方向取前后 `Settings.preloadImage` 页 | 默认 5 页 |
| 补页 worker | 每 1.2 s 扫全场缺原图的页，按离锚点远近排序补 4 页 | `FILL_INTERVAL_MS=1200`、`FILL_BATCH=4` |
| 下载并发 | `withDownloadSlot` | 4 路 |
| 看门狗 | 25 s 没有任何原图推进就 `cancelAllRequests()` | `STALL_TIMEOUT_MS=25_000` |
| 失败退避 | 1.5s / 3s / 6s / 15s / 60s，成功清零 | `backoffOf()` |
| 手动刷新 | `refreshAround(center, radius)`，只补没出原图的页 | nhentai/JM 打开 |
| 进度落盘 | `saveProgress()` → Room（有 gid）+ 子类 `saveReadProgress()` | `autoSaveProgress` 控制翻页即存 |

页面状态机（`Page.kt`）：`Queued → Loading(progress) → Ready(image) / Error(msg) / Blocked(ad)`。`Ready` 可以是预览图（`image.isPreview`），原图回来时原地替换，`PagerItem` 保证不闪黑。

### 1.3 渲染层

- **PagerViewer**（`PagerViewer.kt:56`）：Horizontal/VerticalPager，`beyondViewportPageCount = 1`，每页一个 `PageContainer` → `PagerItem`。缩放用 Telephoto `zoomable`，双击 `DoubleTapZoom`，点击走 `navigator().getAction(Offset(x/w, y/h))`，可选「放大后平移优先」（`navigateToPan`）。
- **WebtoonViewer**（`WebtoonViewer.kt:34`）：`LazyColumn`，`PagerItem(contentScale = FillWidth)`，整列一个 zoomable，点击按区域上/下滚 `SCROLL_FRACTION = 0.75` 屏。
- **PagerItem**（`PagerItem.kt:69`）：一个逻辑页的全部呈现——Queued/Loading 转圈、Ready 图（预览按 `FillWidth` 铺、原图按用户 scaleType）、Error 用预览图垫底 + 重试按钮、Blocked 广告占位。`LaunchedEffect(Unit) { pageLoader.request(page.index) }` 和 `onDispose { pageLoader.cancelRequest(index) }` 在这里。
- **GalleryPager**（`GalleryPager.kt:36`）：读 `readerPagerNav / readerPagerNavInverted / readerWebtoonNav / …`，`ViewerNavigation.fromPreference` → `regions(invertMode)`，把 `regions` 传给 viewer 和 `NavigationOverlay`。

### 1.4 手势体系（已有，别另起一套）

```
NavigationRegion = MENU | PREV | NEXT | LEFT | RIGHT        ViewerNavigation.kt
预设布局 = LNavigation / KindlishNavigation / EdgeNavigation /
          RightAndLeftNavigation / DisabledNavigation       viewer/navigation/*.kt
反转     = TappingInvertMode.NONE / HORIZONTAL / VERTICAL / BOTH
```

`PagerViewer.PageContainer.onTap` 的处理链（`PagerViewer.kt:190-226`）：

- `MENU` → 开关工具栏
- `NEXT` / `PREV` → 若能平移（放大状态）先平移，否则翻页
- `LEFT` / `RIGHT` → 先平移，翻页方向按 `isRtl` 取反

音量键/方向键走 `Modifier.keyEventHandler`（`KeyEventHandler.kt`），只有 `KeyDown` 消费：`DirectionUp/PageUp` 上一页，`DirectionDown/PageDown` 下一页，`VolumeUp/VolumeDown` 需要 `volumeKeysEnabled`。**这里就是缺口：Android 音量键在 View 收到之前已经被 WindowManager policy 消费，Compose 的 `onPreviewKeyEvent` 大概率不触发。**

### 1.5 设置体系

`Settings : DataStorePreferences(null)`（`Settings.kt:64`），每个项是 `PrefDelegate`：

```kotlin
val readingMode = intPref("pref_default_reading_mode_key", ReadingModeType.DEFAULT.prefValue)
val readWithVolumeKeys = boolPref("reader_volume_keys", false)
```

Compose 侧用 `collectAsState()` / `asMutableState()` 读写，值自动进 DataStore，进程重启不丢。

阅读器内设置面板：`SettingsPager.kt` 三页——阅读模式 / 通用 / 滤镜颜色。**没有独立的「阅读器」应用设置页**；只有 `readerPreviewFirst` 在「高级」里（`AdvancedScreen.kt:222`）。

### 1.6 E 站、nhentai、JM 的差异点

| 维度 | E 站 `EhPageLoader` | nhentai `NhentaiPageLoader` | JM |
|---|---|---|---|
| 页数来源 | `SpiderQueen.size`（先拉详情） | 详情一次给全 | 章节详情 |
| 页字节 | `SpiderQueen.request` → `SpiderDen` 缓存 + 断点续传 + 换节点 | 自己 Ktor 下到 `cacheDir/nhentai/{id}/`，`PathSource` 解码 | 类似 nhentai |
| 预览 | `queen.loadPreviewImage` | 详情里的 `thumbnail` 单独下 | 有 |
| 进度 | Room `progress` 表 | `NhentaiHistory` JSON，翻页即存 | 有 |
| 默认条漫 | 否（标签带 webtoon 才切） | 否 | 是（韩漫长条） |
| 手动刷新 | 否（SpiderQueen 自己重试） | 是 | 是 |

**这次改造要新增的 hitomi 走 nhentai 那条路**：自己做磁盘缓存 + `PathSource`，不改 E 站逻辑。

### 1.7 现状缺口（代码级）

1. **双页完全不支持**：`ReadingModeType` 只有 6 个值（DEFAULT/LTR/RTL/VERTICAL/WEBTOON/CONTINUOUS_VERTICAL），`GalleryPager` 只分 pager/webtoon 两支。
2. **自动翻页没有**：`ReaderScreen` / `BottomReaderBar` 没有任何定时器或播放控件。
3. **音量键链路**：`MainActivity`（`ui/MainActivity.kt:261`）没有 `dispatchKeyEvent` / `onKeyDown`；`KeyEventHandler` 只挂在 Compose 焦点节点上。需要实测确认，预期要补 Activity 拦截。
4. **点按区域比例固定**：预设布局的 `Rect` 是写死的（见 `viewer/navigation/` 各文件），用户改不了中间区宽度。
5. **亮度只有滑块**：`ColorFilterSetting.kt:36-44` 一个 `-75..100` 的滑块，没有手势；`Activity.setCustomBrightnessValue`（`ui/reader/Utils.kt:34`）已经是正确做法（窗口亮度，不改系统设置）。

---

## 2. 每个功能怎么做

### 2.1 双页

#### 2.1.1 模式枚举

`ReadingModeType`（`eu/kanade/.../setting/ReadingModeType.kt`）追加：

```kotlin
TWO_PAGE(6, R.string.two_page_viewer, EhIcons.Reader.LeftToRight),
TWO_PAGE_REVERSED(7, R.string.two_page_reversed_viewer, EhIcons.Reader.RightToLeft),
```

`isWebtoon()` 对两者返回 `false`，`isVertical()` 返回 `false`。这样 `BottomReaderBar` 的阅读模式下拉、`ReaderModeSetting` 的 `SpinnerChoice` 自动出现新选项（两处都直接用 `entries`）。

需要同步的资源：
- `app/src/main/res/values/arrays.xml` 的 `viewers_selector` 追加两项（注意顺序必须和 `prefValue` 一致）
- `core/i18n/src/commonMain/moko-resources/base/strings.xml` + `zh-rCN/strings.xml` 加 `two_page_viewer` / `two_page_reversed_viewer`
- 图标先复用 `LeftToRight` / `RightToLeft`，后续再补专属图标

**默认值不变**：`Settings.readingMode` 默认仍是 `DEFAULT(0)`，旧用户升级后行为完全不变，只有主动选双页才生效。

#### 2.1.2 分页算法（纯函数，单测覆盖）

定义在 `ui/reader/TwoPagePager.kt`（新文件）：

```kotlin
/**
 * 逻辑页（0-based，PageLoader.index）↔ 屏幕（0-based，PagerState.currentPage）。
 *
 * @param coverAlone 第一页单独占一屏（封面），默认 true
 * @param reversed   从右往左读，只影响屏内两页的左右顺序和翻页方向，不影响分屏
 */
class TwoPagePager(
    val pageCount: Int,
    val coverAlone: Boolean = true,
) {
    val screenCount: Int = if (coverAlone) {
        if (pageCount == 0) 0 else 1 + pageCount / 2
    } else {
        (pageCount + 1) / 2
    }

    fun pageToScreen(page: Int): Int = if (coverAlone) {
        if (page <= 0) 0 else (page + 1) / 2
    } else {
        page / 2
    }

    /** 这个屏幕放哪几页，按「先读的在前」排：reversed 时返回 [后, 前]。 */
    fun pagesAt(screen: Int, reversed: Boolean): List<Int> {
        val base = if (coverAlone) {
            if (screen == 0) listOf(0) else listOf(screen * 2 - 1, screen * 2)
        } else {
            listOf(screen * 2, screen * 2 + 1)
        }
        return base.filter { it in 0 until pageCount }.let { if (reversed) it.reversed() else it }
    }
}
```

按 18 页验证：

| coverAlone | screenCount | 屏幕内容 |
|---|---|---|
| true | 1 + 18/2 = 10 | 0:[0]；1:[1,2]；2:[3,4]；…；9:[17] |
| false | 9 | 0:[0,1]；1:[2,3]；…；8:[16,17] |

19 页、`coverAlone=false`：10 屏，最后一屏 `[18]`（单张）。

**进度兼容**：`PageLoader.saveProgress` 继续存逻辑页；打开时 `TwoPagePager.pageToScreen(startPage)` 转屏幕。切模式（单页↔双页）用当前逻辑页重算，不会丢位置。

#### 2.1.3 渲染

新增 `ui/reader/TwoPageViewer.kt`，结构：

```kotlin
@Composable
fun TwoPageViewer(
    pagerState: PagerState,
    pager: TwoPagePager,
    reversed: Boolean,
    pageLoader: PageLoader,
    navigator: () -> NavigationRegions,
    onSelectPage: (Page) -> Unit,
    onMenuRegionClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    HorizontalPager(
        state = pagerState,
        reverseLayout = reversed,
        beyondViewportPageCount = 1,
        key = { it },
        modifier = modifier,
    ) { screen ->
        val pages = pager.pagesAt(screen, reversed)
        // 单张屏（封面/末尾）：整屏居中
        if (pages.size == 1) {
            PageSlot(pages[0], ...)
        } else {
            Row(Modifier.fillMaxSize()) {
                PageSlot(pages[0], Modifier.weight(1f), align = CenterEnd, ...)
                PageSlot(pages[1], Modifier.weight(1f), align = CenterStart, ...)
            }
        }
    }
}
```

要点：

- **每页各画一个 `PagerItem`**，`contentScale` 用 `ContentScale.Fit`（或跟随 `imageScaleType`，见下），容器 `Modifier.weight(1f).fillMaxHeight()`，左半屏 `Alignment.CenterEnd`、右半屏 `Alignment.CenterStart`——两张图各自贴中线，高度不同时垂直居中，视觉上就是「跨页居中」。
- **预取**：`PagerItem` 自己会 `pageLoader.request(index)`，一屏两页就发两次请求，命中基类的去重。双页不需要额外改 `PageLoader`。
- **翻页/点击**：整屏一个 `pointerInput`，点击 `navigator().getAction(offset)`；长按按 `offset.x < w/2` 判定选左页还是右页（`onSelectPage`）。
- **缩放**：整屏一个 Telephoto `zoomable`（和 PagerViewer 一致），`contentScale` 固定 `Fit`，缩放/平移作用于整屏；`imageScaleType` 的自定义值在双页下表义模糊，先只支持 Fit/Crop，设置页在双页时隐藏该 Spinner 或加说明。
- **空槽**：不成对时（19 页最后一屏）留白，单图仍按半屏贴中线还是整屏居中——选**整屏居中**（`pages.size == 1` 分支），比 PicaComic 的留白观感好。
- **反向**：`reverseLayout = true` 控制翻页方向；`pagesAt(..., reversed = true)` 返回 `[后, 前]`，即左半屏画较后的页、右半屏画较前的页，符合右→左阅读。

#### 2.1.4 与连续滚动的关系

**双页只属于 pager 模式，连续滚动（WEBTOON / CONTINUOUS_VERTICAL）下不生效。**

- 阅读器打开时按 `readingMode` 分派：选双页 → 走 `TwoPageViewer`；选条漫 → 走 `WebtoonViewer`，两者互斥。
- 用户在条漫模式里从底栏切到双页：保存当前逻辑页 → `pagerState` 重建 → `TwoPagePager.pageToScreen(currentPage)`，落在同一个位置。
- 不建议做「连续滚动里两两合并」：LazyColumn 的 item 高度依赖每张图自身比例，合并后一屏两图高度差会让滚动距离计算失真，收益低、坑多。文档里明确「连续滚动不支持双页」，设置页在条漫模式下把双页两个选项置灰并提示（或干脆隐藏，按现有 `Crossfade(isWebtoon)` 的分支自然只显示 webtoon 项）。

#### 2.1.5 屏幕旋转

`rememberPagerState` 在 Activity 重建时由 `ReaderScreen` 重新初始化，`startPage` 从 `pageLoader.startPage` 来，而 `startPage` 在阅读过程中由 `syncState` 更新（见 `SliderPagerDoubleSync.kt`）。旋转后：

1. 用当前逻辑页（`pageLoader` 的锚点或 sync 值）算 `pageToScreen`
2. `rememberPagerState(initialPage = screen) { pager.screenCount }`
3. 双页的 `syncState` 要换成「逻辑页 ↔ 屏幕」的映射，`SliderPagerDoubleSync` 复用但 `sliderValue` 改传逻辑页

#### 2.1.6 Pager 状态与尺寸

`ReaderScreen.kt:265` 的 `rememberPagerState(pageLoader.startPage) { pageLoader.size }` 要改成按模式给 pageCount：

```kotlin
val pager = remember(pageLoader, readingMode, coverAlone) {
    if (isTwoPage) TwoPagePager(pageLoader.size, coverAlone) else null
}
val pagerState = rememberPagerState(initialPage) { pager?.screenCount ?: pageLoader.size }
```

`GalleryPager` 增加 `isTwoPage` 分支，传给 `TwoPageViewer`。

### 2.2 自动翻页

#### 2.2.1 交互（对齐 PicaComic，但我们放底栏）

- 底栏加一个播放/暂停按钮（`Icons.Filled.PlayArrow` / `Icons.Filled.Pause`），只在 `appbarVisible` 时可见。
- 点击开始：立即进入播放态，之后每 `interval` 秒翻一页（双页模式翻一屏）。
- 到最后一页（或最后一屏）自动停止 + snackbar「已到最后一页」。
- 用户手动翻页/点按/音量键：**不停止，重置计时器**（PicaComic 是继续跑）。
- 播放时强制 `keepScreenOn`（即使设置里关着），停止/退出恢复。

#### 2.2.2 实现骨架（ReaderScreen 内）

```kotlin
var autoPlaying by remember(pageLoader) { mutableStateOf(false) }
val intervalSec by Settings.autoPageInterval.collectAsState()

LaunchedEffect(autoPlaying, intervalSec, readingMode) {
    if (!autoPlaying) return@LaunchedEffect
    while (autoPlaying) {
        delay(intervalSec * 1000L)
        if (!autoPlaying) break
        val current = if (isWebtoon) -1 else pagerState.currentPage
        val last = if (isWebtoon) -1 else pagerState.pageCount - 1
        when {
            isWebtoon -> {
                if (!lazyListState.canScrollForward) { autoPlaying = false; snackbar(末页提示) }
                else lazyListState.scrollDown()
            }
            current >= last -> { autoPlaying = false; snackbar(末页提示) }
            else -> pagerState.moveToNext()
        }
    }
}
```

注意点：

- 用 `delay` 循环而不是 `Flow` 定时器：暂停立即生效（`autoPlaying` false 后 `break`）。
- `LaunchedEffect` 的 key 里不要放 `pagerState.currentPage`（每翻一页重启 effect），进度用 `pagerState.currentPage` 现读。
- 慢网保护：可选「当前屏有 `PageStatus.Error` 时暂停并提示」，第一版不做，靠 `PageLoader` 自己的补页/退避兜底。
- 预览页（`image.isPreview`）也允许翻：用户看的是「自动翻页」，不是「等原图」。

#### 2.2.3 设置项

`Settings` 加：

```kotlin
/** 自动翻页间隔（秒），3..60。 */
val autoPageInterval = intPref("reader_auto_page_interval", 5)
```

UI 放 `ReaderGeneralSetting`（通用页）：「自动翻页间隔」`IntSliderPreference(3..60, step 1)`，显示 `5 秒`。默认 5 秒，与 PicaComic 的 0–20 秒区间兼容（我们取常用段）。

### 2.3 音量键翻页

#### 2.3.1 现状与缺口

`KeyEventHandler` 的意图没问题，但 Android 音量键走的是 `PhoneWindowManager.interceptKeyBeforeDispatching`，通常不会作为普通 KeyEvent 到 Compose 节点。**实现前先验证**：

```bash
adb shell input keyevent 24   # VolumeUp
adb shell input keyevent 25   # VolumeDown
adb logcat -s PageLoader:V   # 看有没有翻页日志
```

#### 2.3.2 修法（验证不触发才做）

`MainActivity` 加一个可注册的拦截器：

```kotlin
companion object {
    /** 阅读器前台时注册；返回 true 表示已消费，系统不再调音量。 */
    @Volatile var readerKeyInterceptor: ((Int) -> Boolean)? = null
}

override fun dispatchKeyEvent(event: KeyEvent): Boolean {
    val i = readerKeyInterceptor
    if (i != null && event.action == KeyEvent.ACTION_DOWN &&
        (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
    ) {
        if (i(event.keyCode)) return true
    }
    return super.dispatchKeyEvent(event)
}
```

`ReaderScreen` 里：

```kotlin
DisposableEffect(volumeKeysEnabled, volumeKeysInverted, appbarVisible) {
    fun onKey(keyCode: Int): Boolean {
        // 开关关着 / 工具栏打开时不接管，用户正常调音量
        if (!volumeKeysEnabled || appbarVisible) return false
        val next = when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> !volumeKeysInverted
            KeyEvent.KEYCODE_VOLUME_DOWN -> volumeKeysInverted
            else -> return false
        }
        launch {
            if (isWebtoon) {
                if (next) lazyListState.scrollDown() else lazyListState.scrollUp()
            } else {
                if (next) pagerState.moveToNext() else pagerState.moveToPrevious()
            }
        }
        return true
    }
    MainActivity.readerKeyInterceptor = ::onKey
    onDispose { MainActivity.readerKeyInterceptor = null }
}
```

- 开关关着 / 工具栏打开时**不拦截**，用户正常调音量。
- 只拦 `KEYCODE_VOLUME_UP/DOWN`，媒体键、返回键不碰。
- 现有 `KeyEventHandler` 保留，继续服务外接键盘/遥控器（方向键、PageUp/PageDown）。
- 双页模式下 `moveToNext/Previous` 翻的是屏幕，`TwoPagePager` 保证语义正确。

#### 2.3.3 与自动翻页、亮度手势的交互

- 音量键翻页 → 重置自动翻页计时器（2.2 里统一处理）。
- 音量键只在阅读器前台生效，`onDispose` 必须清空拦截器，否则回主界面音量键会失灵（这是最容易漏的一条）。

### 2.4 点按区域可调

#### 2.4.1 设计：加「自定义」第 6 种布局

在 `ViewerNavigation` 体系里新增 `CustomNavigation`（新文件 `viewer/navigation/CustomNavigation.kt`）：

```kotlin
class CustomNavigation(
    private val leftAction: NavigationRegion,
    private val centerAction: NavigationRegion,
    private val rightAction: NavigationRegion,
    private val edgeFraction: Float,   // 左右热区各占屏宽的比例，0.05..0.45
) : ViewerNavigation() {
    override val originalRegions = listOf(
        Region(Rect(0f, 0f, edgeFraction, 1f), leftAction),
        Region(Rect(edgeFraction, 0f, 1f - edgeFraction, 1f), centerAction),
        Region(Rect(1f - edgeFraction, 0f, 1f, 1f), rightAction),
    )
}
```

- `fromPreference` 增加参数 `custom: CustomNavigation?`，或 `GalleryPager` 里判定 `navigationType == 6` 时直接构造 `CustomNavigation`（后者改动面更小）。
- 左右动作默认 `PREV` / `NEXT`，中间默认 `MENU`——**与现有 `RightAndLeftNavigation` 行为一致**，旧用户不受影响。
- 动作候选：`PREV`、`NEXT`、`LEFT`、`RIGHT`、`MENU`、禁用（用 `DisabledNavigation` 的语义或给一个 `NONE`）。
- 反转（`TappingInvertMode`）继续作用于矩形，不用另写逻辑。
- `NavigationOverlay` 直接吃新 regions，无需改。

#### 2.4.2 设置项

```kotlin
/** 点按区域：0=预设（沿用 readerPagerNav/readerWebtoonNav），1..; 2 表示自定义。 */
val readerNavMode = intPref("reader_nav_mode", 0)          // 0 = 现有预设
val readerCustomNavLeft = intPref("reader_custom_nav_left", 0)   // 0=PREV,1=NEXT,2=LEFT,3=RIGHT,4=MENU,5=DISABLED
val readerCustomNavCenter = intPref("reader_custom_nav_center", 4)
val readerCustomNavRight = intPref("reader_custom_nav_right", 1)
val readerCustomNavEdge = intPref("reader_custom_nav_edge", 20)  // 5..45，百分比
```

UI 放 `ReaderModeSetting` 的 Pager / Webtoon 段：

- `SpinnerChoice` 选「区域布局」时追加「自定义」
- 选中自定义时显示：左区动作、中区动作、右区动作三个 Spinner + 「左右热区宽度」滑块（5%–45%，默认 20%）
- 实时预览：`NavigationOverlay` 在阅读器里本来就能显示区域，设置面板改动后下次打开阅读器即生效（或增加「预览」按钮触发 overlay）

#### 2.4.3 与现有 5 种预设的关系

不动现有 5 种的行为和数值，`readerPagerNav` / `readerWebtoonNav` 继续管预设选择；`readerNavMode` 只决定「要不要覆盖成自定义」。这样回退成本最低：用户把 `readerNavMode` 改回 0 就恢复原状。

**更简单的替代方案**（如果码匠觉得第 6 种太重）：只加一个「左右热区宽度」滑块，作用于所有预设的 `Rect` 缩放，不接受自定义动作映射。工作量少一半，但满足不了「左/中/右映射可配置」。建议按完整版做，`CustomNavigation` 本身只有 30 行。

### 2.5 亮度调节

#### 2.5.1 已有的系统亮度部分（不动）

`Settings.customBrightness` 开关 + `customBrightnessValue`（-75..100）：

- `>0`：`window.attributes.screenBrightness = value/100f`
- `<0`：窗口亮度打到最低 `0.01f`，再叠 `ReaderContentOverlay` 的黑蒙层（`value/100` 的透明度）
- `0`：恢复系统亮度
- 进阅读器时 `valueFlow().sample(100)` 驱动，退出 `onCompletion { setCustomBrightnessValue(0) }`
- 该值存 DataStore，下次进阅读器沿用

这套是正确的（不改系统设置、退出恢复），**不加手势时已经能用**。

#### 2.5.2 手势

码匠要求「系统亮度 + 手势」，PicaComic 没有这个功能，我们自己定交互：

- **左边缘竖滑调亮度**：起点在屏宽左侧 30% 内、竖向拖动超过 24dp 才激活；上滑加、下滑减；灵敏度「全屏高度 = 100 级」。
- 激活时消费事件（`awaitPointerEventScope` + `consume()`），避免同时触发翻页/缩放。
- HUD：屏幕中央半透明圆角小条，显示亮度百分比和图标，1.5s 后淡出（`AnimatedVisibility`）。
- 只在**水平翻页类模式**（LTR/RTL/双页）启用；竖向 pager / 条漫不启用（上下滑本来就是翻页/滚动），设置页里禁用并给 summary 说明。
- 与缩放冲突：开始拖动时检查 `zoomableState.zoomFraction == 1f`（未放大）才接管；放大状态交给 zoomable 平移。
- 调整的是 `Settings.customBrightnessValue`，并自动打开 `customBrightness`（否则手势无效会让人困惑）。

#### 2.5.3 设置项

```kotlin
/** 左边缘竖滑调亮度。默认关，旧用户行为不变。 */
val brightnessGesture = boolPref("reader_brightness_gesture", false)
```

UI 放 `ColorFilterSetting`（滤镜页，亮度本来就在这）：亮度开关下面加 `SwitchChoice`「左边缘滑动调节亮度」。

---

## 3. 与 hitomi 的关系（不跟渔夫的文件打架）

### 3.1 hitomi 的特性决定了阅读器很轻

`docs/HITOMI.md` 已实测：`galleries/{id}.js` 一次给全 `files[]`，每页 `hash` + `width/height`，图片 URL 由 `gg.js` 推导，**必须带 `Referer: https://hitomi.la/`**。所以：

- 不需要逐页解析、不需要 pToken、不需要 H@H 换节点
- 阅读器需要的三样东西：**页数、每页 `SourceImage(urls, headers)`、下一张图到磁盘**
- 详情 24h 缓存（`HitomiDetailCache`），进阅读器不用再请求

### 3.2 新增 `HitomiPageLoader`（仿 NhentaiPageLoader）

`app/src/main/kotlin/com/hippo/ehviewer/hitomi/HitomiPageLoader.kt`（渔夫写 `hitomi/` 包时预留）：

```kotlin
class HitomiPageLoader(
    scope: CoroutineScope,
    val galleryId: String,
    val pages: List<SourceImage>,
    startPage: Int,
) : PageLoader(scope, null, startPage, pages.size) {
    override val title: String
    override fun getImageExtension(index: Int) = "webp"
    override fun onRequest(...) { /* withDownloadSlot { HitomiImages.ensure(id, index, pages[index]) } */ }
    override fun prefetchPages(...) { /* pages.forEach(::onRequest) */ }
    override fun isRequestInFlight(...) = jobs[index]?.isActive == true || isDecoding(index)
    override fun cancelAllRequests() { /* 取消所有 jobs */ }
    override fun openSource(index: Int): ImageSource = /* PathSource(HitomiImages.file(id, index)) */
    override fun save(index: Int, file: Path) = /* 拷文件 */
    override suspend fun loadPreview(index: Int): Image?  // tn.webpbigtn 缩略图
    override val autoSaveProgress get() = true
    override fun saveReadProgress(index: Int) { /* hitomi 历史，渔夫定落在哪 */ }
}
```

### 3.3 需要的接口（渔夫实现，我这边只声明使用）

```kotlin
object HitomiImages {
    /** 正文页：带 headers 下载到 cacheDir/hitomi/{id}/{index}.webp，404 时刷新 gg.js 重试一次。 */
    suspend fun ensure(galleryId: String, index: Int, image: SourceImage): Path
    /** 缩略图：命中磁盘缓存直接返回；没有才下。失败返回 null（预览只是垫底）。 */
    suspend fun ensureThumb(galleryId: String, index: Int, image: SourceImage): Path?
    /** 已缓存文件，没有返回 null。 */
    fun file(galleryId: String, index: Int): Path?
}
```

如果渔夫已经在 `HitomiHttp.kt` 里做了下载，就把这三个函数挂在他那个 object 上，签名对齐即可。**阅读器不直接引用 core 的 `Source`/`HitomiSource`**，只吃 `List<SourceImage>`，这样 iOS 也能复用同一套 loader 语义。

### 3.4 入口与路由

```kotlin
@Serializable
data class Hitomi(val id: String, val page: Int = 0) : ReaderScreenArgs
```

`useHitomiPageLoader(id, page)`：

1. `HitomiDetailCache.get(id)` 命中 → 直接用 `detail.pages`
2. 未命中 → `HitomiSource.detail(id)`，写入缓存
3. `require(pages.isNotEmpty())`
4. `block(HitomiPageLoader(this, id, pages, page))`

`defaultWebtoon = false`（hitomi 是图片页，不是长条）。

### 3.5 冲突边界

| 文件/目录 | 归属 | 我怎么动 |
|---|---|---|
| `ui/reader/**`（双页/自动翻页/音量键/点按/亮度） | 书虫 | 全权 |
| `eu/kanade/tachiyomi/ui/reader/**`（枚举、底栏） | 书虫 | 只加不改（`ReadingModeType` 加枚举是唯一的「改」） |
| `gallery/PageLoader.kt` | 公共底座 | **不改**；双页/自动翻页都不需要动它 |
| `hitomi/*.kt`、`ui/screen/hitomi/**` | 渔夫 | **不碰**，只按 3.3 的签名调用 |
| `app/src/main/kotlin/com/hippo/ehviewer/ui/MainActivity.kt` | 公共 | 音量键拦截要动一处（`dispatchKeyEvent` + 一个 `@Volatile` 字段），动之前跟码匠说一声 |
| `Settings.kt` | 公共 | 加新 key，不改旧 key 的默认值 |

新增 `ReadingModeType` 枚举值会影响 `BottomReaderBar` 和设置页的枚举渲染（自动跟随），但**不改任何现有值**，所以旧数据（`pref_default_reading_mode_key` 里存的 0–5）完全兼容。

---

## 4. 设置项总表

新增项全部走 `Settings`（DataStore），key 统一 `reader2_*` 前缀，避免和旧 key 冲突。

| 功能 | key | 类型 | 默认 | 范围 | UI 位置 |
|---|---|---|---|---|---|
| 双页 | （复用 `pref_default_reading_mode_key`） | int | 0（DEFAULT） | 新增值 6/7 | 阅读模式设置 + 阅读器底栏 |
| 双页·封面单独一屏 | `reader2_two_page_cover_alone` | bool | true | – | 阅读模式设置（仅双页时显示） |
| 自动翻页间隔 | `reader2_auto_page_interval` | int | 5 | 3..60 秒 | 通用设置 |
| 音量键翻页 | `reader_volume_keys`（已有） | bool | false | – | 通用设置（已有） |
| 音量键反向 | `reader_volume_keys_inverted`（已有） | bool | false | – | 通用设置（已有） |
| 点按区域·自定义开关 | `reader2_nav_custom` | bool | false | – | 阅读模式设置 Pager/Webtoon 段 |
| 左区动作 | `reader2_nav_left_action` | int | 0（上一页） | 0..5（上一页/下一页/左/右/菜单/禁用） | 同上 |
| 中区动作 | `reader2_nav_center_action` | int | 4（菜单） | 同上 | 同上 |
| 右区动作 | `reader2_nav_right_action` | int | 1（下一页） | 同上 | 同上 |
| 左右热区宽度 | `reader2_nav_edge_percent` | int | 20 | 5..45（%） | 同上 |
| 亮度手势 | `reader2_brightness_gesture` | bool | false | – | 滤镜颜色设置 |

**默认值保守原则**：所有新开关默认「关 / 保持现状」，双页默认不选，亮度手势默认关。旧用户升级后，只有主动改设置才会看到行为变化——这是这批的硬约束。

UI 只改两个现有文件（`ReaderModeSetting.kt`、`ReaderGeneralSetting.kt`、`ColorFilterSetting.kt` 各加几段），不新建设置页。

---

## 5. 风险与边界

1. **连续滚动 + 双页**：不支持，二选一（2.1.4）。切换时按逻辑页重算，不丢进度。
2. **音量键与系统音量冲突**：只在「阅读器前台 + 开关打开 + 工具栏收起」时拦截；其它情况放行。退出阅读器必须清空拦截器，否则主界面音量键失灵——加一条 `onDispose` 单测/手测。
3. **亮度恢复**：现有实现是窗口亮度 + `onCompletion` 归零；进程被杀时窗口随 Activity 销毁，不会残留。手势只改 `customBrightnessValue` 这一个入口，复用现有恢复链路。负值分支（`<0`）用黑蒙层，退出同样恢复。
4. **刘海/手势区**：双页内容区已经过 `windowInsetsPadding(insets)`（`ReaderScreen.kt:350`）；全屏时 `cutoutShort` 决定要不要给 `displayCutout` 留位。左右两侧贴边的手势热区（音量/亮度）要避开系统返回手势边（左右各 8–16dp 的 `systemGestureExclusion` 或区域起点内缩），否则从边缘滑动会被系统抢走。
5. **双页性能**：一屏两张图，内存峰值约翻倍（缓存上限 512MB 兜底）；预取窗口按 `preloadImage=5` 会一次要 10 页，建议双页时 `prefetchPages` 只取右侧页 ±2（或直接把预取页数减半），避免流量翻倍。首测先给数据再调。
6. **双页与缩放**：整屏一个 zoomable；左右图各自 `ContentScale.Fit`。放大后点击不再翻页（走平移），与现有 `navigateToPan` 语义一致。
7. **自动翻页翻太快**：慢网下会翻过未加载页。第一版不阻塞（等原图会卡住自动播放），靠预览图垫底；如要更稳，加「当前屏有 Error 就暂停」。
8. **点按自定义**：中间区太宽会让翻页热区变窄（5%–45% 已限幅）；`NavigationRegion.MENU` 在中间，用户想全屏点按翻页就把中区设成 `NEXT/PREV` 或调小中区。
9. **枚举扩展的兼容**：`ReadingModeType.entries` 被 `BottomReaderBar`/设置页直接遍历，新值自动出现；`fromPreference` 用 `find ?: DEFAULT`，旧值不会崩。
10. **iOS**：这套方案是 Android 实现；`shared` 的阅读器是另一套代码，交互（双页、音量键、亮度手势）需要在 `docs/IOS-HITOMI-DIFF.md` 之外单独出一份阅读器对齐清单，本轮不做。

---

## 6. 验收与测试计划

### 6.1 自动化

| 测试 | 内容 | 方式 |
|---|---|---|
| 分页算法 | `TwoPagePager`：18/19 页、coverAlone 开关、奇数页、反向、越界 | JVM 单测（纯函数，无 Android 依赖） |
| 逻辑页 ↔ 屏幕 | `pageToScreen` 与 `pagesAt` 互逆（穷举 0..100） | 同上 |
| 亮度 clamp | `setCustomBrightnessValue` 边界 -75/0/100 | 单测或 instrumented |
| 自动翻页 | 用 `kotlinx-coroutines-test` 虚拟时间：3 秒翻一页、暂停立即停、最后一页自停 | JVM 单测（抽出 `AutoPageController` 类便于测） |
| Compose 冒烟 | 双页 pager 的 `pageCount`、点击区域动作 | `createComposeRule`（可选，先手测） |

命令：

```bash
cd D:\dev\EhViewerPro-reader
gradle.bat :app:testDebugUnitTest --tests "*TwoPagePager*"
gradle.bat :app:assembleDebug
gradle.bat spotlessCheck
```

### 6.2 手测（模拟器 + 真机，交付时必须录屏/截图）

1. **双页**：18 页本子 → 10 屏、封面单独、第 2 屏显示 1/2 页、末屏 17 页；19 页本子末屏单张；反向模式翻页方向和左右顺序正确；横竖屏旋转不丢页；放大后拖动再翻页正常。
2. **自动翻页**：3 秒/60 秒各跑一次；中途暂停立即停；到最后一页自停并提示；手动翻页后计时器重置；播放时屏幕不熄灭。
3. **音量键**：`adb shell input keyevent 24/25` 翻页且系统音量不变；开关关掉后恢复调音量；工具栏打开时不翻页；退出阅读器后主界面音量键正常。
4. **点按区域**：默认（左上一页/右下一页/中间菜单）；改成「左=下一页、右=上一页」；热区宽度 5% 和 45% 两端；反转叠加；条漫模式同样生效。
5. **亮度**：滑块 -75/0/100 三档；左边缘上滑变亮、下滑变暗；HUD 出现/消失；退出阅读器亮度恢复正常；亮度和颜色滤镜同时开。
6. **hitomi 阅读器**（等渔夫）：详情 4380650 进阅读器，第 1 页出原图、滑到第 2 页；双页模式下 18 页 = 10 屏；断网错误页 + 重试。

### 6.3 性能对比（改动前后数据）

- 翻页帧时间：`adb shell dumpsys gfxinfo moe.tarsin.ehviewer.pro.debug framestats`，双页 vs 单页各翻 20 页，取 jank 比例和 90 分位
- 首屏出图时间：从进阅读器到第 1 页原图 Ready 的日志时间戳（`PageLoader` 已有日志）
- 内存峰值：`adb shell dumpsys meminfo <pid> | grep TOTAL`
- 结论写进交付说明，**先测再调**，没有数据不动预取参数

### 6.4 构建门槛

- `:app:assembleDebug` 通过
- `spotlessCheck` 通过（仓库格式基线修好后）
- 新文件加 ktlint 头（本仓库 Spotless 规则）
- 不动 E 站/nhentai 的既有测试

---

## 7. 工作量拆分（提交粒度）

| # | 提交（分支） | 内容 | 人日 | 依赖 |
|---|---|---|---|---|
| 1 | `feat/reader-double-page-algo` | `TwoPagePager` + 单测（纯函数，先合这条最稳） | 0.5 | 无 |
| 2 | `feat/reader-double-page-viewer` | `ReadingModeType` 两枚举 + 资源 + `TwoPageViewer` + `GalleryPager`/`ReaderScreen` 接入 | 1.0 | #1 |
| 3 | `feat/reader-auto-page` | 间隔设置 + 底栏播放键 + `AutoPageController` + 单测 | 0.5 | #2（双页翻屏） |
| 4 | `feat/reader-volume-keys` | `MainActivity.dispatchKeyEvent` + ReaderScreen 注册/注销 + 验证录屏 | 0.5 | 无（可并行） |
| 5 | `feat/reader-custom-nav` | `CustomNavigation` + 4 个设置项 + 设置页 UI + NavigationOverlay 验证 | 1.0 | 无（可并行） |
| 6 | `feat/reader-brightness-gesture` | 手势 + HUD + 设置开关 + 性能/冲突验证 | 0.5 | 无（可并行） |
| 7 | `feat/hitomi-reader-loader` | `HitomiPageLoader` + `ReaderScreenArgs.Hitomi` + 路由（等渔夫的 `HitomiImages`） | 0.5 | 渔夫 #hitomi |

合计 **4.5 人日**（不含 hitomi 联调等待）。建议顺序：1 → 2 → 3，4/5/6 可并行，7 最后接。

每个提交独立可回滚；`ReadingModeType` 枚举那条是唯一碰到公共枚举的，合入前先 rebase `origin/main`。

---

## 附：PicaComic 对照

| 能力 | PicaComic | 我们（本方案） |
|---|---|---|
| 双页分屏 | `image_view.dart:210-293`，首尾空白页、`index*2-2` 偏移、`singlePageForFirstScreen` | `TwoPagePager` 纯函数 + `pagesAt`，首尾不留空白（用 `filter` 处理越界） |
| 双页反向 | `twoPageReversed` + `reverse: true` + `images.reversed()` | `reverseLayout` + `pagesAt(reversed)` |
| 双页首页单张 | `implicitData[1]`（全局隐式数据） | `reader2_two_page_cover_alone`（DataStore） |
| 自动翻页 | `reading_logic.dart:301-316`，100ms 轮询 + `settings[33]` 秒 | `LaunchedEffect` + `delay` + `autoPageInterval` |
| 音量键 | 原生 `dispatchKeyEvent` + EventChannel（`android/.../MainActivity.kt:100-120`） | `MainActivity.dispatchKeyEvent` + 可注册拦截器 |
| 点按区域 | 只有「识别范围 0–40%」滑块 + 反转（`settings[40]`） | 3 个区域动作 + 热区宽度，比 PicaComic 更细 |
| 亮度 | 只有「深色模式降亮度」开关（`settings[18]`） | 系统窗口亮度（已有）+ 左边缘手势（新增） |
