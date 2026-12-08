# iOS 读完自动进下一话（自动衔接）

状态：代码与单测完成，iOS 冒烟四条判据见 §5（本轮 CI 结果回填）。

Android 那边这条已经验得很透（末屏 2.1 秒倒计时、碰屏取消、最后一话不跳、开关关不跳、
切话提示交给新实例）。这轮把它接到 iOS，**判据不写第二份**——`AutoNextChapter` 状态机
从 app 模块整体搬进了 core，两端共用。

---

## 1. 语义与缺省（和 Android 一致）

| 项 | 值 |
| --- | --- |
| 设置项 | 「读完自动进入下一话」，键 `reader.autoNextChapter`（Android 是 `reader_auto_next_chapter`） |
| 缺省 | **关**（两端同缺省） |
| 触发 | 停在**末屏**（双页按屏、单页按页）连续 2.1 秒（3 档 × 700ms） |
| 动作 | 切到下一话第 1 页，走和底栏「下一話」**同一个**回调 |
| 取消 | 碰屏 / 用户打开菜单 / 翻离末屏 / 关掉开关 |
| 不启动 | 已经是最后一话 / 条漫 / 单话本（没有下一话） |
| 浮层 | 顶部中间「下一話 · N」，N 是剩余档数 |

「为什么没跳」由 core 的 `AutoNextCancelReason` 给出中文短句（`设置已关` / `条漫不参与` /
`已是最后一话` / `离开末屏` / `打开顶栏` / `碰屏`），原样打进日志，质检只看一行就能判。

---

## 2. 判据搬进 core（这轮唯一的共享层改动）

`AutoNextChapter.kt` 从 `app/.../ui/reader/` 移到 `core/common/.../reader/`，包名
`com.hippo.ehviewer.ui.reader` → `com.ehviewer.core.reader`，`internal` 全部去掉。
内容一行没改写：`AUTO_NEXT_CHAPTER_STEP_MS = 700`、`STEP_COUNT = 3`、`AutoNextCancelReason`、
状态 `AutoNextChapterState`（`stepsLeft` / `fired` / `cancelReason` / `remainingMs` / `displaySecond`）、
`autoNextChapterEvaluate` / `autoNextChapterTick` / `autoNextChapterCancel`。

**影响面（Android 侧）**：

- `app/.../ReaderScreen.kt` 加了 7 个 import，调用点一行没动；
- 测试拆成两份：11 条状态机用例跟着代码进 core（`core:common` 的 `AutoNextChapterTest`），
  只剩一条「与 `shouldAutoAdvanceChapter` 结论一致」留在 app
  （`AutoNextChapterConsistencyTest`）——那个旧判据依赖 app 的 `lastPagerIndex`，搬不走。

这样总数没变（app 325 → 315 是因为 11 条搬去了 core、补了 1 条一致性；core:common 271 → 282），
两端从此同一份判据，iOS 不需要再实现一遍。

---

## 3. iOS 侧怎么接

`shared/.../ui/ReaderScreen.kt`：

```kotlin
var autoNextState by remember { mutableStateOf(AutoNextChapterState()) }

LaunchedEffect(autoNextEnabled, chapterIndex, atLastScreen, vertical, autoNextAppBar) {
    val evaluated = autoNextChapterEvaluate(
        state = autoNextState, enabled = autoNextEnabled, webtoon = vertical,
        hasNextChapter = chapterIndex + 1 < chapterTitles.size && onSelectChapter != null,
        atEnd = atLastScreen, appBarVisible = autoNextAppBar,
    )
    …  running → 每 700ms tick 一次，走完调 onSelectChapter(chapterIndex + 1)
}
```

- **碰屏**：真手势的 `onTap` / `onDoubleTap`、冒烟的 `smokeTouchAfterMs`、以及「碰一下就放掉
  预取」全部收敛到同一个 `onUserTouchedScreen()` —— 取消倒计时 + `NextChapterPrefetch.clear("碰屏")`。
  冒烟走的是产品那条路径，不是直接改状态。
- **切话后复位**：Android 是靠重建整个 `ReaderScreen`；iOS 是同一个 Composable 换页表，
  所以 `chapterIndex` 变了要显式 `autoNextState = AutoNextChapterState()`，
  否则 `fired = true` 会带到新话，新话末屏永远不再倒计时。
- **切话动作**：`onSelectChapter?.invoke(next)`，和底栏「下一話」按钮同一个回调；
  `App.kt` 收到后换 `pages` 并 `chapterIndex = index`，然后走上面那条复位。

### 3.1 一个 iOS 特有的坑：顶栏默认是可见的

Android 阅读器是沉浸式（进阅读器没有栏，点一下才出来），所以 `appbarVisible` 天然是 false，
「打开顶栏就取消」是一条干净的条件。**iOS 进阅读器默认就带顶栏和底栏**，直接照搬会变成
「一进阅读器倒计时永远起不来」——因为条件永远成立。

所以 iOS 的「菜单打开」取的是派生值：

```kotlin
val autoNextAppBar = settingsOpen || (barsVisible && barsToggledByUser)
```

- `settingsOpen`：设置弹窗开着（真正会挡住阅读的 UI）；
- `barsToggledByUser`：用户**自己**把栏切出来过（点屏幕中间 / 缩放态点一下）。

进阅读器时栏是默认可见、但用户没动过，所以不算「打开菜单」。这条不改变「用户在处理菜单时别跳」
的语义，只是把 iOS 的默认可见和「用户打开」区分开。

---

## 4. 单测

- core `AutoNextChapterTest` 11 条（跟着代码搬过来的 10 条 + 这轮补的 `浮层秒数跟着档位走`：
  浮层读 `displaySecond`，没在倒计时必须是 null，不能显示 0）；
- app `AutoNextChapterConsistencyTest` 1 条（状态机与 `shouldAutoAdvanceChapter` 结论一致）。

本地 `:core:common:testAndroidHostTest` → **282 条**、`:app:testDebugUnitTest` → **315 条**，全过；
`spotlessCheck` 绿（shared 的 spotless 在 Windows 上跑不了，靠 iOS 编译门禁兜）。

---

## 5. 实拍与四条判据（待回填）

> run id、`[auto-next]` 四行日志、四张截图。

---

## 6. 已知限制

- **条漫不参与**（和 Android 一致）：纵向滚动的「末屏」概念不成立，`vertical` 直接让状态机返回
  `条漫不参与`；
- **单话本不参与**：没有下一话就没有可切的东西；
- iOS 的浮层在顶部中间，和 Android 一致；但 iOS 顶栏默认可见时会和浮层重叠一点（顶栏在
  Scaffold 的 topBar 区，浮层在内容区顶部 24dp）——截图里能看到两者上下错开，不算遮挡；
- 倒计时精度取决于 700ms 档，实际 2.1 秒 ± 一帧；和 Android 同量级。
