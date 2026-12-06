# iOS 多源下载：可行性评估与实施方案

状态：**只评估，不写实现**（2026-12-06，分支 `feat/ios-download-plan`，基于 main `b518a65`；
判据修复与本文档一起跑的 `run 47643755731` SUCCESS，`ALIVE=23 / GONE=0`）。
Android 侧 M1 已落地（`SourceDownloader` + `pages.json` + 下载目录），这份文档回答：iOS 要怎么对位。

---

## 0. 结论先行

| 问题 | 结论 |
|---|---|
| 能复用 core 的取页能力吗 | **能**，而且几乎零成本：`CoreSources.detail(site, id)` 已经给出 `SourceImage(urls, headers, mimeType)`，转成页表就是几行 |
| 能复用 Android 的 `DownloadManager`/`SpiderQueen`/`DownloadService` 吗 | **不能**：那些在 `app/`，依赖 Android 的前台服务、Room、通知、SAF |
| 能不能直接复用 `SourceDownloader` 接口 | 现在在 `app/.../download/source/`，**要挪到 `core/common`** 才能共享；接口是纯 Kotlin（suspend + data class），挪动便宜 |
| 文件层用什么 | **okio**：core 已有 `expect val SystemFileSystem`，iOS 实现就是 `FileSystem.SYSTEM`（Apple 端是 okio 的真实实现）。注意 `openOutputStream()` 是 Android 专属（`Paths.android.kt`），iOS 用 `sink()` |
| 存储放哪 | **Application Support**（不是 Caches：Caches 会被系统在磁盘吃紧时清掉），并给下载目录打 **`NSURLIsExcludedFromBackupKey`**，别把几百 MB 图片塞进 iCloud 备份 |
| 后台能继续下吗 | **不能承诺**。iOS 没有前台服务；Ktor Darwin 不支持 `URLSession` 的后台配置。App 在前台才下，退后台靠 `beginBackgroundTask` 多跑一会儿（约 30 秒），回前台续 |
| 工作量 | 首版（hitomi 一本能下、能离线读、能暂停继续、有下载页）：**约 4 天**；加 htmanga 半天；CBZ 与导出另算 1.5 天 |
| 最大的三个风险 | 后台限制、内存里解码整页字节、htmanga 签名过期与 CBZ 格式 |

---

## 1. iOS 现在怎么取页（这决定了下载要插在哪）

链路：`DetailScreen` / `SourceDetailScreen` 拿到 `SourceGalleryDetail.pages` → 映射成 `PageRef(url, width, height, headers, isPageUrl)` → `ReaderScreen` → `ReaderPageView`。

| 源 | 取页方式 | 备注 |
|---|---|---|
| hitomi | 详情 `galleries/{id}.js` 一次给全 URL + `Referer` 头 | 直接用 `HeaderImage`（Coil）加载 |
| 绅士漫画 | 详情两跳（详情页 + `photos-gallery`），URL 带 `verify` 签名 | 签名**当天有效**，跨天 404（已在 `IOS-HTMANGA.md` §5 记为限制） |
| E 站 | 详情给的是**阅读页地址**，每页还要再请求一次解析原图 | `ReaderPages.kt` 用全局限流 `ehGate = Semaphore(2)` + 260ms 间隔 |
| nhentai | CDN URL，直接加载 | |
| 禁漫 | 章节接口给图片文件名，拼 URL | 多话，按章节 id 取 |

**关键事实**：进阅读器之前必须先联网拿「第 1..N 页分别是什么」。所以下载完不清单一库数据也没用——
飞行模式下连页表都拿不到，这就是 Android 加 `pages.json` 的原因，iOS 同样需要。

iOS 现在**没有 PageLoader 概念**：`ReaderPageView` 直接把 URL 交给 Coil，没有逐页失败回调、
没有本地/远程之分（这也是 htmanga verify 过期不能自动重试的根因，见 `IOS-HTMANGA.md` §5）。

---

## 2. 要新增的四层

### 2.1 取页层（复用 core，几乎不用写）

```kotlin
// shared/commonMain —— 只是把 core 的详情翻译成页表
suspend fun planPages(sourceId: SourceId, galleryId: String): List<DownloadPage> {
    val detail = CoreSources.detail(sourceId, galleryId)
    return detail.pages.map { img ->
        DownloadPage(url = img.primaryUrl, headers = img.headers, ext = extOf(img))
    }
}
```

- **不要**在 iOS 重写解析，源逻辑全在 core（`HitomiSource` / `HtmangaSource`）。
- 建议把 `DownloadPage` / `DownloadPlan` / `ChapterPlan` 三个**纯数据类**从 `app/` 挪进
  `core/common/.../download/`（码匠已定带章节的 `DownloadPlan` 形状，书虫在改）。
  iOS 直接用同一份类型，`pages.json` 的字段映射也就不会漂。
- `SourceDownloader` 接口本身也可以挪过来（`suspend fun plan(...)` 在 Kotlin/Native 正常工作），
  Android 的 runner 不用动，只是 import 换包名。

### 2.2 落盘层（新写，约 150 行）

```
<ApplicationSupport>/downloads/<site>/<sanitize(gid-title)>/00000001.webp
                                                  /00000002.jpg
                                                  /pages.json
```

- 目录名与文件名**照 Android 的规则**：`sanitize("$gid-$title")`、`%08d.<ext>`，扩展名按
  `SourceImage.mimeType` → URL 后缀 → `jpg` 兜底（同一本里允许混）。
- 写盘用 okio：`SystemFileSystem.sink(tmp).buffer().use { ... }` → `atomicMove` 改名。
  **别直接用 `FileSystem.SYSTEM.sink()` 之外的自定义 FileSystem**：书虫在 Android 上踩过
  `SystemFileSystem.sink()` 是 `TODO()`（那是 Android 自定义包装），okio 的 Apple 实现是好的。
- `pages.json`：**与 Android 同一份 schema v1**（见 `docs/MULTI-SOURCE-DOWNLOAD.md` §4.1），
  文件名、字段、`version` 不认识就当没有清单的规则都照抄。`headers` 必须存（hitomi 的 `Referer`），
  `savedAt` 保留（判断 htmanga 的 URL 是否过期）。

### 2.3 队列与状态层（新写，约 250 行）

| 项 | 方案 |
|---|---|
| 并发 | **单本串行、一本里页级并发 2**（和 E 站 `ehGate` 同口径）。hitomi/CDN 对并发敏感，抢太快会 429 |
| 重试 | 每页 3 次 + 退避（1s/3s/9s）；整批失败后**重拉一次页表**（gg.js 轮换、htmanga 签名过期都吃这一下），和 Android runner 同规则 |
| 断点 | 目录里已有的 `%08d.ext` 直接算完成，先扫一遍再开跑 |
| 进度 | Prefs：`download.<site>.<gid>.state`（0 无 / 1 等待 / 2 下载中 / 3 暂停 / 4 完成 / 5 失败）+ `done`/`total`；索引 `download.index`（枚举用，读取时自愈，和本地收藏同一套写法） |
| 暂停/继续 | 取消协程 → 状态写 3；继续时从扫描结果接着下 |
| 删除 | 删目录 + 清 Prefs + 从索引里摘掉 |
| 调度 | `CoroutineScope(SupervisorJob() + Dispatchers.Default)`。**K/N 上没有 `Dispatchers.IO`**（这个坑 iOS 侧踩过），用 Default 即可，IO 等待交给 Ktor/okio |

### 2.4 阅读器本地优先（改 `ReaderPageView`，约 60 行）

- `PageRef` 加 `localPath: String?`：详情页进阅读器前先查 `download.<site>.<gid>.state == 4`（完成）
  且目录里有这份清单，就把每页的本地路径填进去。
- `ReaderPageView`：`localPath != null` → 读文件字节 → `AsyncImage(model = bytes)`（`CoverImage` 已经这么干，
  这条路今天就能跑）。**注意内存**：单页解码到内存约 2–8 MB，双页模式同时两页；长本快速滑动会 GC 压力大。
  更好的做法是给 Coil 写一个 `Fetcher` 直接返回 `NSURL`（或 `okio.Path`），下一版再优化。
- 没有本地文件的源维持现状（URL 直连），行为不变。

---

## 3. 能不能复用 core 的下载接口：具体差异

| Android 侧 | iOS 侧 | 结论 |
|---|---|---|
| `SourceDownloader.plan(galleryId: String, chapter: String?)` | 同签名可用 | **挪 core/common 共享** |
| `SourceDownloadRunner`（协程 + 断点 + 重试 + 权限/通知） | 需要自己的，逻辑可照抄 | 各写一份（Android 那份依赖 Room/通知） |
| `DownloadManager` / `DownloadService`（前台服务、通知、限速统计） | **不存在对应物** | iOS 用应用内队列 + UI 进度 + `beginBackgroundTask` |
| `SpiderQueen` / `SpiderDen`（E 站私有分页、CBZ、目录） | 不适用 | E 站下载 iOS 继续「暂不支持」 |
| `DownloadDirs`（`(site,gid)` → 目录，查一次缓存） | 需要同等物（阅读器每页都要判断「下过没」） | 照抄成 iOS 版小对象，缓存 Map |
| `DownloadManifest`（`pages.json` 读写） | 逻辑可照抄（kotlinx.serialization + okio） | 两边共用 schema，代码各一份（`downloadLocation` 的含义不同） |
| Room `DOWNLOADS` 表 | iOS 不写 Room | **Prefs**（和阅读进度、本地收藏同一套取舍，已知不参与 WebDAV 同步） |

---

## 4. 存储位置：Application Support，且排除 iCloud 备份

```
~/Library/Application Support/EhViewerPro/downloads/...   ← 持久，系统不会主动清
~/Library/Caches/hitomi/covers/...                        ← 已有：封面，24h，可被清
```

- 下载 = 用户明确要保留的内容 → 不能放 Caches。
- 打 `NSURLIsExcludedFromBackupKey = true`：图片可以重下，不该占 iCloud 备份。
  这需要 `NSFileManager.setAttributes` 或 `NSURL.setResourceValue(forKey:)`，一个 iosMain 小函数。
- 不启用「文件 App 可见」（`UIFileSharingEnabled`），避免用户在外面删一半目录导致清单对不上；
  真要暴露，导出走分享面板（CBZ）而不是开目录。
- 容量：一本 60 页 webp 约 15–40 MB；300 页约 100–200 MB。设置里给「按站点/全部清理」。

---

## 5. 与 Android `pages.json` 的对齐（硬要求）

- 文件名、位置（下载目录内）、`version: 1`、字段语义**完全一致**（`docs/MULTI-SOURCE-DOWNLOAD.md` §4.1）。
- 写的时候必须 `encodeDefaults = true`，否则 `version` / `savedAt` 有默认值不会落盘，
  另一端会当成「没有版本」——书虫已经踩过一次。
- 读到不认识的 `version`：**当没有清单，回网络**，不要拿旧字段解释新文件。
- 多话源（picacg）：每话一个 `dirName` 子目录、每话一份 `pages.json`（码匠已定）。

---

## 6. 风险清单

| 风险 | 影响 | 处理 |
|---|---|---|
| **后台限制** | 锁屏/切走就停，用户以为在后台下完了 | 首版明说「请保持 App 在前台」；用 `beginBackgroundTask` 争取约 30 秒收尾；回前台自动续 |
| 整页字节进内存 | 双页 + 快速滑动内存峰值高，可能被系统杀 | 先按现有 `AsyncImage(bytes)` 跑通；第二步给 Coil 写文件 Fetcher |
| htmanga 签名过期 | 跨天继续下会 404 | 重试到失败后**重拉页表一次**；已下好的文件不看 URL |
| 磁盘占满 | 写到一半失败，清单与文件不一致 | 写 `.tmp` 再原子改名；开跑前估算剩余空间（`NSFileManager` 卷容量）并提示 |
| iCloud 备份膨胀 | 用户 iCloud 被占 | 下载目录排除备份 |
| 并发抢限速 | hitomi 429 / E 站 509 | 单本串行 + 页级并发 2 + 每页 20–50ms 间隔 |
| 进度写得太勤 | Prefs 频繁写 | 每页写 `done` 到内存，**每 5 页或每 2 秒**落一次盘；暂停/完成/失败必落 |
| 与 WebDAV 同步无关 | 用户在 Android 下过的本，iOS 看不到 | 明确写进文档：iOS 下载只在本机 |

---

## 7. 工作量与顺序

| 阶段 | 内容 | 估时 |
|---|---|---|
| **M1** | `DownloadPage`/`DownloadPlan`/`ChapterPlan` 挪 core；iOS 取页（hitomi）+ okio 落盘 + 状态 + `pages.json` + 阅读器本地优先 | 2 天 |
| **M2** | UI：详情页「下载 / 暂停 / 继续 / 删除」+ 进度条；新「下载」页（列表 + 单本进度 + 清空） | 1.5 天 |
| **M3** | htmanga（同一套，只多一个「签名过期重拉页表」） | 0.5 天 |
| **M4** | CBZ + 导出分享（见 §8） | 1.5 天 |
| **M5** | picacg 章节下载（等 Android 章节接口定稿 + 账号） | 等 |

先做 M1+M2 就有一个能用的版本（hitomi 能下、能离线读、能管理）。

---

## 8. CBZ 在 iOS 上怎么做（需要单独立项）

- Android 用 `java.util.zip`（`spider/CbzArchive.kt`），**iOS 没有**。
- 图片本来就不压缩，所以只需要**STORED** 的 zip 写入器：
  local file header + data + central directory + EOCD，CRC32 用 `platform.zlib.crc32`（iOS 自带 zlib）。
  纯 Kotlin 约 150 行，可放 core 供两端共用（Android 那份可以继续用 java.util.zip）。
- 另一个选项：**先不做 CBZ**，只做目录下载（阅读器能读即可）。建议 M4 再做，不要卡住 M1。

---

## 9. 冒烟与验收（iOS 没有输入注入，要专门设计）

| 路由 | 做什么 |
|---|---|
| `download-hitomi` | 进一本 hitomi 详情 → 直接触发下载（冒烟专用入口）→ 停在下载页截图（进度/状态） |
| `download-hitomi-done` | 第一次跑完后重进，下载页应显示「已完成」，目录里 6 个文件 + `pages.json` |
| `hitomi-read-local` | 进阅读器读同一本；**带 `DSH_SMOKE_OFFLINE=1` 时让 HTTP 层直接抛错**，页面仍能出图 → 证明读的是本地文件 |

`DSH_SMOKE_OFFLINE` 需要一个小开关（`DarwinSourceHttp` 里读环境变量就抛 `SourceException`），
正式包恒为关。这个开关比「关模拟器网络」可靠——模拟器网络跟宿主走，没法单独断。

验收口径（每源一次）：下载完成的文件数 = 页数、`pages.json` 页数一致、断网（或离线开关）能读第 1 页、
暂停后重启 App 能接着下。

---

## 10. 待拍板

1. **`SourceDownloader` 接口挪不挪 core/common**：我建议挪（纯数据 + suspend，两端都能用）；不挪的话 iOS 自己定义一份，字段要对齐。
2. **CBZ 优先级**：建议 M4，不阻塞 M1。
3. **只在前台下载**能不能接受：建议接受，并在 UI 上写明（iOS 后台下载要 native `URLSession` 后台配置，Ktor 不支持）。
4. **下载目录排除 iCloud 备份**：建议排除。
5. **下载页要不要进抽屉**：我倾向和 Android 一致放进抽屉（iOS 现在只有 主页/收藏/本地收藏/历史/设置）。
