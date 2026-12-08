# iOS 阅读器第二批对齐方案

状态：**已实施**（2026-12-06，分支 `feat/ios-reader`，基于 main `cd55664`）。
§2 的五个能力全部落地，§7 的三个决策码匠已经拍了（见下面的「实施记录」）。

---

## 0. 实施记录（本轮做完的）

| 步骤 | 落地位置 | 说明 |
|---|---|---|
| 底栏骨架 | `ui/ReaderChrome.kt` | 可隐藏底栏：页码、滑块、自动翻页、设置；点中间区域切换显隐 |
| 亮度 | `ui/ScreenBrightness.kt` + `iosMain/.../ScreenBrightness.ios.kt` | `UIScreen.mainScreen.brightness`（Kotlin 侧是 Double），进阅读器设、`onDispose` 还原，下限 0.01 不黑屏 |
| 双页 | `ui/TwoPageReader.kt` + core 的 `TwoPagePager` | pager 单位换成「屏」；封面单独、末屏单张；进度存逻辑页号（`screenToFirstPage` / `pageToScreen` 换算） |
| 自动翻页 | core 的 `AutoPageController` + `ui/ReaderScreen.kt` | `playing` 是普通 var，UI 自己持 Compose state；手动翻页立即暂停、不自动恢复（和 Android 一致）；纵向模式禁用并提示 |
| 点按区域 | `ui/TapZone.kt` | 归一化坐标 → `PREV/NEXT/MENU/NONE` 纯函数，5 个预设（自动/L 形/Kindlish/边缘/左右/关闭）对齐 Android |
| 设置项 | `ui/ReaderPrefs.kt` | 横向、双页、双页反向、封面独占（`reader.twoPageCoverAlone`，缺省 true）、自动翻页（开关/间隔/循环）、亮度、点按预设/反转；沿用了原有的 `reader.horizontal` 键 |

**决策 A/B 的答案**（码匠 2026-12-06 拍板）：两个类都挪到 `core/common` 的 `com.ehviewer.core.reader`，
`AutoPageController.playing` 改成普通 `var`，Android/iOS 各自持 Compose state。已合入 main 的 `cd55664`。

**决策 C（预取下一屏）的评估结论：不做**

码匠让先评估再决定，结论是**这批不做**，理由三条：

1. **没有承接层**。iOS 没有 Android 的 `PageLoader`：正文页是每页一次 Coil 请求（带 headers），
   没有「页 → 本地文件」的抽象。要做到「下一屏提前就绪」，要么自己提前下载字节并持有（等于补一个
   iOS PageLoader，那是数据层/下载批次该干的事），要么用 Coil 的 `ImageLoader.enqueue` 预热 —— 
   但预热能生效的前提是内存缓存的 key 与后续 `AsyncImage` 完全一致，正文页现在是按 `ByteArray`/URL 
   两种模型走的，key 一致性得先验证，属于「为了预取先改渲染管线」，不划算。
2. **收益不抵风险**。省下的是一屏 RTT（WiFi 下 200–500ms）；而 hitomi 全局令牌桶 8 req/s、
   阅读器本来就抢不到充足配额，提前发请求可能把当前页挤慢，弱网下更明显。
3. **覆盖面也小**。E 站的页要先解析阅读页才能拿原图（`isPageUrl`），预取复杂度翻倍；
   直链源（hitomi/nhentai）才有直接收益，等于为两个源写一套特例。

建议：等数据层批次有了「正文页落盘 + 缓存管理」之后再一起做，那时预取只是缓存层的一个调用。
已记入下方待办，不排进本批。

**顺带确认的两件事**（码匠问的）：
- iOS 阅读器设置里**没有**「音量键翻页」这项，也没有反向音量键；
- iOS 阅读器设置里**没有** Android 那套负值亮度遗留项：自定义亮度只有开关 + 0.1–1.0 的滑块，
  没有 -75..-1 的历史语义，所以不需要做迁移或清理。

**冒烟路由（`ios-hitomi-smoke.yml`）**
- `hitomi-read`：单页 + 底栏
- `hitomi-read-2page`：预置进度到第 3 页 → 落在第 2 屏 → 一屏两页；再跑一次验进度恢复
- `hitomi-read-2page-rtl`：同上但开「双页反向」，和 LTR 那张对比屏内左右顺序
- `hitomi-autoplay`：间隔 3 秒，8s / 18s 各截一张，页码递增即通过

**冒烟实拍（run 47596594018，SUCCESS，`BUILD SUCCESSFUL`）**

| 路由 | 结果 |
|---|---|
| `hitomi-read` | 单页 + 底栏（页码 1/18、滑块、自动翻页键、设置键），全 `PROCESS_ALIVE` |
| `hitomi-read-2page` | 一屏两页并排、页码 2/18（第 0 屏是封面单独一屏，预置进度落在第 2 屏） |
| `hitomi-read-2page`（再跑一次，新进程） | 仍停在同一屏 2/18 → **进度恢复成立** |
| `hitomi-autoplay`（3 秒间隔） | 8s 截图 → 18s 截图到 **9/18**，暂停图标亮起 → 自动推进成立 |
| 整轮 | 无崩溃记录（`crash.log` 只有正常启动标记） |

**冒烟过程中修掉的一个真 bug**：首帧 `pagerState.currentPage` 还没按 `initialPage` 落位，
`LaunchedEffect(shownPage)` 会先把 0 写进进度，导致下次打开退回第 1 页
（第一次跑双页冒烟时第二次启动就退回 1/18）。修法是等 400ms 再开始记进度。

**待办**
1. 双页预取下一屏：**评估结论是不做**（理由见上），等数据层有正文页落盘/缓存管理再一起做。
2. 双击缩放：两端都没有，不在这批。
3. 点按区域、亮度、滑动与点按的手势冲突只能手测（runner 无点击注入、截图不含屏幕背光），
   手测清单见 §5。
4. 音量键：iOS 明确不做（§2.3）。
5. 双页反向与点按反向已在本轮补上（`feat/ios-reader-polish`）；反向模式的手感仍需真机手测。

**本轮已清掉的三条旧待办**
- ~~双页反向（RTL）~~ → 已做：pager `reverseLayout` + 屏内视觉顺序反转，设置里出现「双页反向」。
- ~~点按反向（4 种）~~ → 已做：镜像坐标再解析（和 Android 的 `TappingInvertMode` 同语义）。
- ~~测试还留在 app 模块~~ → 已挪：`TwoPagePagerTest`/`AutoPageControllerTest` 进
  `core/common/src/commonTest/kotlin/com/ehviewer/core/reader/`，用 `kotlin.test` + `runBlocking`，
  **core 不需要加 `kotlinx-coroutines-test`**；core 测试从 30 条变 51 条，app 从 132 条降到 111 条。

---

## 1. 现状：shared 的阅读器是怎么工作的

入口在 `shared/src/commonMain/kotlin/com/hippo/ehviewer/ios/ui/ReaderScreen.kt`（237 行，全部功能都在这个文件里）。

| 项 | 现在怎么做的 |
|---|---|
| 页从哪来 | 调用方（详情页 / 冒烟路由）把 `List<PageRef>` 直接传进来。`PageRef(url, width, height, isPageUrl, headers)`：hitomi/nhentai 是图片地址直接给，E 站是阅读页地址（`isPageUrl=true`，进阅读器后再请求一次解析原图） |
| 加载 | 逐页按需：`AsyncImage` / `HeaderImage`，没有预取、没有下一屏预热。E 站额外有 `Semaphore(2)` 限并发 + 每页 260ms 间隔（防 509） |
| 翻页 | `Prefs["reader.horizontal"]` 二选一：横向 `HorizontalPager`（一次一页），纵向 `LazyColumn` 连续滚动。**单位永远是「逻辑页」** |
| 手势 | 只有 pager/列表自带的滑动。没有点按分区、没有双击缩放、没有单击呼出工具栏（`TopAppBar` 常驻） |
| 亮度 | 无。跟随系统 |
| 进度 | `Prefs["progress.<SITE>.<galleryId>"]` 存逻辑页号，`snapshotFlow` 跟着翻页写，进阅读器时读回来 |
| 底栏 | **没有**。只有一个常驻 TopAppBar（标题 + 返回） |
| 设置 | 只有「横向翻页」一个开关（`reader.horizontal`） |

和 Android 的根本差异：Android 有 `PageLoader`（统一的缓存/预取/下载到磁盘/进度），双页只是它上面一层「逻辑页 ↔ 屏」的映射；**iOS 没有 PageLoader**，每页就是一次 Coil 请求，所以第二批不能照抄 Android 的接法，得先决定双页挂在哪一层。

---

## 2. 逐项对齐

### 2.1 双页

**Android 现成的东西**（`app/src/main/kotlin/com/hippo/ehviewer/ui/reader/`）：

- `TwoPagePager`（纯函数，78 行，**零 import**）：`pageCount / coverAlone / reversed` → `screenCount`、`pageToScreen`、`pagesAt`、`screenToFirstPage`。分屏规则：封面单独一屏，之后每屏 `[2k-1, 2k]`；18 页 = 10 屏。
- `TwoPageViewer`（Compose）：pager 单位换成「屏」，一屏并排 1–2 页，`reverseLayout` 处理 RTL。
- `GalleryPager`：加 `twoPage` 参数和分支。

**iOS 方案**：分三层，和 Android 同构但少一层缓存。

1. `TwoPagePager` 等价物 —— **直接复用 Android 那份纯逻辑**（见 §3 决策 A）。
2. 新 `TwoPageReader`（shared 里的 Compose）：pager 的 pageCount 用 `screenCount`，一屏渲染 `pagesAt(screen)` 里 1–2 个 `HeaderImage`；`reversed` 只决定屏内左右（`Row` 里换顺序），翻页方向由 `reverseLayout` 决定。**一屏两页的摆法是 core 的 `TwoPageGlue`（贴中线，和 Android 同一份）**：两页等高、按各自比例拼起来居中，拿不到尺寸/比例太脏/一页被挤成细条时回退到各占半屏（2026-12-08 补，见 `IOS-READER-GLUE.md`）。
3. 自己的 `screenToFirstPage` 写进度：**进度键里存的仍然是逻辑页号**，写盘时用 `screenToFirstPage`，读回时用 `pageToScreen` 换算初始屏 —— 这样单页/双页切换进度不会丢。

边界（照抄 Android 的规则，别再想一遍）：

- 封面单独一屏（`coverAlone` 默认 true）；
- 末屏单张；
- 纵向连续滚动模式 + 双页 → 退回单页并提示一次（Android 也是这么干的）；
- `E 站`的 `isPageUrl` 页要能并排：两页各自解析，`ehGate` 限流照旧。

**改动面**：新增 `TwoPageReader.kt`（约 180 行）+ `ReaderScreen.kt` 里按模式分派（约 40 行改动）+ 设置项 1 个（`reader.twoPage`，默认关）。E 站/nhentai/hitomi/禁漫 四个源全部自动获得（它们只给 `List<PageRef>`）。

**风险**：iOS 没有预取，双页意味着同一屏要同时拉 2 张图，弱网下第二张会晚到。Android 有 PageLoader 兜着，iOS 没有 —— 这条要在验收里明确「双页首屏慢」是可接受的现状，还是这一批顺手补个「当前屏提前预取下一屏 2 页」。

### 2.2 自动翻页

**Android 现成的东西**：`AutoPageController`（105 行，纯逻辑 + 可注入 `sleep` 假时钟）——`onTick` 决策 `NEXT/LOOP/STOP`，`run` 计时循环，`playing` 是 Compose state；阅读器里底栏有播放/暂停键，触摸/音量键/手动翻页都暂停。

**iOS 方案**：逻辑几乎可以照搬（它不依赖 Android），差别只在「暂停策略」和 UI：

- 计时器用协程 `delay`（iOS 一样）；`playing` 用 `mutableStateOf` 让 UI 重组。
- **暂停策略建议和 Android 一致**：用户主动滑动/点按 = 立即暂停，不自动恢复。理由一样：自动恢复会和手动翻页打架。
- 需要新增：阅读器底栏（现在完全没有）。底栏放三个东西——播放/暂停、页码、设置（横向/双页/自动翻页间隔）。这是第二批唯一「新增 UI 骨架」的地方。
- 间隔 3–60 秒、循环开关，存 `Prefs`（`reader.autoPage`、`reader.autoPageInterval`、`reader.autoPageLoop`）。
- 到最后一页：不循环就停 + 一行提示（HUD 2 秒，不弹窗）。

**改动面**：`AutoPageController`（105 行，见 §3 决策 B）+ `ReaderBottomBar.kt`（约 120 行）+ `ReaderScreen` 接线（约 50 行）+ 设置页 3 项。

**风险**：iOS 上「触摸即暂停」要和 pager 的滑动手势共存——`pointerInput` 的 `detectTapGestures` 会和 pager 争事件，这块 Android 也踩过（书虫的 `pointerInput` 方案），iOS 上台得测一遍「滑动翻页时不会误判成暂停点」。

### 2.3 音量键：**明确不做**

Android 是在 `MainActivity.dispatchKeyEvent` 拦 VOLUME_UP/DOWN（Compose 的 `onPreviewKeyEvent` 拿不到），再转成上一页/下一页。

iOS 不做，原因写清楚：

1. iOS 上拦硬件音量键要走 `MPVolumeView` 的 hack 或 `AVAudioSession` 的 volume 通知，**App Store 会拒**（滥用系统音量键），自签分发也会和系统音量 HUD 打架；
2. iOS 的阅读习惯是点按区域 + 滑动，Android 那边音量键是给「单手拿手机」场景的，iPhone 上有刘海/手势条，交互空间本来就不同。

**替代**：点按区域（§2.4）里提供「上一页 / 下一页」分区，配合滑动即可覆盖同一场景。iOS 设置页里不出现「音量键翻页」这一项，避免用户找了半天发现没用。

### 2.4 点按区域

**Android 现成的东西**：`ViewerNavigation` 5 个预设（L 形 / Kindlish / Edge / RightAndLeft / Disabled）+ `TappingInvertMode` 4 种反向（NONE/HORIZONTAL/VERTICAL/BOTH），区域是归一化的 `Rect(0..1)`，命中测试是 `find { offset in it.rect }`，落在空白处当 MENU（呼出工具栏）。

**iOS 方案**：

1. 把「预设 → 归一化区域列表」抽成一个纯函数（`left/right/prev/next/menu` 五种动作），放在 shared 里（UI 无关，可以单测）；
2. 阅读器最外层加 `pointerInput { detectTapGestures { offset -> ... } }`，按 `offset / size` 换算成 0..1 再查区域；
3. 动作映射：`PREV/NEXT` → pager 翻页（双页模式翻一屏）；`LEFT/RIGHT` → 屏内左右（双页时有效，单页时等同翻页）；`MENU` → 切换底栏/顶栏显隐（现在顶栏常驻，正好一起改）；
4. 设置项：预设下拉 + 反向模式（`reader.tapPreset`、`reader.tapInvert`）+ 一个「点按区域预览」页（可选，Android 有，iOS 可以先不做）。

**改动面**：`TapNavigation.kt`（纯函数，约 90 行）+ 阅读器 `pointerInput`（约 60 行）+ 设置页 2 项。**必须新增一道**：顶栏/底栏的显隐状态（现在没有这个概念）。

**风险**：`detectTapGestures` 和 pager 横滑、LazyColumn 纵滑共存，双击缩放还没做，先保证单击不吞掉滑动。

### 2.5 亮度

**Android**：`Settings.customBrightness` + `customBrightnessValue`，走 `WindowManager.LayoutParams.screenBrightness`，退出阅读器恢复（`Utils.kt:39` 的 `BRIGHTNESS_OVERRIDE_NONE`）。

**iOS**：不能动窗口，只能 `UIScreen.mainScreen.brightness = value`（0..1，Float）。

- 进阅读器时**先存原值**，退出/切后台时恢复；异常退出（进程被杀）不恢复也没关系——系统会在 App 失活后回到用户设定，但保险起见在 `DisposableEffect` 的 `onDispose` 里恢复。
- 设置项：开关 + 滑块（0.1–1.0），存 `Prefs`（`reader.brightness`、`reader.brightnessValue`）。
- 和 Android 一致：只影响阅读器页面，不影响列表/详情。
- 进阅读器要不要做「左缘上下滑调亮度」的手势？**这是 PicaComic 的做法，Android 现在没有**，建议这批不做，保持两端一致。

**改动面**：`Brightness.ios.kt`（expect/actual，约 40 行）+ 阅读器接线（10 行）+ 设置页 2 项。最小的一项。

---

## 3. 复用 vs 重写：两个要拍板的决策

### 决策 A：`TwoPagePager` 挪到哪

事实：

- `TwoPagePager` 是**纯 Kotlin**（只 `require`，不 import 任何 Android/Compose 类型），100% 可以跨端。
- 它现在在 `app` 模块，shared 引用不到。
- shared 的依赖只有 `core.common` 和 `core.i18n`，**不依赖 `core.ui`**。
- `core.common` 目前没有 Compose 依赖（纯 KMP + coroutines/okio/serialization/arrow）。`core.ui` 是 Compose Multiplatform 模块（依赖 `compose.material3`、`androidx.lifecycle`），给 iOS 加它会拖进一堆 UI 依赖。

三个选项：

| 方案 | 做法 | 优点 | 代价 |
|---|---|---|---|
| **A1（推荐）** | 挪到 `core/common/.../reader/TwoPagePager.kt` | 纯逻辑进纯模块，两端 zero 成本共享；core 单测（`testAndroidHostTest`）就能覆盖 | 动 core，要码匠点头；app 侧改 import（1 行 + 测试 import） |
| A2 | 复制一份到 shared | 不动 core、不动别人分支 | 两份实现会漂移；书虫改规则时 iOS 不知道 |
| A3 | shared 加依赖 `core.ui` | 以后 UI 组件也能共享 | core.ui 依赖 androidx.lifecycle 等，iOS 侧体积和编译时间上涨，风险最大 |

### 决策 B：`AutoPageController` 挪到哪

它比 A 麻烦一点：里面用了 `androidx.compose.runtime.mutableStateOf`（`playing` 字段），而 `core.common` 没有 Compose 依赖。

| 方案 | 做法 | 评价 |
|---|---|---|
| **B1（推荐）** | 挪到 core/common，但把 `playing` 从 Compose state 改成普通 `var`，UI 侧自己 `mutableStateOf` | 纯逻辑更干净，单测不用带 Compose runtime |
| B2 | 整份复制到 shared | 同 A2 的漂移问题 |
| B3 | 挪到 core/ui（有 compose runtime） | 又回到 A3 的依赖问题 |

这两个决策是同一件事：**第二批里唯一真正能跨端的，就是这两段纯逻辑**。剩下的（pager、底栏、手势、亮度）本来就是平台各自实现。

---

## 4. 工作量与顺序

| # | 内容 | 人日 | 依赖 |
|---|---|---|---|
| 1 | 阅读器底栏 + 顶栏/底栏显隐 + 设置页骨架 | 1.0 | 无 |
| 2 | 双页（TwoPagePager 落地 + TwoPageReader + 进度换算） | 2.5 | 决策 A、#1 |
| 3 | 自动翻页（控制器 + 接线 + 暂停策略） | 1.5 | 决策 B、#1 |
| 4 | 点按区域（纯函数 + pointerInput + 设置） | 2.0 | #1 |
| 5 | 亮度（UIScreen） | 0.5 | 无 |
| 6 | 冒烟路由扩展 + 文档 | 0.5 | #2 #3 |
| | **合计** | **8.0 人日** | |

顺序建议按表：先 #1（骨架，后面四项都挂在这），再 #2/#3（用户最想要的两个），#4/#5 收尾。#5 可以随时插队，它不依赖任何人。

---

## 5. 验收与冒烟覆盖

`ios-hitomi-smoke.yml` 现在有 5 条路由（`hitomi` / `hitomi-detail` / `hitomi-read` / `hitomi-search` / 重复列表验缓存）。第二批能加进去的：

| 能力 | 冒烟能不能验 | 怎么验 |
|---|---|---|
| 双页渲染 | **能** | 加 `hitomi-read-2page` 路由，截图看一屏两张、封面单独一屏 |
| 双页进度 | **能** | 同一 run 里 `-2page` 启动两次，第二次截图应停在同一屏（读 Prefs） |
| 自动翻页 | **能** | 加 `hitomi-autoplay` 路由（间隔 3s），启动后隔 5s、12s 各截一张，页码递增即通过 |
| 点按区域 | **不能** | 需要注入点击；runner 没有这个能力，只能手测（或以后上 XCTest UI） |
| 亮度 | **不能** | 截图看不出屏幕亮度（模拟器截图不含背光），只能手测 |
| 音量键 | 不适用 | 已决定不做 |
| 手势冲突（滑动 vs 点按） | **不能** | 手测 |

新路由的实现方式和现有的一致：`smokeRoute()` 读 `DSH_SMOKE_ROUTE`，在 `App()` 里预置阅读模式/自动翻页开关再进 `Screen.Reader`。**不需要改 workflow 的 spawn 逻辑**，只加 `shoot` 行。

手测清单（等有 macOS 真机或模拟器手动操作时）：

1. hitomi 4380650 双页：封面一屏、之后每屏两页、末屏单张；
2. 双页反向：屏内先读的页在右；
3. 自动翻页 3s：翻到末页停住；中途滑动 → 暂停；再点播放 → 继续；
4. 点按区域：L 形预设下点上/下 → 上一页/下一页，点中间 → 呼出工具栏；换 Edge 预设再试一次；
5. 亮度：进阅读器调 0.3 → 退出恢复系统亮度；
6. 单页/双页来回切，进度不丢（第 5 页切到双页应停在第 5 页所在屏）。

---

## 6. 和 Android 的已知差异（写进 IOS-HITOMI-DIFF 或本文，别丢）

1. **没有 PageLoader**：iOS 每页一次 Coil 请求，无预取、无下载到磁盘（封面有盘缓存，正文页没有）。双页/自动翻页的体验会比 Android 略慢，属于架构差异，不是 bug。
2. **没有音量键翻页**：见 §2.3。
3. **没有双击缩放**：Android 也没有（PicaComic 有），两端一致地缺。
4. **没有翻页动画**：iOS pager 是默认滑动，Android 也是，不做特殊动画。
5. **没有 TTS/朗读**：两端都没有，不在第二批。

---

## 7. 要码匠拍板的三件事

1. **决策 A**：`TwoPagePager` 挪 `core/common`（推荐 A1），还是 iOS 复制一份（A2）？挪的话 app 侧只有 import 变化，书虫的分支不受影响。
2. **决策 B**：`AutoPageController` 挪 `core/common` 并把 `playing` 改成普通 `var`（推荐 B1）？
3. **双页要不要顺手补预取**：iOS 没有 PageLoader，双页一屏两张图，弱网下第二张会晚到。是接受现状（我倾向接受，第二批先把功能补齐），还是这批加「当前屏预取下一屏 2 页」（约 +1 人日，只对 hitomi/nhentai 这类直链源生效）？

拍板后我从 #1（底栏骨架）+ #5（亮度，最小且不依赖别人）开始，先用冒烟把双页和自动翻页做成可自动验的。
