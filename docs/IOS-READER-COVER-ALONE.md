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

## 4. 实拍与冒烟（待回填）

> 本节在 CI 跑完后回填：run id、`ALIVE/GONE` 计数、`[cover]` 日志、两张截图。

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
