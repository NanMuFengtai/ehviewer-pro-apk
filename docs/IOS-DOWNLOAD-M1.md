# iOS 多源下载 M1（取页 / 落盘 / 状态 / 清单 / 本地优先）

状态：**已实现（无 UI）**（2026-12-06，分支 `feat/ios-download-m1`，基于 main `b518a65`）。
设计见 `docs/IOS-DOWNLOAD-PLAN.md`；码匠拍板的五条按这里落地。M2（下载页 UI）单独一笔。

---

## 1. 这一批做了什么

| 层 | 文件 | 内容 |
|---|---|---|
| 目录 | `shared/.../ios/download/DownloadDirs.kt` + `DownloadDirs.ios.kt` | `Application Support/downloads`，首访创建，打 `NSURLIsExcludedFromBackupKey` |
| 命名 | `DownloadLayout` | 目录 `sanitize("<gid>-<title>")`、文件 `%08d.<ext>`，和 Android 完全一致 |
| 清单 | `ios/download/PagesManifest.kt` | `pages.json` **schema v1**（字段名照 `docs/MULTI-SOURCE-DOWNLOAD.md` §4.1），不认识的 `version` 当没有 |
| 状态 | `ios/download/DownloadStore.kt` | Prefs：`download.dir/state/done/total/title.*` + `download.index`；`markInterruptedAsPaused()` |
| 引擎 | `ios/download/IosDownloader.kt` | 单本串行、页间 20ms、每页 3 次退避、整页失败重拉一次页表、断点扫描、`.part` 原子改名 |
| 阅读器 | `ui/ReaderPages.kt` + `ui/ReaderScreen.kt` | `PageRef.localPath`；有本地文件就读盘，没有照旧走网络 |
| 冒烟 | `net/OfflineGuardHttp.kt`、`net/IosLog.kt`、workflow 路由 | `DSH_SMOKE_OFFLINE=1` 断网；下载目录整份拷进产物 |

### 取页：为什么不定义 DownloadPage

`DownloadPage` / `DownloadPlan` / `ChapterPlan` / `SourceDownloader` 现在还在 **`app/`**（Android 侧），
core/common 里没有。码匠说「负责挪的是 Android 侧那个文件，iOS 只 import，别复制一份」，
Android 还没挪，所以这批**不复制类型**：直接吃 core 已有的 `SourceImage`（`urls / headers / mimeType`），
扩展名按 `mimeType → URL 后缀 → jpg` 推。

等那几个类型挪进 core/common，iOS 只要把 `IosDownloader` 里「`SourceImage` → 文件名」那两行换成
`DownloadPage.ext`，其余不动。

---

## 2. 目录与文件（和 Android 对位）

```
<Application Support>/downloads/hitomi/4383139-ISH BARBARIA/
    00000001.webp
    …
    00000006.webp
    pages.json
```

- 目录名和文件名规则与 Android 相同（`sanitize("$gid-$title")`、`%08d`，0-based 入参落 1-based 名字）。
- **只存相对目录**在 Prefs 里：iOS 的容器绝对路径在升级/重装时可能变，存绝对路径会一升级全失联。
- `pages.json` 与 Android 同一份 schema；`version` 不认识就回网络；写的时候 `version`/`savedAt` 一定落盘。

---

## 3. 引擎规则（照 Android `SourceDownloadRunner`）

| 规则 | 实现 |
|---|---|
| 并发 | 一次一本；页串行，页间 `delay(20)` |
| 重试 | 每页 3 次，退避 1s / 3s |
| 页表失效 | 某页彻底失败后**重拉一次 detail**（gg.js 轮换、htmanga `verify` 跨天都吃这一下），页数变化不采用（避免页错位） |
| 断点 | 开跑前扫目录，已有非空 `%08d.ext` 直接算完成 |
| 原子性 | 先写 `xxx.part` 再 `atomicMove`，半截文件不算有效页 |
| 进度 | 每 5 页 / 每 2 秒 / 结束 / 失败落一次 Prefs（不是每页） |
| 暂停 | 取消协程 + 状态写「已暂停」；继续时靠扫描跳过已下页 |
| 被系统杀 | 启动时 `markInterruptedAsPaused()` 把「下载中」改成「已暂停」 |
| 完成判定 | 清单里每页文件都在且非空 → FINISHED，否则 ERROR |

**后台限制**：iOS 没有前台服务。App 退后台后进程被挂起，协程跟着停；回前台继续（不算失败）。
首版按「保持 App 在前台」设计，M2 的 UI 要写明「离开 App 会暂停，回来自动继续」；
`beginBackgroundTask` 争取的那 ~30 秒留到 M2 和 UI 一起做。

---

## 4. 阅读器本地优先

- `PageRef.localPath`：有值就直接读盘（okio 读字节 → `AsyncImage(bytes)`），不发任何请求。
- `ReaderScreen` 里统一填：`DownloadStore.localPages(site, galleryId)` 返回 null（没下完 / 清单不在 /
  文件缺页）就整本照旧走网络，**不会出现「一本里一半本地一半远程」的半吊子状态**。
- 补齐页表不联网：`pages.json` 里的 URL + 本地文件足以进阅读器（`hitomi-read-local` 路由就是这么造的）。

---

## 5. 冒烟怎么验（三条路由，缺一不可）

| 路由 | 环境 | 期望 |
|---|---|---|
| `download-hitomi` | 正常 | 下 4383139（6 页）→ 进阅读器；日志有 `[download] resume 0/6`…`[download] done …6/6` |
| `hitomi-read-local` | 探针 URL（见下） | 页表来自 `pages.json`、每页带 `localPath`，URL 换成不可解析的 `https://invalid.invalid/probe-N.webp` → **图必须出来** |
| `hitomi-net-offline` | 探针 URL + `allowLocalFiles=false` | 同样的探针 URL、同样的页表，既不带本地路径也不许读本地 → **必须报错** |

**为什么用探针 URL 而不是断网开关**：第一版用 `DSH_SMOKE_OFFLINE=1` 只拦了 core 的 HTTP，
图片走的是 Coil 自己的网络栈 + 磁盘缓存，结果对照组也出了图（假绿）。第二版把 Coil 的
fetcher/缓存也关了，**对照组还是出图**——查 `sim-log` 看到进程里仍有 CFNetwork 请求，
说明这个 env 开关没能可靠地压住所有取图路径。

最后改成**不依赖任何环境变量**：两条路由都把 URL 换成 `invalid.invalid` 的探针，
能显示就只可能是读盘，显示不出来就是真的没读盘。`DSH_SMOKE_OFFLINE` 保留作为额外一层，
但证据不依赖它。

**实拍**（`run 47661545341` SUCCESS，产物 `out/m1d/`）：

| 截图 | 结果 |
|---|---|
| `download-hitomi.png` | 下载完直接进阅读器，1/6 正常出图 |
| `hitomi-read-local.png`（426 KB） | 探针 URL + `localPath` → **图照常出来** = 读的是下载目录里的文件 |
| `hitomi-net-offline.png`（23 KB） | 探针 URL、无本地路径、不许读本地 → **整页空白** = 没有本地文件就什么也没有 |

产物里的下载目录：

```
downloads/hitomi/4383139-ISH BARBARIA/00000001.webp … 00000006.webp + pages.json
```

`pages.json` 内容（节选，字段顺序就是 schema）：

```json
{"version":1,"site":"hitomi","galleryId":"4383139","title":"ISH BARBARIA",
 "pages":[{"url":"https://w2…webp","headers":{"user-agent":"…","referer":"https://hitomi.la/"},"ext":"webp"}, …]}
```

**`[smoke] offline=false` 是这轮的一个重要发现**：不管 workflow 怎么传
`SIMCTL_CHILD_DSH_SMOKE_OFFLINE=1`，App 里读到的都是 false（诊断日志里能直接看到）。
所以**别信这个开关**，要证明「读的是本地文件」用探针 URL。

workflow 还会把 `<container>/Library/Application Support/downloads` 整份拷进 `artifacts/downloads/`，
打印文件列表、`pages.json` 内容、`xattr`（看备份排除标记）——这是「文件真的落盘」的硬证据，
因为 Application Support 不在 Documents 里，`simctl get_app_container` 之外看不到。

---

## 6. 双端差异（当前）

| 项 | Android | iOS |
|---|---|---|
| 元数据/状态 | Room `DOWNLOADS`（含 `GID_TEXT`） | Prefs（不参与 WebDAV 同步） |
| 目录 | `downloadLocation`（SAF/外部目录） | Application Support/downloads（排除 iCloud 备份） |
| 队列 | 前台服务 + 通知 + 限速统计 | 应用内协程（前台），无通知 |
| CBZ | 有（`CbzArchive`） | **没有**（M4 再写 STORED zip 写入器） |
| UI | 下载页 + 详情页按钮 | **还没有**（M2） |
| 多话（picacg） | `DownloadPlan.chapters` | 等 Android 定稿把类型挪进 core 再接 |

---

## 7. 已知限制

1. **没有 UI**：这一批只能通过冒烟路由触发，正常用户还没法点「下载」。
2. **不会后台下**：离开 App 就停，回来自动续（M2 会在 UI 写明）。
3. **单任务**：一次只跑一本，排队/批量留给 M2。
4. **内存**：本地页读字节进内存再解码；双页 + 快速滑动内存压力大，后面给 Coil 写文件 Fetcher。
5. **E 站不参与**：iOS 的 E 站下载仍是「暂不支持」（E 站要 H@H/ptoken，Android 那边也只有 SpiderQueen 能下）。
6. **没有 CBZ / 导出**（M4）。
