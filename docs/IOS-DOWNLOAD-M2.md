# iOS 下载 UI（M2）

状态：**已实现**（2026-12-07，分支 `feat/ios-download-m1`，基于 main `eb55b06`）。
下载契约已改用 **core/common 的 `com.ehviewer.core.download`**（见 §2.1）。
M1（取页/落盘/状态/pages.json/本地优先）见 `docs/IOS-DOWNLOAD-M1.md`；本文只写 M2 的界面。

---

## 1. 做了什么

| 位置 | 内容 |
|---|---|
| 详情页（hitomi / 绅士漫画） | `DownloadActionBar`：下载 / 暂停 / 继续 / 删除下载 + 进度条 + 「离开 App 会暂停，回来自动继续」 |
| 抽屉 | 五站都加了「下载」入口（按当前站点隔离，和站点胶囊一致） |
| 下载页 | `DownloadsScreen`：标题、`状态 x/y`、百分比、进度条、暂停/继续/删除；点卡片进详情（返回回下载页） |
| 状态校正 | 启动 `markInterruptedAsPaused()`；打开下载页 `reconcileRunning()`（状态是「下载中」但引擎没跑 → 改「已暂停」） |
| 后台 | `BackgroundTask`（`beginBackgroundTask`）包住整次下载，只争几十秒宽限期；到期记日志，回前台自动续 |

## 2.1 下载契约改用 core（`eb55b06` 之后）

| 以前（M1） | 现在 |
|---|---|
| iOS 自己把 `SourceImage` 映射成 url/headers/ext | 用 core 的 `DownloadPage(url, headers, ext)` + `extension()`（扩展名规则只有一份） |
| 单话直接写书名目录 | `ChapterLayout.relativeDir` 算子目录：单话不建子目录、多话 `01-…`/`02-…`（补零规则在 core 里） |
| 清单没有章节 | `pages.json` 的 `chapterId`（可选，v1 不变）；阅读器还原多话目录时**先按 chapterId 排，缺了按子目录名排** |
| 页数/结构来源 | `DownloadPlan.totalPages`；失败重拉时用 `sameShape` 对比，结构变了就不采用 |

**取页器注册表不需要照搬**：Android 的 `SourceDownloaders` 留在 app（JVM `ConcurrentHashMap`），
iOS 这边源的装配本来就在 `CoreSources` + `IosSources` 里，直接调 core 的 `Source.detail`
就行，没必要再包一层注册表。等 iOS 接上 picacg 之后，`IosDownloader` 里按 `chapter` 循环拼多个
`ChapterPlan` 即可，目录/清单/断点/重试都不用动。

**E 站仍是例外**：Android 用 `SourceDownloaders.forSiteOrNull` 让 E 站落到 SpiderQueen，
iOS 没有 SpiderQueen，也不提供 E 站下载（详情页不显示下载区）。

## 2. 为什么有些地方"看起来能点其实没有"

- **E 站 / nhentai / 禁漫的详情页没有下载按钮**：iOS 只接了 core 源（hitomi、绅士漫画）的取页器。
  E 站要 H@H + ptoken，nhentai/禁漫的取页器还没写。下载页对这三个站会显示空态（明确的，不是白屏）。
- ~~下载页没有多选/导出/CBZ~~ → **已补**：CBZ 导出（M4，STORED zip）与下载页多选/批量操作都在 2026-12-08 补上，见 `IOS-DOWNLOAD-SELECT.md`。
- **没有通知**：iOS 没有前台服务，进度只在 App 内。

## 3. 进度条为什么自己画

`LinearProgressIndicator` 在这套 Compose（1.11 / M3 1.4 线）里 `progress` 参数从 `Float` 变成了
`() -> Float`，两种写法在不同版本上编不过。一个 4dp 的进度条不值得赌版本，直接用两个 Box 画。

## 4. 状态轮询（0.5 秒）

状态存在 `Prefs`（不是 Room），所以用 `rememberDownloadUiState` 每 500ms 读一次，而不是 Flow。
理由：读一次就是一次字符串取值；同一时间最多一个下载任务；为一个进度条引入观察者不值当。
下载页的列表是 1 秒刷一次（条目少）。

## 5. 冒烟

**实拍**（`run 47668154430` SUCCESS，`ALIVE=29 / GONE=0 / UNKNOWN=0`，产物 `out/m2/`）：

| 截图 | 结果 |
|---|---|
| `downloads-page.png` | 「下载（1）」：ISH BARBARIA、`已完成 6/6`、100% 满条、删除按钮、底部「离开 App 会暂停，回来自动继续」 |
| `downloads-paused.png` | 摆成暂停态：`已暂停 3/6`、50% 半条、继续 + 删除 |
| `hitomi-dl-detail.png` | 详情页下载区：继续 + `已暂停 3/6` + 进度条，同屏还有收藏 / 开始阅读 / 相关推荐（状态和下载页是同一个） |
| `hitomi-read-local.png` / `hitomi-net-offline.png` | M1 的探针证据仍然成立（426 KB 有图 / 96 KB 空白） |

磁盘上仍是 `downloads/hitomi/4383139-ISH BARBARIA/00000001..6.webp + pages.json`。

| 路由 | 看什么 |
|---|---|
| `downloads-page` | 下载页：已完成那一本 `已完成 6/6`、100%、删除按钮 |
| `downloads-paused` | 下载页：状态摆成「已暂停 3/6」→ 继续按钮 + 进度条（**这条是摆出来的状态，只验渲染**） |
| `hitomi-dl-detail` | 详情页下载区：`删除下载` + `已下载 6 页`，同屏还有收藏/續讀 |

## 6. 只能手测的

1. 点「下载」→ 进度条真实走动 → 点「暂停」→ 再「继续」→ 完成后「删除下载」。
2. 下载中切到别的 App：回来应继续（状态可能闪一下「已暂停」，因为有 `reconcileRunning`）。
3. 下载中杀进程再开：下载页显示「已暂停」，点「继续」能从断点接着下。
4. 下载完成后进阅读器：不联网也能翻（M1 的本地优先）。
5. 切站点看下载页：只显示当前站的条目。

## 7. 已知限制

1. **离开 App 就停**：宽限期用完必被挂起，不要承诺后台下完。
2. **单任务**：点第二本会取消第一本（`start` 里 `job?.cancel()`）。
3. ~~没有批量/多选，删除只能一本一本删~~ → **已补**（2026-12-08）：长按进选择态、全选、批量开始/暂停/删除/导出，见 `IOS-DOWNLOAD-SELECT.md`。
4. **没有封面**：下载页只显示标题（M1 没存缩略图；要的话得把 `SourceImage` 的封面一起落清单）。
5. **E 站仍不支持下载**（和 Android 的定位一致：E 站走 SpiderQueen，iOS 没有对位实现）。
