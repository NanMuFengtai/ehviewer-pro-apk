# 阅读进度口径（审计，2026-12-07）

「續讀 N」对不上是用户最容易察觉的问题，这份是三种排版 × 三种动作逐格核对的结果。
设备：模拟器 5560，两话本夹具（每话 3 页，本地已下载）。

## 一、口径表（实测）

落库值都是**逻辑页号，0 基**；详情页显示的是 `落库 + 1`。

| 模式 | 操作 | 阅读器显示 | 落库 | 详情页 | 重进阅读器 |
|---|---|---|---|---|---|
| 单页（RTL） | 翻到第 2 页，退出 | `2/3` | `1` | 讀到 2 頁 | `2/3` ✓ |
| 双页 coverAlone | 翻到末屏（第 2 屏 = 第 2、3 页），退出 | `2/3`（屏首页） | `1` | 讀到 2 頁 | 回到末屏 `2/2` ✓ |
| 条漫 | 滚到最底，退出 | `3/3` | `2` | 讀到 3 頁 | `3/3` ✓ |
| 多话本（单页） | 第 1 话读 3 页、第 2 话读 2 页，退出 | — | 第 1 话 `2`、第 2 话 `1` | 每话各自「讀到 N 頁」 ✓ | 各话各自落回 ✓ |

「阅读器显示的页码」和「落库值」在三种模式里都是同一套换算（见下），
所以三者（显示 / 落库 / 详情）一致；双页那一格需要单独解释，见 §四.1。

## 二、换算规则抽成纯函数

`ui/reader/ReaderProgress.kt`：

```kotlin
// 显示位置 → 落库页：单页=页号，双页=这一屏的第一个逻辑页
fun progressPageOf(displayIndex: Int, twoPage: TwoPagePager?): Int
// 落库页 → 重进时的 pager 下标（progressPageOf 的反向）
fun displayIndexOf(page: Int, twoPage: TwoPagePager?): Int
```

以前散在 `SliderPagerDoubleSync` 的两个 lambda 和阅读器的初始页里，现在三处都走这两个函数
（`ReaderScreen` 的 `rememberPagerState`、重新对齐的 `LaunchedEffect`、滑块的 `pageOf`/`screenOf`）。

单测 `ReaderProgressTest` 5 条，最关键一条是**往返**：对每种双页配置的每一屏，
`displayIndexOf(progressPageOf(screen)) == screen`——退出再进必须落回同一屏，否则续读会跳屏。

## 三、多话本：主按钮不再固定回第一话

`PicacgHistory.latestChapter(id)` 按时间戳取最近读过的一话；`picacg/PicacgContinue.kt` 的
`continuePoint()` 决定主按钮指向（纯函数，`PicacgContinueTest` 6 条）。

| 情况 | 按钮文案 | 点击后 |
|---|---|---|
| 最近读第 1 话第 3 页 | 续读 第 1 话 · 第 3 页 | 第 1 话第 3 页 |
| 最近读第 2 话第 2 页 | 续读 第 2 话 · 第 2 页 | 第 2 话第 2 页 |
| 没读过 / 只翻到第 1 页 | 开始阅读 | 最近那一话第 1 页 |
| 历史里的话已从章节表消失 | 开始阅读 | 第一话 |

设备实录：第 1 话读到 3 页 → 按钮「续读 第 1 话 · 第 3 页」→ 点进去 `screen=3/3`；
切到第 2 话读一页退出 → 按钮「续读 第 2 话 · 第 2 页」。

## 四、三处需要说清的偏差（都没改，先记口径）

**1. 双页按「屏首页」记，数字会比屏幕上的最大页号小 1。**
一屏放第 2、3 页时落库第 2 页（0 基 `1`），详情「讀到 2 頁」。重进落回同一屏，不会跳过没看完的那页。
改成记屏末页能让数字不倒退，但「只看了左半屏就退出」会被记成看完了——选了保守的那一边。

**2. 条漫刚进第 1 话时，进度就已经是「第 2 页」。**
条漫按「最后可见项」记进度，而一屏能看到一页多：初始布局时第 2 页已经进入视口，
`lastVisible` 就取到了 1（0 基），显示 `2/3`。滑到底才取到最后一项。
这是「按最后可见项」与「一屏多页」的固有冲突，**显示和落库是一致的**（滑块也是这个值），
只是用户会觉得「我还没翻怎么就是 2」。要精确到「第几页露了多少」得记滚动偏移，代价比收益大，没做。

**3. 阅读模式设置改了不即时生效、也不持久（独立 bug，与进度无关）。**

实测证据（5560）：

- 用 `Settings.withMutableSnapshot` 写 `readingMode=6`，读回 `6`；订阅同一个 flow 能看到 `emits=[4, 6]`；
- 但阅读器 `readingMode` 的 Composable 状态不变（`READER-MODE: readingMode=WEBTOON` 不刷新），
  底栏切「双页」画面也不变；
- `force-stop` 重启后读回仍是旧值（`4`），说明写入没真正落盘。

同一个进程里 `autoNextChapter` 的读写正常（改完倒计时立刻起效、重启后保持），所以不是 DataStore 整体坏了，
是 `readingMode` 这一项的问题；`Settings.collectAsState(transform)` 改成
`derivedStateOf` 的写法试过，没修好（已回退，不留半吊子改动）。这条交给码匠排期，不塞进进度审计。

## 五、怎么复核

`tools/reader-harness.sh` 的 `state` 里带了 `savedPage=`（阅读器认为要落库的页，1 基打印），
另外 `mode:N` 写阅读模式、`goto:N` 跳页、`probe-mode` 观察设置流是否发射。

```
ANDROID_SERIAL=emulator-5560 tools/reader-harness.sh "enter:1,last,state"
ANDROID_SERIAL=emulator-5560 tools/reader-harness.sh "probe-mode,state"
```

判据：`savedPage` = 阅读器页码 = 详情页「讀到 N」；退出后读 `files/picacg/history.json` 的 `lastPage` 对照。
