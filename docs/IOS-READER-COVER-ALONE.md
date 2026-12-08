# iOS 双页「封面独占」：从写死到设置项

状态：代码完成，本地 core 单测绿（`268 条`）；iOS 实拍与 73 条冒烟路由见 §4（本轮 CI 结果回填）。

上一轮 iOS 的阅读器设置审计里，`coverAlone` 那一行是这么写的：

> coverAlone（封面单独一屏）｜**没有**：iOS 的 `TwoPagePager(coverAlone = true)` 是写死的，设置页没有这一项

这轮把它补成真开关，语义、缺省值都和 Android 的 `Settings.twoPageCoverAlone` 对齐（默认 `true`）。
顺带把码匠批的 `explicitNulls = false` 也做了（§6），它和这项功能无关，是上一轮清单迁移留下的尾巴。

---

## 1. 分屏规则（core `TwoPagePager`，两端一份）

```
coverAlone = true（默认，封面独占）        6 页 → 4 屏
  screen 0: [0]          ← 只有封面
  screen 1: [1,2]
  screen 2: [3,4]
  screen 3: [5]          ← 末屏单页

coverAlone = false（两页一屏）             6 页 → 3 屏
  screen 0: [0,1]
  screen 1: [2,3]
  screen 2: [4,5]
```

`screenCount` / `pageToScreen` / `pagesAt` / `screenToFirstPage` 四个都跟着开关走，所以下面这四处
不需要各写一遍判断，只要把 `coverAlone` 传对：

| 用到的地方 | 依赖的 core 函数 |
| --- | --- |
| 屏数（pager 的 pageCount） | `screenCount` |
| 阅读进度落盘/恢复 | `pageToScreen` / `screenToFirstPage` |
| 章节浮层判「到末屏了没」 | `screenCount - 1` |
| 缩放归属（一屏两页共一份缩放） | `zoomOwnerOf(pager, page)` |

**条漫不受影响**：`twoPageActive = twoPage && !vertical`，纵向模式下 `pager` 恒为 null，
这个开关读都不会被读到（core 单测 `singlePageModeIgnoresCoverAlone` 钉住这条）。

---

## 2. iOS 侧改了什么

| 文件 | 改动 |
| --- | --- |
| `shared/.../ui/ReaderPrefs.kt` | 加 `twoPageCoverAlone`，键 `reader.twoPageCoverAlone`，**缺省 true**（`Prefs` 里没这个键时不能沿用 `bool()` 的 false 缺省） |
| `shared/.../ui/ReaderScreen.kt` | 状态 + `applyCoverAlone()`；`TwoPagePager(...)` 的 `coverAlone` 从写死改成读状态；pager 的 `remember` key 带上它 |
| `shared/.../ui/ReaderChrome.kt` | 阅读设置里加「封面独占（第 1 页单独一屏）」，只在「双页 + 横向」时显示 |
| `shared/.../App.kt` | 两条冒烟路由：`reader-cover-live`、`multi-chapter-2page-nocover` |
| `.github/workflows/ios-hitomi-smoke.yml` | 这两条路由的实拍步骤 |

### 2.1 一个必须处理的副作用：开关会换掉整张「屏号 ↔ 页号」表

同一个屏号在新旧规则下可能是**不同的两页**。比如用户在看第 2 页（0-based 1）：

```
coverAlone = true   page 1 → screen 1 = [1,2]   ← 用户在这屏
关掉开关后
coverAlone = false  screen 1 = [2,3]            ← 原地不动就跳到第 3 页了
```

所以 `applyCoverAlone` 先用**旧**表算出当前逻辑页记到 `pendingCoverRealign`，等 pager 重建
（`remember` key 变了）之后，再用**新**表滚回同一页：

```kotlin
fun applyCoverAlone(on: Boolean) {
    if (on == coverAlone) return
    pendingCoverRealign = shownPage      // 旧表算出的当前页
    coverAlone = on
    ReaderPrefs.twoPageCoverAlone = on
}

LaunchedEffect(coverAlone) {
    val target = pendingCoverRealign ?: return@LaunchedEffect
    pendingCoverRealign = null
    pagerState.scrollToPage(pager.pageToScreen(target))   // 新表
    IosLog.append("[cover] realign page=$target -> screen=$screen coverAlone=$coverAlone")
}
```

这条和 Android 不完全一样：Android 改这项是重建 `ReaderScreen`（进度从库里读回），
iOS 是同一个 Composable 里换表，所以必须自己做这一步对齐。**不做的后果是用户改个设置就跳页。**

### 2.2 审计日志

`[prefs]` 那行现在多了两个字段，判据就靠它们：

```
... coverAlone=true screenCount=4 screen0Pages=1 ...
... coverAlone=false screenCount=3 screen0Pages=2 ...
```

`screen0Pages` 是「第一屏放几页」，正好是这项设置的直接可观测结果——比看截图快，
也能排除「截图只是转场动画中间帧」这种误判。

---

## 3. 单测（core，两端同一份）

`core/common/src/commonTest/.../reader/TwoPagePagerTest.kt` 新增 `TwoPageCoverAloneTest` 5 条：

| 用例 | 判据 |
| --- | --- |
| `sixPagesCoverAlonePutsTheCoverAlone` | 6 页 4 屏；screen0=`[0]`、screen1=`[1,2]`、末屏=`[5]`；末屏 `screenToFirstPage` = 5 |
| `sixPagesNoCoverAloneStartsWithTwoPages` | 6 页 3 屏；screen0=`[0,1]`、末屏=`[4,5]`；末屏 `screenToFirstPage` = 4 |
| `switchingCoverAloneMovesThePageToAnotherScreen` | 第 2 页 on→1 屏、off→0 屏；第 4 页 on→2 屏、off→1 屏；封面两种配置都在 0 屏 |
| `zoomOwnerFollowsCoverAlone` | 开着：1、2 页同 `ZoomOwner`（共用缩放）；关着：不同（各缩各的） |
| `singlePageModeIgnoresCoverAlone` | `zoomOwnerOf(null, 3)` 一页一屏 |

本地：`./gradlew :core:common:testAndroidHostTest` → **268 条全过**（main 上 261，本轮 +7：
5 条封面独占 + 2 条清单 null 语义）；`:core:common:spotlessCheck` 绿。

---

## 4. 实拍与冒烟

- 冒烟 [run 47986792182](https://github.com/NanMuFengtai/ehviewer-pro-apk/actions/runs/47986792182)：**SUCCESS，73 分钟**，
  **`ALIVE=73 / GONE=0`**（原来 71 条，本轮 +2：`reader-cover-live`、`multi-chapter-2page-nocover`）。
- 编译门禁：`47985085210`（功能提交）、`47985270184`（冒烟时序）、`47997247397`（分支最新 `be65342`，含日志补字段）**全部 success**。
- 本机回归：`core:common 268` / `app 325` / `core:data 209` 全过（`explicitNulls` 主要影响 Android 的写盘，app 那 325 条里含 `ChapterStorePageSizeTest` 等清单相关用例）。

### 4.1 同一进程里切开关：第一屏 1 页 → 2 页

路由 `reader-cover-live`：6 页本、双页、从第 1 页开始，第 12 秒切一次开关；
工作流在第 7 秒和第 22 秒各截一张，**中间没有重启 App**。

```
[smoke] cover route=reader-cover-live pages=6 start=0 coverAlone=true
[cover] smoke toggle coverAlone true -> false page=0
[cover] realign page=0 -> screen=0 coverAlone=false
```

![开（默认）：1/6，封面单独一屏，整屏宽](D:/dev/EhViewerPro-ios/out/cover/reader-cover-on.png)
![切开关后同一进程：仍是 1/6，但第一屏变成两页并排](D:/dev/EhViewerPro-ios/out/cover/reader-cover-off.png)

两张图底部页码都是 `1/6`、状态栏时间都是同一分钟：**位置没跳、进程没换**，
只是分屏规则变了。`realign page=0 -> screen=0` 就是 §2.1 那一步在生效的证据——
用户停在第 1 页，换成两页一屏之后仍然停在第 1 页。

### 4.2 末屏「下一話」：开/关两种配置都要出现

测试夹具是 3 页的一话（`multi-chapter` 那条拆出来的第 1 話），两种配置的末屏都不一样：

| 配置 | 屏数 | 末屏 | 实拍 |
| --- | --- | --- | --- |
| 封面独占 **开**（`multi-chapter-2page`） | 2 屏（`[0]` / `[1,2]`） | 第 2、3 页并排 | 下图左，`2/3` + 「下一話」 |
| 封面独占 **关**（`multi-chapter-2page-nocover`） | 2 屏（`[0,1]` / `[2]`） | 只有第 3 页 | 下图右，`3/3` + 「下一話」 |

![开：2/3 两页并排，末屏出下一話](D:/dev/EhViewerPro-ios/out/cover/multi-chapter-2page.png)
![关：3/3 单页，末屏同样出下一話](D:/dev/EhViewerPro-ios/out/cover/multi-chapter-2page-nocover.png)

判边界用的是 `screenCount - 1` 而不是「页数 - 1」（`lastScreenIndex`），所以两种分屏规则下都对。
这条正是 Android `ReaderPagerBoundary` 那个坑的 iOS 对应物。

### 4.3 审计日志多了两个字段

`[prefs]` 行现在带 `coverAlone` / `screen0Pages`（同一个 run 的 `reader-prefs` 路由）：

```
[prefs] twoPage=true -> ... twoPageActive=true reversed=false coverAlone=true screenCount=4 screen0Pages=1 page=1 ...
```

`screenCount=4` 是 6 页 + 封面独占的结果；关掉时是 `3` / `screen0Pages=2`（见 §2.2）。
`reader-cover-live` 那条路由的切换后派生值这轮还没打（`[cover]` 只记了切换和对齐），
已补上 `| ${liveState}`，下一次冒烟会带上。

### 4.4 回归面

同一个 run 里这些跟双页有关的旧路由全绿：`hitomi-2page`、`hitomi-2page-again`（第二次启动应停在同一屏）、
`hitomi-2page-rtl`、`reader-zoom-2page`（一屏两页共用缩放）、`reader-prefs`。
`reader-zoom-2page` 那条现在显式把 `coverAlone` 置 true，不会被前一条路由的持久化状态带偏。

---

## 5. 已知限制

- **捏合缩放仍然只能手测**（模拟器没有双指注入），和上一轮同一条限制；
- 开关只在「双页 + 横向」时可见（纵向条漫没有「一页/两页」的概念），和 Android 一致；
- 关中缝（贴中线）没做：iOS 是 `Row` 各占一半，没有中线合并那套，属于 Android 独有；
- 自动衔接（读完自动进下一话）仍是 Android 独有，iOS 是底栏「下一話」手动切。

---

## 6. 顺带：`explicitNulls = false`（码匠批的那条）

上一轮清单迁 core 后，`chapterId` 为空时会写成 `"chapterId":null`，而历史文件是**省略这个键**。
这轮在 core 的 `DownloadManifests.json` 加了一行 `explicitNulls = false`，`bytes` / `ext` 同为 null 时也省略。

字节级判据（core 单测 `encodingMatchesLegacySingleChapterFileByteForByte`）：
老文件 `parse` 回来再 `encodeToString`，必须和当初写出去的一模一样：

```json
{"version":1,"site":"hitomi","galleryId":"4383139","title":"ISH BARBARIA","pages":[{"url":"https://x.invalid/1.webp","headers":{"referer":"https://hitomi.la/"},"ext":"webp"}],"savedAt":1796551202000}
```

另外两条：空字段不写 `null`（`nullFieldsAreOmittedInsteadOfWrittenAsNull`）、
省略键与显式 `null` 两种形状都能读回 `null`（同一用例的后半段）。

**这是 core 改动，Android 写清单也走同一份 `DownloadManifests`**，所以两端的 `pages.json`
都会回到「不写 null」的老形状；读端两种都吃，不需要迁移旧文件。
