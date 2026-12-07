# iOS 按话下载（picacg 多话本）

> 2026-12-07。分支 `feat/ios-chapter-download`。对齐 Android 的 `816eb14` + `4abc391`。

## 1. 范围

| 能力 | Android | iOS |
| --- | --- | --- |
| 详情页每话一个下载入口，只下那一话 | ✅ | ✅ |
| 下完那一话显示「已下载 N 页」，点了能删 | ✅ | ✅ |
| 整本下载跳过已下完的话 | ✅ | ✅ |
| 进度分母按整本算 | ✅ | ✅ |
| 删到一话不剩时整条记录撤掉 | ✅ | ✅ |
| 下载页卡片「N 話 · NP」 | ✅ | ✅ |
| 单话本无章节区、整本下载 | ✅ | ✅ |

## 2. 下载计划（`IosDownloader.planOf`）

```kotlin
private data class Planned(val title: String, val full: DownloadPlan, val todo: DownloadPlan)
```

- `full`：整本所有话（算进度分母、算目录序号）；
- `todo`：这次真正要下的——单话下载只有那一话；整本下载剔掉**整话已下完**的；
- 单话源（hitomi/绅漫/单话本 picacg）：一个 `id = null` 的 chapter，落在书名目录。

**整话已下完**的判据和 Android 一致：`DownloadStore.chapterPageCounts` 只统计「清单有页、每页文件都在」的话。

## 3. 目录规则

每话一个子目录，名字是**原始序号**（`01` / `02`），不是 plan 内下标：

```kotlin
dirName = (chapter.index + 1).toString().padStart(2, '0')
```

为什么必须显式给：单话下载时 plan 里只有一话，交给 `ChapterLayout` 按 plan 内下标补零会落到 `01`，
和第 2 话应有的 `02` 对不上。Android 的 `PicacgChapterPlan.dirName` 也是这一套。

> 这推翻了我之前「dirName 留空、交给 ChapterLayout 补零」的做法——那个只在整本下载时成立。
> 现在目录名仍然是 `01`/`02`（没改布局），只是序号改成按原始章节算。

**单话本**（picacg 的 `chapters` 为空，比如假数据编号 101）：也落成一个「话」——
`ChapterPlan(id = "1", dirName = "01")`，清单带 `chapterId=1`。这样下载页卡片显示
`1 話 · 12P`、阅读器按话读；详情页不显示章节区（判据仍是 `chapters.size > 1`）。
别的源（hitomi/绅漫）不受影响：它们的清单没有 `chapterId`，卡片只显示 `12P`。

## 4. 删某话

`DownloadStore.removeChapter(site, galleryId, chapterId)`：

1. 删那一话的子目录（单话源删整本目录）；
2. 重新数剩下的话：**一话都不剩就整条下载记录撤掉**（不留 0 页空记录、不留空目录）；
3. 还有话就写回新的完成页数（`downloadedPageTotal`）。

## 5. 界面

- 详情页章节行：一话一行，左侧点标题进阅读器读那一话，右侧是「下载」/「已下载 N 页」；
  「已下载 N 页」点开确认框，确认后回「下载」（500ms 轮询，删完立刻刷新）。
- 下载页卡片：完成态显示 `N 話 · NP`（页数取磁盘实际，删过话会变小）；单话源只显示 `NP`。

## 6. 冒烟

| 路由 | 做什么 | 期望 |
| --- | --- | --- |
| `picacg-dl-ch2` | 清空后只下第 2 话（假数据两话本） | 卡片 `1 話 · 12P`，目录只有 `02/` |
| `picacg-dl-ch1` | 再下第 1 话 | 卡片 `2 話 · 24P` |
| `picacg-dl-del-ch2` | 删第 2 话 | 卡片立刻回 `1 話 · 12P`，`02/` 消失 |
| `picacg-single` | 假数据单话本（编号 101）整本下载 | 详情无章节区，卡片 `12P` |

假数据：`PicacgFake.SINGLE_CHAPTER_NUMBERS = setOf(101)`（列表第 1 页第 2 本）。

## 7. 已知限制

- 同一本同时点两个不同的话，只有最后一个选择生效（一本一任务）；
- 删到 0 话时卡片整条消失（不是「0 页」），和 Android 一致；
- 真接口仍未验（需要账号）；假数据的两话本/单话本覆盖了目录与卡片规则。

## 8. 验收证据（run 47752488991，`ALIVE=53 / GONE=0`）

分支 `feat/ios-chdl-evidence`（基于 `dad7b5a` + 两条证据路由 + 一个 main 编译修复）。

| 路由 | 证据 |
| --- | --- |
| `picacg-dl-ch2` | 只下第 2 话：下载页 `1 話 · 12P 100%` |
| `picacg-dl-ch1` | 再下第 1 话：`2 話 · 24P 100%` |
| `picacg-dl-del-ch2` | 删第 2 话：立刻回 `1 話 · 12P 100%` |
| `picacg-single` | 单话本详情：`测试本·冬の温泉` 54 页，**没有章节区** |
| `picacg-single-dl` | 整本下载后：卡片 `1 話 · 12P 100%` |
| `picacg-single-read` | 读本地：阅读器 `测试本·冬の温泉 (12)`、**1/12** |

落盘（模拟器 Application Support）：

```
downloads/picacg/000000650000000000000000-测试本·冬の温泉/01/pages.json
  {"site":"picacg","galleryId":"000000650000000000000000","chapterId":"1",…12 pages}
downloads/picacg/000000640000000000000000-测试本·図書館の静寂/01/pages.json
  {"site":"picacg",…,"chapterId":"1",…12 pages}   # 删掉 02 之后只剩 01
```

日志（`ios-diag.log`）：

```
[smoke] single download FINISHED chapters={1=12}
[smoke] single-dl FINISHED chapters={1=12} total=12
[smoke] single-read pages=12
```

## 9. 顺带修的 main 编译问题（`c255645`）

`dad7b5a` 在 iOS 上**编不过**：渔夫的换源重搜（43506e5）给 core 的 `ResearchSource` 加了 `PICACG`，
但 iOS 的 `ui/ResearchSheet.kt` 里 `ResearchSource.toSite()` 的 `when` 没补分支（Kotlin 要求穷尽）。
修了两处：

- `ResearchSource.toSite()`：`ResearchSource.PICACG -> Site.PICACG`；
- `Site.toResearchSource()`：`Site.PICACG` 从 `null` 改成 `ResearchSource.PICACG`
  （否则 iOS 研究页永远不会出现「哔」选项）。
