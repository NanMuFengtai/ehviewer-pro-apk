# 多源下载可行性设计

> 分支 `docs/multi-download`，基于 `origin/main` @ `4dbd737`，写于 2026-12-06。
> 本文只出方案，不含实现。所有「现状」都是读代码实测的，带文件与行号。
> 相关：[MULTI-SITE-PLAN.md](MULTI-SITE-PLAN.md)、[HITOMI.md](HITOMI.md)、[HTMANGA-PARSER.md](HTMANGA-PARSER.md)、[PICACG.md](PICACG.md)、[NHENTAI.md](NHENTAI.md)、[DATA-LAYER-PLAN.md](DATA-LAYER-PLAN.md)。

---

## 0. 结论先行

1. **不要给每个源再写一套下载体系**，把「下载」拆成三层：存储层（现成的 `SpiderDen` + `DOWNLOADS`）、取页层（每源一个适配器，回答「第 i 页的地址和请求头是什么」）、驱动层（现成的 `DownloadManager` 单任务队列 + `DownloadService` 前台服务）。缺的只有取页层。
2. **hitomi、htmanga 零 schema 改动**：两本的整本页表一次就能拿全，直链下载，`DOWNLOADS`/`DOWNLOAD_DIRNAME` 在 M0 就已经是 `(SITE, GID)` 复合主键。
3. **picacg 也不需要新表**：一本一个任务、任务内按章节串行，章节进度由磁盘目录推断；真要显示「哪几话已下」再占 `v27` 加一个可空列（迁移成本＝一条 `ALTER TABLE ADD COLUMN`）。
4. **真正的风险不是代码量，是两个「会过期的东西」**：htmanga 的 `verify` 签名当天 00:00 UTC 失效（URL 不能落库）、hitomi 的 gg.js 域名映射 + 必须带 `Referer`。第三是盘占用——现在所有源的页图都在 `cacheDir`，系统随时清。
5. **工作量**：公共层 3 人日、hitomi 2、htmanga 2、picacg 3、收尾 1。建议顺序：公共层 → hitomi（验证模型）→ htmanga（验签名重试）→ picacg（最复杂）。

---

## 1. 现状盘点（实测）

### 1.1 现在有三条「下载」链路，各干各的

| 链路 | 入口 | 存储 | 索引 | 下载页可见 | 可导出 | 断点 |
|---|---|---|---|---|---|---|
| **E 站主链路** | 详情「下载」→ `CommonOperations.startDownload`（`ui/CommonOperations.kt:118`） | `downloadLocation/<dirname>/`（`spider/SpiderDen.kt:620`） | `DOWNLOADS` + `DOWNLOAD_DIRNAME` | ✅ | ✅ | ✅ part 文件续传 |
| **nhentai 旁路** | 详情页按钮 → `NhentaiDownloads.start`（`nhentai/NhentaiDownloads.kt:84`） | `filesDir/nhentai/downloads/<id>/`（`nhentai/NhentaiDownloads.kt:58`） | `nhentai/downloads.json`（`nhentai/NhentaiDownloads.kt:59`） | ❌ | ❌ | ✅ 存在的页跳过 |
| **禁漫缓存预热** | 章节页 → `JmDownloader.downloadChapter`（`jm/JmDownloader.kt:15`） | 就是阅读器缓存 `cache/jm4/<本子>/<章节>/` | 无 | ❌ | ❌ | ❌（注释里写明「不是正式下载管理」） |

结论：**nhentai 那条不要再复制第三遍**。它不进下载页、不能多选批量、不能导出，用户第一句就会问「为什么只有 E 站有下载」。多源下载统一走 `DOWNLOADS`。

### 1.2 E 站主链路里，哪些私有、哪些可复用

| 组件 | 职责 | 复用性 |
|---|---|---|
| `DownloadManager`（`download/DownloadManager.kt:77`） | 队列、状态机、DB 读写、通知流 | ✅ 通用。内存索引已按 `DownloadKeys.of(site,gid)`（`core/download/DownloadKeys.kt`） |
| `DownloadService`（`download/DownloadService.kt:61`） | 前台服务、通知、`ACTION_START` 等（:141-162） | ✅ 通用，只转发给 `DownloadManager` |
| `SpiderDen`（`spider/SpiderDen.kt:77`） | 目录、`00000001.ext` 命名、`.tmp` 原子改名、CBZ 生成、parts 续传 | ✅ 存储部分通用；构造吃 `GalleryInfo`，cache key 用 gid |
| `CbzArchive` / `ComicInfo`（`spider/CbzArchive.kt`、`spider/ComicInfo.kt`） | 写 CBZ + `ComicInfo.xml` + 写后校验 | ✅ 通用 |
| `SpiderQueen`（`spider/SpiderQueen.kt:69`） | 页数、页面 URL、H@H 节点、原图兜底、racing、mode | ❌ E 站私有。**页数和 URL 全靠 `EhEngine`**（`SpiderQueen.kt:389` `getPreviewList`、`:417` `getPTokenFromInternet`、`:760` `getOriginalImageUrl`） |
| `EhEngine` | ptoken / nl / 原图地址 / 画廊列表填充 | ❌ E 站私有 |

也就是说：**下载一条的骨架是通用的，只有「第 i 页的 URL 从哪来」是站点私有的**。

### 1.3 各源现在怎么取图

| 源 | 页表来源 | 图片请求 | 落盘位置 | 过期规则 |
|---|---|---|---|---|
| hitomi | `HitomiRepository.detail(id)` 一次给全整本 `pages: List<SourceImage>` | 必须带 `Referer: https://hitomi.la/`；域名从 gg.js 动态取（[HITOMI.md](HITOMI.md)） | `cacheDir/hitomi/<id>/<n>.webp`（`hitomi/HitomiImages.kt:26,31`） | gg.js 映射轮换后旧域名会 404 |
| htmanga | `HtmangaSource.detail` 先详情再抓阅读页，拿整本图片表 | 无防盗链（带不带 Referer 都 200） | `cacheDir/htmanga/<id>/<n>.<ext>`（`htmanga/HtmangaImages.kt:24,26`） | URL 带 `verify=<当天00:00 UTC>-<40位>`，**当天有效，不能落库**（[HTMANGA-PARSER.md](HTMANGA-PARSER.md) §URL 规律） |
| picacg | `detail(id, chapter)` 逐话给页表 | 走 `PicacgHttp`（带签名/登录态），假数据走 `PicacgFake` | `cacheDir/picacg/<comicId>-<chapter>/<n>.<ext>`（`picacg/PicacgImages.kt:30`） | 会话 token，401/1005 需重登 |
| nhentai | `NhentaiApi.Detail` | 多候选 CDN | `filesDir/nhentai/downloads/...` + `cacheDir` | 无 |
| 禁漫 | `JmCache.chapterOrLoad` | 去乱序 | `cache/jm4/...` | 无 |

**共性**：hitomi / htmanga / picacg 的现有落盘都在 `cacheDir`，只能当缓存用（系统可清、用户可清、设置里「清除缓存」会连带清掉）。正式下载必须落到 `downloadLocation`（用户在设置里选的那个目录，`DownloadManager.kt:957`）。

### 1.4 三个隐性坑（这轮读代码才看清）

1. **`SpiderQueen.sQueenMap` 只按 gid**（`spider/SpiderQueen.kt:514` `private val sQueenMap = mutableMapOf<Long, SpiderQueen>()`，:524 `getOrPut(gid)`）。多源共用这个引擎时，E 站 gid=123 和 hitomi gid=123 会拿到**同一个** queen——正是 `DownloadKeys` 那次修的那个串站问题，在下层还留了一个。多源实现要么按 `site:gid` 改 key，要么非 E 站根本不进 `SpiderQueen`。
2. **`DOWNLOADS` 的进度字段不落盘**：`speed/remaining/finished/downloaded/total` 全是 `@Ignore`（`core/data/.../model/DownloadInfo.kt:60-72`）。重启后 E 站靠扫目录 + `SPIDER_INFO` 重算；多源也得有自己的「扫目录重算」。
3. **重启后任务不自动续**：`EhDB.getAllDownloadInfo()` 会把 `STATE_WAIT/STATE_DOWNLOAD` 直接结算成 `STATE_NONE`（`EhDB.kt:544-548`），用户要再点「全部开始」。多源沿用这个行为即可，别自己造自动续传。

---

### 1.5 实现时踩到的两个真问题（M1 已修）

1. **Android 的 `SystemFileSystem.sink()` 是 `TODO()`**（`core/common/src/androidMain/.../AndroidFileSystem.kt:202`）。
   第一版用它写页文件，设备上每页都抛 `NotImplementedError: An operation is not implemented`，
   17 页全失败。正确写法是 core 的 `Path.openOutputStream().sink()`。
2. **`CommonOperations.startDownload` 的续传只带 gid**（`DownloadService.startRangeDownload(LongArray)`），
   按 E 站查。非 E 站条目（甚至 E 站同 gid）在下载列表里点「继续」时找不到，表现为**点了没反应**。
   改成按站点逐本 `DownloadService.startDownload(entity)` 下发。

## 2. 目标架构：三层

```
┌────────────────────────────────────────────────────────┐
│ 驱动层  DownloadManager（单任务串行）+ DownloadService    │  ← 现成，改一处分发
│         EhApplication / 下载页 / 通知 / 多选 / 导出      │
├────────────────────────────────────────────────────────┤
│ 取页层  SourceDownloader（按 SiteKey 注册）              │  ← 本批要写的
│         suspend plan(gid, chapter) -> DownloadPlan       │
│         plan.pages: List<PageRef>（urls + headers）      │
├────────────────────────────────────────────────────────┤
│ 存储层  SpiderDen（目录/命名/part/CBZ）+ DOWNLOADS 表     │  ← 现成
└────────────────────────────────────────────────────────┘
```

### 2.1 接口草案（不给实现，只定形状）

落地后的形状（M1 已合入、按多话源的反馈定稿）：

```kotlin
// app 模块，和下载器同层；不进 core：下载是 Android 独有的能力
interface SourceDownloader {
    /**
     * 这本（或这一话）的页表，顺序就是阅读顺序；失败直接抛，由 runner 转成任务失败。
     *
     * id 用 String：picacg 的 comic id 是 24 位十六进制，装不进 Long。
     * 需要数字的源自己 toLongOrNull()，拿不到就抛。
     */
    suspend fun plan(galleryId: String, chapter: String? = null): DownloadPlan
}

data class DownloadPlan(val chapters: List<ChapterPlan>)

data class ChapterPlan(
    val id: String? = null,          // 单话源 null；picacg 是 "1".."n"
    val title: String? = null,       // 展示用；清单里的 title 优先用它
    val dirName: String? = null,     // picacg 形如 "01-标题"；null 用补零序号
    val pages: List<DownloadPage> = emptyList(),
)

data class DownloadPage(val url: String, val headers: Map<String, String> = emptyMap(), val ext: String? = null)
```

**为什么不是扁平的 `List<DownloadPage>`**：picacg 一本多话，扁平结构表达不了「这本书有哪几话、
每话落哪个目录、每话多少页」。单话源（hitomi/绅士漫画/E 站）返回一个 `id = null` 的 chapter，
runner 那边不建子目录，行为和扁平版完全一样。

`DownloadPage` 只描述「这一页怎么拿、存成什么扩展名」；落盘、断点、进度、CBZ 全在
`SourceDownloadRunner` 和 `SpiderDen` 里，所以每接一个源只要十几行。

**为什么复用 `Source`/`SourceGalleryDetail` 而不是新造接口**：`Source.detail(id, chapter)` 已经统一 `chapters` + `pages`（`core/source/SourceModels.kt:131`），iOS 也吃同一套契约，单测可以 fake。一个 `SourceDownloader` 的实现里 90% 就是「调 detail，把 pages 拿出去」。只有 picacg 的章节表需要多一层，因为它得逐章 `detail(id, chapter)`。

### 2.2 驱动层怎么改（E 站零回归）

`DownloadManager.ensureDownload()`（`download/DownloadManager.kt:211-245`）现在无条件 `SpiderQueen.obtainSpiderQueen(info, MODE_DOWNLOAD, callback)`（`download/DownloadManager.kt:232`）。改成：

```kotlin
val runner = when (info.site) {
    SiteKey.EH -> SpiderQueenRunner(...)      // 现有逻辑原样搬进来
    else -> SourceDownloadRunner(...)          // 新：调 SourceDownloader + SpiderDen 落盘
}
```

`TaskListener` / `notifyPageDownload` / `onGetPages` 这套回调签名不用动，新 runner 照着实现就行，下载页和通知都感知不到差别。

---

## 3. 各源方案

### 3.1 hitomi（直链，整本）— 最简单的那个，建议先做

- **页表**：`HitomiRepository.detail(id)` 一次返回整本 `pages: List<SourceImage>`，不需要逐页问服务器。
- **请求**：每页 `SourceImage.headers` 里已经带 `Referer`（[HITOMI.md](HITOMI.md)），直接交给落盘器。
- **目录**：`downloadLocation/<dirname>/00000001.webp`，`dirname` 由 `(site,gid)` 生成（`SpiderDen.kt:610-624`）。
- **断点**：文件存在即跳过；写 `.tmp` 再改名（`HitomiImages.ensure` 已经在用这个手法，可以直接抬成公共工具）。
- **阅读器**：`HitomiPageLoader` 取页前先查下载目录，命中直接返回本地 `PathSource`（模板见 `NhentaiImages.ensure:115`）。进程被杀也不影响：文件在，重进就在。
- **离线详情**：把 `SourceGalleryDetail` 序列化一份到下载目录（`detail.json`），离线时详情页不转圈、不用先联网再进阅读器。

风险：gg.js 域名轮换后旧域名 404 → 下载器失败重试用 `HitomiImages` 已有的「刷新一次详情再试」逻辑，不要自己再写一套。

### 3.2 htmanga（直链，签名按天）

- **页表**：`detail` 会先取详情再抓阅读页，拿整本图片表（`HtmangaSource.detail`）。
- **URL 不能落库**：`verify=<当天 00:00 UTC>-<40位>`，当天有效。断点记录只存「哪些页已落盘」，不存 URL。
- **跨天续传**：任务（重新）开始时**重新拉一次 detail**，用新签名。这一点必须写进代码注释，否则明年一定会有人把 URL 缓存进 JSON。
- **失败重试**：单页 404/403 时整本重拉 detail 换签名再试一次（`HtmangaPageLoader` 现在已有这个逻辑，搬到下载器里，别两处各写一份）。
- 其余同 hitomi。

### 3.3 picacg（章节，最复杂）

- **粒度**：建议 **一本一个下载任务**，任务内按 `chapters` 顺序串行下。理由：一话一个任务会让下载页出现「一本 48 页 12 话 → 12 张卡」，多选/批量/导出全乱。
- **页表**：`detail(id, chapter)` 每章一次调用（章节表来自第一次不带 chapter 的 detail）。
- **目录**：`downloadLocation/<dirname>/<两位章节序>-<章节标题>/00000001.jpg`。
    - 注意：阅读器里的 `PicacgImages` 目前按 `<comicId>-<chapter>` 建目录（`picacg/PicacgImages.kt:30`）。下载目录必须与阅读器的查找规则对齐，否则「下完了但阅读器还去缓存里下」。两个选择：(a) 阅读器加「先按下载目录找」的映射；(b) 下载也用 `<comicId>-<chapter>` 作为子目录名。**建议 (a)**，目录名对人可读，映射只是一行。
- **进度**：下载页显示「3/12 话 · 24/48 页」。章节状态由磁盘推断（目录在 + 页数够 = 该话完成），不需要新表。真要持久化「哪几话已下」再考虑 `DOWNLOADS` 加可空列，那是 v27 的事。
- **鉴权**：任务开始前 `PicacgSession.ensureRestored()`，401/1005 重登一次，失败即整任务失败并给出可读原因；`1029` 时钟偏差提示校准，不重试（和现有登录路径一致，见 [PICACG.md](PICACG.md)）。

### 3.4 nhentai / 禁漫（本批不动，但记一笔）

- nhentai 已有可用旁路，**建议在 M5 收尾时收编进 `DOWNLOADS`**，否则下载页永远缺一个站，而且要维护两套索引。
- 禁漫只有缓存预热，没有页表持久化，本批不纳入。

---

## 4. 目录结构与 CBZ

- **目录名**：`sanitize("$gid-$title")`，存在 `DOWNLOAD_DIRNAME(site,gid)`。两站同 gid 的标题不同就不会撞（`SpiderDen.kt:610-624`）。
- **文件名**：沿用 `perFilename(index)` → `%08d.ext`（`SpiderDen.kt:608`）。
- **扩展名**：按 `SourceImage.mimeType` 或 URL 后缀推，写进文件名。htmanga 有 webp/jpg 混杂，**同一本里扩展名可以不同**，阅读器按「任一扩展名找得到就算有」处理（`HitomiImages` 现在只认 `.webp`，多源化要放宽）。
- **CBZ**：`CbzArchive.write(pages)` + `ComicInfo.xml` 现成（`spider/CbzArchive.kt:101`）。E 站的开关是 `Settings.saveAsCbz`（`Settings.kt:185`）。要决定：这个开关是「全局」还是「E 站专用」。建议全局（用户理解不了「为什么 E 站能存 CBZ、hitomi 不能」）。
- **导出**：`ExportRunner` 已按 `(site,gid)` 取 `DownloadInfo`（`export/ExportRunner.kt:102`），多源下载后能直接进导出。但 `classify` 的 CBZ 校验里假定的是「文件名 `<gid>.cbz` + STORED + `00000001.png`」（质检上轮踩过），多源导出要补一条按源放宽的校验。

---

### 4.1 下载目录清单 `pages.json`（v1）

下载任务拿到页表时，往下载目录里写一份清单。**没有它就等于下载完离线打不开**：
阅读器进一本要先拿「第 1..N 页分别是什么」，这一步原来是联网的，飞行模式下直接
「网络连接失败」。

位置：`downloadLocation/<dirname>/pages.json`，和页文件放在一起。
**多话源每话一份**：`downloadLocation/<dirname>/<话目录>/pages.json`（目录名取
`ChapterPlan.dirName`，没给就用补零序号 `01`、`02`…）。

```json
{
  "version": 1,
  "site": "hitomi",
  "galleryId": "4383139",
  "title": "ISH BARBARIA",
  "pages": [
    {
      "url": "https://w2.gold-usergeneratedcontent.net/1796551202/48/f417...webp",
      "headers": { "user-agent": "Mozilla/5.0 ..." },
      "ext": "webp"
    }
  ],
  "savedAt": 1796551202000
}
```

| 字段 | 类型 | 说明 |
|---|---|---|
| `version` | Int | 清单格式版本，当前 `1`。**读到不认识的版本就当没有清单**，回网络 |
| `site` | String | `SiteKey`（`hitomi` / `htmanga` / `picacg`…） |
| `galleryId` | String | 站点自己的作品 id；picacg 是 24 位十六进制，所以必须是字符串 |
| `title` | String | 展示了用的标题（离线时详情页/阅读器标题栏用它） |
| `chapterId` | String? | **v1 可选**：多话源这一话的 id（picacg `"1".."n"`）；单话源 null。老文件没有它时按目录名前缀兜底 |
| `pages[].url` | String | 页地址；**可能过期**（htmanga 的 `verify` 当天有效），本地文件在就不会用到 |
| `pages[].headers` | Map | 请求头（hitomi 的 `Referer` 就靠它） |
| `pages[].ext` | String? | 不带点；空则按 URL 后缀推，再不行 `jpg` |
| `savedAt` | Long | 写入时间（毫秒），排查用，逻辑上不依赖 |

规则：

- 文件名固定 `%08d.<ext>`（`perFilename`），扩展名规则见上；一本里扩展名可以不同（htmanga 实测 webp/jpg 混排）。
- 写入时机：任务开始拿到页表时写一次；运行中重拉页表（gg.js 轮换、签名过期）也重写一次。
- 体积：一页约 150–250 字节，300 页约 60 KB，可以忽略。
- 读法：iOS 以后按同一份 schema 解析；`version` 不认识就当没有。
- `chapterId` 是后加的可选字段（v1 不变）：老文件没有它时，阅读器按目录名前缀（`01-`、`02-`…）匹配；
  两者都对不上就**回网络**，不允许退回「反正只有一个话目录」——那是串页。
- 多话源整本「有哪几话」由各话目录里 `pages.json` 的 `chapterId` + 目录名还原，不需要额外索引；
  Android 侧 `ChapterStore` 已按 `(site, gid, chapter)` 实现，iOS 等 M2/M4 接同一份规则。

**多话源打 CBZ 的选择（已实现）**：**每话一个包**，落在各自话目录里（文件名沿用
`<gid>.cbz`，有话目录隔离不会覆盖）。整本打一个包要把各话目录并进 `SpiderDen` 的
fileIndex，改动比收益大，等 M4 真需要再说。

## 5. 断点、进度与恢复

三层状态要分清：

| 层 | 载体 | 谁维护 | 重启后 |
|---|---|---|---|
| 页级（这页下没下） | 磁盘文件存在性 | 落盘器 | ✅ 天然幂等 |
| 任务级（这单在哪） | `DOWNLOADS.STATE` | `DownloadManager` | 结算成 `STATE_NONE`，用户再点开始 |
| 显示级（几/几） | `finished/total`（`@Ignore`） | runner | 重新扫目录算 |

多源 runner 必须自己实现「扫目录算进度」：给定 `dirname` 和页数，数 `00000001..N` 里存在的文件。E 站是靠 `SpiderDen.fileIndex` + `SPIDER_INFO`（`spider/SpiderInfo.kt`），多源没有 spider info，只能扫目录——一本几百页扫一次是可接受的（列表页用缓存的 `finished`，别每次重组都扫）。

---

## 6. 数据层改动

| 表 | 现状 | 本批是否改 | 成本 |
|---|---|---|---|
| `DOWNLOADS` | 主键 `(SITE, GID)`，外键→`GALLERIES`，含 `DIRNAME`/`LABEL`/`STATE` | hitomi/htmanga **不改**；picacg 若要先做章节明细才加列 | 0 / 一条 `ALTER TABLE ADD COLUMN`（v27） |
| `GALLERIES` | 主键 `(SITE, GID)` | **要写最小行**（外键要求） | 0，hitomi 那行已经写好，抬成公共 helper 给 htmanga/picacg 用 |
| `DOWNLOAD_DIRNAME` | `(SITE, GID)` | 不改 | 0 |
| `PROGRESS` | 外键→`GALLERIES` | 不改（同 `GALLERIES` 那条） | 0 |
| WebDAV 同步 | `SyncEntity` 只有 `GALLERY`/`FAVORITE`/`PROGRESS`/`HISTORY`（`core/sync/SyncEngine.kt:21-24`） | **`DOWNLOADS` 不进同步** | 0（只会多几条最小的 `GALLERIES` 行，已认） |

**版本号**：hitomi + htmanga 这批**不占**。picacg 章节明细真要落库时才占 `v27`（现在版本 26，`core/data/.../database/Database.kt:40`）。谁要动 `EhDatabase.version` 先打招呼，别两个分支同时改。

---

## 7. UI 改动

| 位置 | 现状 | 要做什么 |
|---|---|---|
| hitomi 详情 | 「下載」点了弹「这一批还没接下载」（`ui/screen/hitomi/HitomiDetailScreen.kt:226`） | 接通，走统一入口 |
| htmanga 详情 | **没有下载按钮**，只有「开始阅读」（`ui/screen/htmanga/HtmangaDetailScreen.kt:133`） | 加按钮 |
| picacg 详情 | 同样只有「开始阅读」（`ui/screen/picacg/PicacgDetailScreen.kt:183`） | 加按钮，默认下全部章节；要不要长按选章节看拍板 |
| 下载页 | 卡片已按 `(site,gid)` 取状态（`ui/main/DownloadCard.kt:90,111`） | 加站点角标；picacg 进度文案「x/y 话」 |
| 多选/批量/导出 | 现成 | 自动生效 |

### 7.0 多话本的章节信息（下载页）

多话本（picacg 这类）下载完，卡片上除了总页数还要能看出「几話」：完成态文案是
`「2 話 · 6P」`，点这段文字弹章节表，每话一行「序号. 章节名 — N 頁」加总数。

数据全来自下载目录本身（`download/source/DownloadChapters.kt`）：

- 读 `<书名>/<话目录>/pages.json`，**不联网**，飞行模式照样显示，下载页没有新增任何加载/失败态；
- 章节名取清单里的 `title`，为空或老清单没写就用目录名；
- 根目录自己有清单 = 单话源（hitomi/绅漫），`DownloadChapters.read()` 直接返回 null，
  卡片保持原来的「6P」，不多一行；
- 缺清单的话目录不算话（和阅读器查找规则一致：宁可不显示，也不拿别的话凑数）。

章节表的每一行都能点：**直接进那一话的第 1 页**。章节 id（清单里的 `chapterId`）原样交给阅读器，
定位复用 `ChapterStore.find(chapter)`，不在这里做「第几项 = 第几话」的换算
（`ui/ChapterReaderArgs.kt` 的 `readerArgsForChapter`，单测 `ChapterReaderArgsTest` 钉住
「点第 2 话 → `chapter="2"`」）；没有章节 id 的老目录行不可点，多选态下也不响应。

单测 `DownloadChaptersTest` 5 条（多话解析、标题兜底目录名、缺清单返回 null、单话源不触发、目录不存在）。

**跨话自动衔接（阅读器设置「读完自动进入下一话」，默认关）**：打开后停在末屏 2.1 秒自动切到
下一话第 1 页，期间任意触摸取消；最后一话停住；单话源无感。边界仍走 `lastPagerIndex`
（双页按屏，3 页开 coverAlone 的末屏是屏 1），判定抽成 `shouldAutoAdvanceChapter`，
`ReaderPagerBoundaryTest` 里 5 条钉住（关着不跳、双页按屏、单页按页、最后一话不跳、条漫不参与）。
切话会重建整个阅读器，话名提示通过 `ReaderChapterHint.pending` 交接给新实例。

**下一话预加载**：停在末屏（「下一話」浮层出现）时，后台把**下一话第一屏**解好放进
进程级的 `PagePrefetchCache`（`gallery/PagePrefetchCache.kt`），切过去时新 loader 的
`request(0)` 直接命中、跳过磁盘读和解码。

- 只预取第一屏（单页 1 张、双页不封面独占 2 张），不预取整话；
- 只对**本地已下载的多话本**做，在线本不预取（抢带宽、不一定更快）；
- 取消：碰一下屏幕（`NextChapterPrefetchGate.onTouch`）、翻走、退出阅读器都会停，
  没被取走的图在取消时 `discardScope` 释放，不占内存；
- 设备实测（构造两话本）：切话后 `PagerItem page 1 Queued → Ready` 从 **323ms 降到 71ms**，
  日志 `page 1 hit next-chapter prefetch`；单测 `NextChapterPrefetchTest` 7 条钉住
  「末屏 + 本地 + 有下一话才预取 / 在线不预取 / 已预取不重复 / 碰屏取消 / 翻页恢复 /
  第一屏取哪几页」。

### 7.2 手工构造多话本夹具（QA / 回归用）

想验章节信息、章节表跳话、跨话自动衔接、RTL 竖条方向，需要一本「多话、已下载完成」的书。
线上下真本要账号，所以用构造目录 + 三行 DB 记录（5560 上就是这套）。

**目录**（`download/` 下，文件夹名随便取，可以带中文；`gid-title` 只是 runner 的惯例）：

```
download/429990078598931958-测试多话本/
  01-第一话/ 00000001.jpg 00000002.jpg 00000003.jpg pages.json
  02-第二话/ 00000001.jpg 00000002.jpg 00000003.jpg pages.json
```

**`pages.json`（每话一份，原样照抄）**

```json
{"version": 1, "site": "picacg", "galleryId": "5f7a1b2c3d4e5f6a7b8c9d0e", "title": "测试多话本 第一话", "chapterId": "1", "pages": [{"url": "https://example.invalid/1/1.jpg", "headers": {}, "ext": "jpg"}, {"url": "https://example.invalid/1/2.jpg", "headers": {}, "ext": "jpg"}, {"url": "https://example.invalid/1/3.jpg", "headers": {}, "ext": "jpg"}], "savedAt": 0}
```

字段规则（`DownloadManifests.parse` 的真实行为，踩过的坑都在这里）：

| 字段 | 规则 |
|---|---|
| `site` | **必须 `picacg`**。写 `hitomi` 会按 hitomi 去联网取页表，报 `Not found .../galleries/<gid>.js`，卡片也不会显示「N 話」 |
| `galleryId` | 完整 24 位十六进制，和 `GID_TEXT` 一致 |
| `chapterId` | **必须是字符串** `"1"`。写成数字 `1` 会让整份清单解析失败（`parse` 只记一条 WARN），卡片静默退回「6P」 |
| `title` | 章节名；为空或老清单没写就用目录名 |
| `pages` | 必填数组；**空数组仍算一话**（0 頁） |
| `url` | **可以是空串**（下载页只用页数，不解析地址）；阅读器缺页才回网络 |
| `ext` | 可省，但要**和落盘文件真实后缀一致**（`jpg`/`webp`）——写成 `webp` 而文件是 `.jpg`，页表读得到、图全红 |
| `version` | 缺省按 1；写了别的版本整份清单当不认识 |

**DB 三行**（`am force-stop` 之后再写，别开着库改）

```sql
-- 画廊元数据：PAGES 填总页数，卡片右侧的「6P」取它
INSERT OR REPLACE INTO GALLERIES (GID,TOKEN,TITLE,CATEGORY,RATING,PAGES,FAVORITE_SLOT,SITE,LOCAL_FAVORITED,GID_TEXT)
VALUES (429990078598931958,'','测试多话本',0,0.0,6,0,'picacg',0,'5f7a1b2c3d4e5f6a7b8c9d0e');

-- 下载记录：STATE 必须 3（FINISH），否则卡片不走完成态、也不显示章节
INSERT OR REPLACE INTO DOWNLOADS (GID,STATE,LEGACY,TIME,LABEL,SITE,GID_TEXT)
VALUES (429990078598931958,3,0,1765000000000,NULL,'picacg','5f7a1b2c3d4e5f6a7b8c9d0e');

-- 目录映射：只写目录名本身，不带 download/ 父路径；缺这行 = 文件在、页面当没下载
INSERT OR REPLACE INTO DOWNLOAD_DIRNAME (SITE,GID,DIRNAME)
VALUES ('picacg',429990078598931958,'429990078598931958-测试多话本');
```

- `GID` 是 24 位 hex **前 15 位当十六进制**转成的十进制：`5f7a1b2c3d4e5f6` → `429990078598931958`
- 想挂在「默认」标签下要 `LABEL='默认'` 且 `DOWNLOAD_LABELS` 里已有该行（有外键）；省事就直接 `NULL`
- `GID_TEXT` 写完整 24 hex；缺了会退回 60 bit 前缀，本地查找仍能对上但不建议

**验什么**：下载页卡片「2 話 · 6P」→ 点开「章節 · 2 話 · 共 6 頁 / 1. … 3 頁 / 2. … 3 頁」→
点第 2 行直接进阅读器 `1/3`（第二话第一页）；双页 + coverAlone 时末屏出「下一話」。

### 7.1 下载页「库里有行、页面却是空的」

下载页的列表不是直接读库，而是 `DownloadManager.downloadInfoList`（启动时 `loadDownloadInfo` 查一次，
之后在内存里增删）再过一层 `DownloadsFilterState`：

```kotlin
mode.take(info, label) && (state == -1 || info.state == state) && 标题/日文名/标签包含 keyword
```

所以「空页」只可能是**全被过滤掉**，不是库没读到。两个坑都跟 `Settings.recentDownloadLabel` 有关：

1. **没设置过是 null**。而 `CUSTOM`/`ARTIST` 模式下 null 的语义是「**没有标签** / 没有画师」那个桶
   （`DownloadsFilterMode.CUSTOM.take = label == "" || info.label == label`），不是「全部」。
   迁移过来的下载都带默认标签「默认」，于是一条都不匹配 → 首帧就是空页，重启也一样。
   抽屉里第二行文案写着「默认」，实际筛的是 label 为 NULL 的行，很容易看岔。
2. **标签被删/换库/清数据**之后，`recent_download_label` 还指着一个库里已经没有的名字，
   CUSTOM 模式下同样把整页锁死。

修法（`ui/screen/DownloadsScreen.kt` + `download/DownloadFilterLabel.kt`）：

- 首帧 `initialDownloadLabel(saved) = saved ?: ""`——没设置过就落「全部」；
- 进页后用 `sanitizeDownloadLabel(label, 可选值)` 校正，标签已不存在也回「全部」并写回设置；
  可选值按当前模式取（CUSTOM 比标签名、ARTIST 比画师名，用错一组会误清用户的过滤条件），
  标签/画师表还没读到或 label 为 null（用户主动点的未分类桶）时**不动**。

单测 `DownloadFilterLabelTest` 5 条钉住；设备复现方法见下（不带 GID_TEXT 的那台机子）：

```bash
# 造一个「有下载、页却空」的库：下载行带标签，但 recent_download_label 从没写过（null）
sqlite3 eh.db "INSERT INTO DOWNLOAD_LABELS VALUES ('默认',0,1); UPDATE DOWNLOADS SET LABEL='默认';"
# 然后删掉 DataStore 里的 recent_download_label 键（或换一台从没进过下载页的设备）
```

---

## 8. 风险清单

| 风险 | 影响 | 对策 |
|---|---|---|
| **盘占用** | 下载目录是持久的，一本 300 页 webp 可能 300–800MB | 下载页显示占用；设置里「清理已完成」；下载前提示剩余空间 |
| **并发/限速** | 现在全局一个任务串行 + 每页 `downloadDelay` 1000ms（`Settings.kt:175`），多源共用 | 保持串行；如要分源限速再加设置，别一开始就搞线程池 |
| **htmanga 签名过期** | 跨天续传 403/404 | 任务开始时重拉 detail；URL 绝不落库 |
| **hitomi 域名轮换 / Referer** | 图 404 | 复用现有「刷新 gg.js 再试」逻辑 |
| **picacg 401/1005/1029** | 下载中途整批失败 | 开任务前 restore，401 重登一次，1029 提示校准 |
| **`sQueenMap` 只按 gid** | 两站同 gid 共用 queen，状态互相踩 | 非 E 站不进 `SpiderQueen`；要共用就先改 key 为 `site:gid` |
| **CBZ 导出校验** | 非 E 站导出的 CBZ 被判失败 | 按源放宽 `classify`，补一条测试 |
| **章节任务粒度** | 下载页被 12 张卡淹没 | 一本一任务（见 §3.3） |
| **iOS 不一致** | 目录格式定错了，iOS 下载后安卓读不到 | 目录/命名/CBZ 这套格式先写进文档再实现，iOS 照抄；本批 iOS 不做下载 |

---

## 9. 工作量拆分与顺序

| 阶段 | 内容 | 估时 | 建议 owner |
|---|---|---|---|
| **M1 公共层** | `SourceDownloader` 注册表 + 通用落盘器（part/rename/CBZ 复用）+ `GALLERIES` 最小行 helper + `DownloadManager` 按站点分发（E 站零回归）+ 下载页角标与扫目录算进度 | 3 人日 | 书虫（下载与阅读器同一块） |
| **M2 hitomi** | 整本下载、断点、阅读器优先本地、离线 detail.json、详情按钮 | 2 人日 | 书虫 |
| **M3 htmanga** | 同上 + 签名重试与跨天续传 | 2 人日 | 书虫 |
| **M4 picacg** | 章节任务、进度文案、鉴权、与 `PicacgImages` 的目录对齐 | 3 人日 | 渔夫（章节模型是他的） |
| **M5 收尾** | 导出校验、批量/多选回归、清理入口、nhentai 是否收编、文档 | 1 人日 | 书虫 |

依赖：M2/M3 依赖 M1；M4 依赖 M1 且和渔夫的 `chapters` 契约同步。E 站回归必须每阶段跑一次（下载、暂停、续传、导出）。

---

## 10. 待拍板

1. **picacg 粒度**：一本一任务（我建议）还是一话一任务？
2. **picacg 目录**：`<dirname>/<章节序>-<标题>/` + 阅读器映射（我建议），还是直接复用 `<comicId>-<chapter>`？
3. **CBZ 开关**：`save_as_cbz` 全局生效（我建议），还是只有 E 站？
4. **离线详情**：要不要把 detail JSON 落到下载目录（多占几百 KB/本，换离线可用）？
5. **nhentai 收编**：本批把 JSON 索引那套迁进 `DOWNLOADS`，还是留在 M5？
6. **谁做 picacg**：章节模型在渔夫手上，要不要按上面的 owner 分？

---

## 11. 验收方式（每源都要跑）

- 断网重开能读（文件都在本地，不联网）
- 杀掉进程 → 重进 → 断点续传（已下的页不重下）
- htmanga：跨天续传（改系统时间或等一天），签名过期后自动重拉
- 导出：下载页多选 → 导出 CBZ → 目标目录文件 SHA 与源一致
- 下载页：状态、进度、暂停/继续/删除（删文件与保留文件两种）
- 盘占用：设置里显示与实际 `du` 对得上
- 回归：E 站下载全链路（单本、批量、暂停续传、导出）行为不变

---

## 12. 下载页多选态与抽屉徽标的日志判据（2026-12-08，`feat/picacg-download`）

质检在设备上找不到多选态，结论是**网格视图那条路根本没接线**：`GalleryInfoGridItem`
的长按写的是 `navToDetail`，所以长按只会进详情；列表视图那条路其实通着，
但两套布局只通一套 = 用户看起来就是「没有多选」。批量导出、批量删除、批量暂停全指望它。

修法是把选择状态从十来处 lambdas 里抽成一个不可变状态机：

```kotlin
data class DownloadSelectionState(val selected: Set<Long> = emptySet()) {
    val active; val count
    fun contains(gid); fun select(gid); fun toggle(gid); fun selectAll(gids); fun exit(); fun retain(gids)
}
```

- 选中项只存 gid，要 `DownloadInfo` 时从当前列表取（`selectedInfos()`）：
  切换标签后 `retain(当前列表)` 会把看不见的选中项摘掉，否则批量删除会删到用户看不见的书；
- **两套布局共用同一份状态**：网格长按进选择态、选择态里点击切换、缩略图点击也切换
  （以前点缩略图一律进详情，选择态下「点了没反应」又是一个死入口）；
- 顶栏 `title` 换成「已选 N」，右侧固定放 全选 / 退出 / 导出（不看 FAB 展开列的脸色）；
- FAB 在选择态下换成批量操作：全选、开始、暂停、删除、导出、移动标签（原有逻辑保留，只是接到新状态机）。

单测 `DownloadSelectionStateTest` 9 条：长按幂等、再点取消、取消到空自动退出、全选只选看得见的、
空列表全选等于没选、退出清空、切过滤丢掉看不见的、全都还在时不动、长按→点→撤回整轮。

### 抽屉徽标的日志判据

「N 下载中」那一两秒经常抓不到截图（下载太快），所以徽标每次重算都打一行，
判据只看日志，不再抢截图：

```
DRAWER-BADGE: site=picacg text=1 下载中 active=1 total=3
DRAWER-BADGE: site=picacg text=3 active=0 total=3       # 下完回到总数
DRAWER-BADGE: site=picacg text=null active=0 total=0    # 全删掉：徽标不显示
DRAWER-BADGE: site=eh text=null active=- total=- reason=未初始化
```

```bash
adb logcat -s DRAWER-BADGE
```

---

## 13. 打开下载页时的页数对账（2026-12-08，`feat/picacg-download`）

书虫的异常路径审计发现：**下载目录被外部删掉之后，下载页卡片还写「6P」**，点进去是空的。
详情页有刷新触发点，列表页没有。

`download/source/DownloadPageReconcile.kt`：

- 进入下载页时对每条非 E 站记录跑一次（`LaunchedEffect(isInitialized)`，可重入，**不每帧扫**）；
- 盘上几话几页从 `ChapterStore(dir).chapters()` 一次扫出来，hitomi/htmanga（清单在书名目录根）
  和 picacg（每话子目录）共用同一套；
- 判断用抽出来的纯函数 `pageTotalAction(剩几话, 盘上几页, 记录几页, 是否在下载)`：
  `Keep / WriteBack / DropRecord / SkipRunning`；任务在跑时一律不碰（否则进度条分母会跳）；
- 一话不剩 → 撤掉整条记录（留一条指向空目录的下载比「没下过」更像坏了）；
- 全部在 IO 上；E 站不走这里（它的页数语义是 SpiderQueen 那套）。

日志：

```
DownloadReconcile: reconcile picacg:26843545600 dirname=0000…-测试本 chapters=0 diskPages=0 dbPages=6 action=DropRecord
DownloadReconcile: reconciled 1 本（页数写回或撤记录）
```

```bash
adb logcat -s DownloadReconcile
```

这条规则原来是 picacg 私有的（`PicacgPageTotalAction`），现在挪到 `download/source/PageTotalAction.kt`，
picacg 的 `syncPageTotal` 和这里共用一份，单测 `PageTotalActionTest` 7 条。

---

## 14. 两处「功能成立但看不见」的修复（2026-12-08，`feat/picacg-download`）

### 一、`resetOversizedSimpleTags` 的日志为什么不见了

质检三次实验里功能成立（2MB 脏行确实被清成 NULL），但 `resetOversizedSimpleTags: 清掉 N 行…`
在 logcat 和 `files/logs/*.log` 里都没有。原因不是没执行，是**日志通道没装好就打了**：

- `com.ehviewer.core.util.logcat(...)` 是 logcat 库的包装，`LogcatLogger.loggers` 为空时**静默丢弃**；
- 而 `LogcatLogger.loggers += AndroidLogcatLogger(...)` 是在 `EhApplication.onCreate` 的另一个
  `launchIO` 块里装的，启动清理跑在并行的 IO 协程里，谁先谁后不确定——这次是清理先跑。

现在的写法：

```kotlin
val cleared = runCatching { db.galleryDao().clearOversizedSimpleTags(maxBytes) }...
AppLog.i("EhDB", "resetOversizedSimpleTags: 扫了 ${elapsedMs}ms，命中 $cleared 行（阈值 … 字节），已清成 NULL")
logcat("EhDB") { "resetOversizedSimpleTags: hit=$cleared elapsed=${elapsedMs}ms limit=$maxBytes" }
```

- **不管清了几行都打**（`cleared = 0` 也打，那正是「扫过了、没有脏行」的证据）；
- 带**耗时**和**命中行数**；
- 走 `AppLog`（自带文件落盘 + `Log.i`，不依赖 LogcatLogger 是否装好），两路都写。

### 二、多选长按进不去：封面那个内层 `Card` 把长按吃掉了

`DownloadCard` 的结构是「外层 `CrystalCard(onClick, onLongClick)` + 里面一个封面 `Card(onClick = onThumbClick)`」。
**内层 Card 是第二个可点击区域**，长按落在封面上时被它消费，外层 `onLongClick` 永远收不到——
而封面是卡片上最大的一块，所以「长按卡片进多选」在列表视图里基本进不去。
选择态里内层 Card 还**没有** onClick，点封面是一块死区。

现在封面用 `Modifier.combinedClickable(onClick = onThumbClick, onLongClick = onLongClick)`：
点封面照旧进详情（选择态里是切换选中），长按交给外层进多选。

同时给多选态加了可观测性，判据只看日志：

```
DownloadSelection: select gid=1234567 how=longPress mode=list count=0->1 active=true
DownloadSelection: state count=1 active=true
DownloadSelection: toggle gid=1234567 how=tap mode=grid count=1->0 active=false
DownloadSelection: exit reason=searchBarExpand count=2
```

`exit reason=` 覆盖每个退出点（`drawerTopBarExport / searchBarExpand / topBarExit / topBarExport /
fabExpandChanged / fabStart / fabStop / fabDelete / fabExport / fabMoveLabel / listEmpty`）：

- 日志里只有 `select … count=0->1`、没有后面的 `exit`/`state 0` → 手势到了、状态也在，界面问题；
- 完全没有 `select` → 手势根本没到 Compose（`input` 注入的问题）；
- `select` 之后紧跟 `exit reason=…` → 谁清掉的，一眼能看出来。

```bash
adb logcat -s DownloadSelection
```

---

## 15. 多话本的暂停/继续与部分完成（2026-12-08，`feat/picacg-download`）

### 一、问题：分母被「剔除已下完的话」带跑了

计划层为了「整本重复点不重下一遍」，会把**已经整话下完的话**从计划里剔除。
于是续传时计划只剩剩下那几话，而 runner 的进度分母用的是 `plan.totalPages`——
两话各 12 页的书，下完第 1 话暂停再继续，进度会从 **18/24 变成 6/12**；全部下完再点一次，
计划为空、总页数 0，直接按「没有页」**失败**结算。

### 二、修法：计划带「整本口径」，页号分「计划内 / 显示用」

`DownloadPlan` 多了两个字段（core，iOS 共用，默认值保持旧行为）：

```kotlin
val bookTotalPages: Int = 0   // 整本页数（含不在 chapters 里、已经下完的话）；0 = 各话之和
val bookDonePages: Int = 0    // chapters 之外、盘上已经下完的页数（续传起点）
val totalPages: Int get() = if (bookTotalPages > 0) bookTotalPages else chapters.sumOf { it.pages.size }
val planPages: Int get() = chapters.sumOf { it.pages.size }
```

- `PicacgDownloader.plan` 在**整本下载**时填这两个值（单话请求不填，分母就该是那一话）；
- runner 里**待下页用计划内页号**（`pendingPages(plan.planPages, …)`、`ChapterLayout.locate(plan, planIndex)`），
  **显示页号加偏移**（`bookDonePages + planIndex`）——混用就是「定位不到页」或「进度乱跳」；
- 断点账统一走 core 的纯函数 `resumeProgress(planPages, donePages, bookTotal, existing)`：
  完成数 = 已下完的话 + 计划内已有页（去重、夹在 [0, total]），待下 = 计划内缺的页。

### 三、暂停的状态：重启后是「已暂停」不是「未启动」

`EhDB.settleTransientState()` 在重建 `DownloadInfo` 时把 `STATE_WAIT`/`STATE_DOWNLOAD` 落回 `STATE_NONE`
（进程被杀不可能继续下，这个方向是对的），但卡片原来对 `STATE_NONE` 一律显示「未启动」，
用户会以为这本书从来没下过。现在：

```kotlin
DownloadInfo.STATE_NONE -> if (info.finished > 0 && info.finished < info.pages) {
    stringResource(R.string.download_state_paused)   // 已暂停
} else {
    stringResource(R.string.download_state_none)     // 未启动
}
```

新文案 `download_state_paused`（base `Paused` / zh-rCN `已暂停`）。

### 四、设备验法（内测假数据，两话各 12 页）

```
1. 整本下载 → 下到第 2 话中途暂停：
   卡片「已暂停 · 18/24」；下载页 18/24；详情页第 1 话「已下载 12/12 页」、第 2 话「6/12 页」
2. 杀进程冷启动：
   卡片仍是「已暂停」（不是「下载中」、也不是「未启动」）
3. 继续：
   第 1 话不重下（目录 mtime 不变），第 2 话从 7/12 接上，分母仍是 24
4. 只下第 2 话、故意让它失败 → 重试：
   第 1 话文件数不变，第 2 话重新拉页表后补下
```

目录口径：

```bash
adb shell run-as moe.tarsin.ehviewer.pro.debug ls files/download/picacg/<目录>/
# 01-…: 00000001..00000012 = 12 个；02-…: 暂停时有 6 个，继续后 12 个
```

### 五、单测

- core `ResumeProgressTest` 9 条：第一次下整本、整话下完续传（分母仍 24）、半话中断
  （18/24、只补 6..11）、整本已下完（24/24 不是 0）、页数变多（38 页重算）、源没给整本页数、
  盘上页号越界/重复、脏账超出整本、单话源行为不变；
- `PicacgDownloaderTest` 两条断言跟着改成整本口径：跳过第 1 话时 `totalPages=24`、
  `planPages=12`、`bookDonePages=12`；全下完时 `totalPages=24`、计划为空。

### 六、已知限制

- 「已暂停」是**推导**出来的（`STATE_NONE` + 有进度），没有真的加 `STATE_PAUSED`：
  以后要区分「暂停」和「用户手动停止」得加状态位。
- 已下完的话不进计划，所以它们的页不会被重新校验（文件被外部删了要等 `syncPageTotal` 或
  详情页对账才会发现）；继续下载时只保证计划内的话完整。
- 断点账里的字节数只统计本次计划内的已有页（已下完的话大小不计），速度显示会偏低。

---

## 16. 质检踩出的三个批量下载 bug（2026-12-08，`feat/picacg-download`）

### 一、FAB「开始/暂停」对非 E 站完全无效

下载页 FAB 的批量开始/暂停原来调的是：

```kotlin
DownloadService.startRangeDownload(gidList)        // LongArray
DownloadManager.stopRangeDownload(gidList)
// 而这两个重载内部：gidList.mapNotNull { getDownloadInfo(SiteKey.EH, it) }
```

**gid 不带站点**：哔咔的 gid 拿去 E 站查是 null，`mapNotNull` 滤成空表——点下去什么都不发生，
只在 logcat 留一句 `Background started FGS: act=start_range`。续传入口早就按站点逐本修过，FAB 这两处漏了。

现在：批量操作传 `List<DownloadInfo>`（`selectedInfos()`，删除/导出本来就用它）。
跨进程要传参，服务里用**字符串句柄** `site:gid`：

```kotlin
fun rangeKeyOf(site: String, gid: Long) = "$site:$gid"
fun parseRangeKey(key: String): Pair<String, Long>?   // 用 lastIndexOf(':')，坏键跳过
```

- `DownloadService.startRangeDownload(infoList)` 发 `KEY_RANGE_KEYS`；
- 服务端优先按 keys 解析（`DownloadManager.startRangeDownloadByKeys`），没有才退回过老的 `gid_list`；
- 老的 `LongArray` 重载保留但标 `@deprecated`，只给 E 站的历史调用点用。

### 二、`finished` 不落库，「已暂停」永远走不到

`DOWNLOADS` 表**没有 finished 列**，它只活在内存（`DownloadInfo.finished`）。杀进程重启后重新组装，
`finished` 恒为 0——盘上明明 18/24 页，卡片显示 **Idle**（`finished > 0 && finished < pages` 不成立）。

不加列（要动 schema），改成**启动/打开下载页时按目录重算**，走已有对账：

```kotlin
data class BookScan(chapters: Int, manifestPages: Int, existingPages: Int)
fun reconcilePlan(scan, dbPages, running): ReconcilePlan   // totalPages / finishedPages(-1=别动) / 页数动作
```

- `existingPages` 是**逐文件**数出来的（`ChapterStore.completePages`），不是信清单；
- 任务在跑时 `finishedPages = -1`，别和 runner 抢进度；
- 写回走 `DownloadManager.setDownloadedPages`（只改内存 + `notifyFlow`，不写库）。

### 三、对账启动必崩：遍历里删元素

外部删掉下载目录后，对账走 `DropRecord` → `DownloadManager.deleteDownload` 会从
`downloadInfoList` 里移除条目；原来直接遍历那个活集合 → `ConcurrentModificationException`，
**每启动崩一次、删掉一条孤儿才前进**。

现在统一走 `forEachSnapshot(items) { … }`（先 `toList()` 再遍历），单测里直接构造
「遍历时删当前集合」来钉这条。

### 四、单测

- `RangeKeysTest` 4 条：站点跟着 gid 走、两站同 gid 不覆盖、重复条目去重、坏键跳过不影响整批；
- `PageReconcileTest` 7 条：半话中断算出 18/24、整本下完、目录被删撤记录、任务在跑不碰进度、
  清单与库不一致写回、脏账夹住、**遍历中删元素不崩**。

### 五、设备复验要点

```bash
# 1) 多选态 → 开始：应真的开始下（哔咔/hitomi 都试一次），不再只有 act=start_range 一行
adb logcat -s DownloadService
# 2) 下到一半杀进程重启：卡片「已暂停」+ x/24（不是 Idle / 0/24）
# 3) 外部 rm -rf 一个下载目录后冷启动：不崩，卡片消失
adb logcat -s DownloadReconcile AndroidRuntime
```

---

## 17. 下载页计数与列表对不上（2026-12-09，`feat/picacg-download`）

### 一、症状与根因

侧边栏写「全部 [101]」，列表里 109 本，差的 8 本**没有标签**。

计数原来走数据库聚合：

```sql
SELECT LABEL, COUNT(*) FROM DOWNLOADS LEFT JOIN DOWNLOAD_LABELS USING(LABEL) GROUP BY LABEL
```

列表却是内存里的 `DownloadManager.downloadInfoList`（含无标签）。**两套数据源**，
无标签的行在聚合结果里落不到任何桶上，于是只要库里有无标签的下载，两个数就会漂——
以后加字段/改查询还会再漂一次。

### 二、修法：计数只有一份口径，从列表本身算

`ui/screen/DownloadCounts.kt`（纯函数，单测锁住）：

```kotlin
data class DownloadCounts(val total: Int, val byLabel: Map<String?, Int>)

fun downloadCounts(infos: List<DownloadInfo>): DownloadCounts          // 不套筛选
fun downloadCounts(infos, filter: DownloadsFilterState): DownloadCounts // 套标签/画师/状态/关键词
fun artistCounts(infos): Map<String?, Int>
```

不变量（写进单测）：

- `total == infos.size`，**含无标签**；
- `byLabel.values.sum() == total`，无标签的挂在 `null` 键上（界面的「默认」桶）；
- 搜索/筛选后的计数用同一个 `filter.take`，不再各写一份 `count {}`。

侧边栏三处（`全部 [N]`、`默认 [N]`、每个标签 `[N]`）现在都读这份计数：

```kotlin
val labelCounts by remember { derivedStateOf { downloadCounts(DownloadManager.downloadInfoList.toList()) } }
val totalCount = labelCounts.total
```

画师维度同理（`artistCounts`）：没有画师的书挂 `null`（「未知画师」桶）；
一本书有几个画师就各算一次，所以**画师维度的各项之和可以大于总条数**——这是维度本身的
性质，不是 bug，别拿它去和「全部」比。

抽屉徽标本来就数 `downloadInfoList` 里该站点的条数（不看标签），口径一致；
补了一条测试钉住「按站点数 == 该站在列表里的条数」。

### 三、单测

`DownloadCountsTest` 7 条：有/无标签混合（各桶之和 = 全部）、全无标签、全有标签时没有 null 桶、
空列表、搜索后只数看得见的、按标签筛选、一本多画师各算一次；
`DownloadDrawerBadgeTest` +1：无标签的记录也计入站点总数。

### 四、设备复验（seed 混合数据）

```bash
# 灌「有标签 + 无标签」混合：比如 6 本带「标签A」、3 本无标签
# 侧边栏应满足：全部 [9] = 默认 [3] + 标签A [6]，且「全部」数字 == 列表实际条数
# 搜索一个只命中无标签那几本的关键词：计数与列表条数一致
```

---

## 18. 「已暂停」的两条展示修复（2026-12-09，`feat/picacg-download`）

数据是对的（盘上 18/24 页），展示层没跟上。质检在 5554 上看到两个现象：

### 一、首进 Idle，退出再进才变 Paused

`DownloadPageReconcile` 在 `LaunchedEffect` 里跑，`setDownloadedPages` 改的是
`mAllInfoMap` 里的那个 `DownloadInfo` 对象；而卡片只在 `updatedDownloadInfo(info) { pages }`
上订阅了 `pages`——**`finished` 变了没人听**，首帧画完就停住，退出再进（重新拿对象）才变。

两处修：

1. 卡片单独订阅 `finished`：

```kotlin
val finishedNow = DownloadManager.updatedDownloadInfo(info) { finished }
```

2. 下载页**等对账跑完再收起 loading**（上限 400ms，别把白屏拖长）：

```kotlin
var reconciled by rememberSaveable { mutableStateOf(false) }
LaunchedEffect(isInitialized) { …run…; reconciled = true }
// 列表 remember 里：while (!reconciled && waited < 400) delay(16)
```

这样第一眼看到的就是对账后的状态，而不是先「未启动」再跳一下。

### 二、文案缺进度

`STATE_NONE` 分支原来只给「已暂停」一个字符串。判据抽成纯函数：

```kotlin
data class PausedProgress(val finished: Int, val pages: Int)   // ui/main/PausedProgress.kt
fun downloadPausedProgress(state: Int, finished: Int, pages: Int): PausedProgress?
```

- `STATE_NONE` + `0 < finished` + `pages > 0` → 「已暂停 · 18/24」；
- 一页没下 → 未启动；
- **满页但没结算**（杀在最后一页之后）→ 「已暂停 · 24/24」——确实停下来了，写 24/24 比「未启动」诚实；
- 页数未知（`pages = 0`）→ 不硬拼分数，回到「未启动」。

`DownloadCardStatusTest` 5 条钉住这几种（含 `STATE_DOWNLOAD` / `FINISH` / `FAILED` 不走这条）。

### 三、顺带：服务端补一条明确的告警

上一轮「点开始没反应」的真因是 extra 读写方法不配对，`Bundle` 只打一条 W 就返回 null。
现在 `handleIntent` 在**两个 extra 都拿不到**时打：

```
W DownloadService: start_range without keys/gidList, ignored（检查写入端的 putXxxExtra 是否配对）
```

### 四、设备判据

冷启动进下载页，第一眼（不退出重进）应显示：

```
已暂停 · 18/24
```

日志：`adb logcat -s DownloadReconcile DownloadService` 能看到
`reconcile … dbFinished=0 action=Keep`，随后卡片就该更新。
