# 五源合并的只读聚合层（2026-12-11）

用户 12-11 白天定下的方向：抽屉只留「源切换 + 收藏 / 历史 / 下载」，五个源的下载、历史、收藏
各合并成一张列表，条目上标源。这一层先给**读**：写入（收藏双写、下载队列）由码匠接。

红线：**只读聚合，不改表结构、不做迁移**。所有源读它原来那份存储，老数据一个字节不动。

## 一、统一历史 `com.hippo.ehviewer.history.UnifiedHistory`

```kotlin
suspend fun recent(offset: Int, limit: Int, sources: Set<String>? = null): List<UnifiedHistoryEntry>
suspend fun count(sources: Set<String>? = null): Int
```

| 源 | 存哪 | 怎么读 |
|---|---|---|
| E 站 | Room `HISTORY (SITE, GID, TIME)` | `EH_HISTORY_SQL`：`HISTORY + GALLERIES + PROGRESS` 一次 JOIN（`EhDB.unifiedHistoryRows`） |
| nhentai | `files/nhentai/history.json` | 直接读文件（不走 `NhentaiHistory` 单例：它没 `load()` 过就是空的） |
| 禁漫 | `files/jm/history.json` | 同上 |
| 哔咔 | `files/picacg/history.json` | 同上 |

**字段口径**（UI 最容易踩的三条）：

1. `galleryId` 是**原样 id 文本**。E 站 / nhentai / 禁漫是数字串；哔咔是 24 位 ObjectId 原文
   —— 它的 `GID` 只存前 15 位（`PicacgId.toLongGid`），拿 `gid` 反推不回完整 id，回详情必须用它。
2. `page` 是**已读到第几页（0 基）**，没有进度记录就是 0；`total` 未知是 0。UI 别把 0 当「第一页」。
3. E 站 `coverUrl` 是 null：`GALLERIES.THUMB` 存的是图片 key 不是完整 URL，给出来会被当成 URL 用。

**排序与分页**：

- `updatedAt` 倒序；时间相同时用 `key`（`source:galleryId`）兜底，保证顺序稳定——
  不稳定排序在合并列表上一定会出现「第二页重复第一条」。
- 同一个 `key` 多次出现时留 `updatedAt` 最新的那条（nhentai 打开详情和翻页各写一次是常态）。
- `recent(offset, limit)` 内部每个源先取 `offset + limit` 条再合并（单源上限 `MAX_PER_SOURCE = 500`），
  所以跨源翻页不会丢条目。
- `sources` 传的是 `SiteKey` 字符串集合（`eh` / `nhentai` / `jm` / `picacg`），null 表示全部。
  集合里有不存在的源不算错，只是少几条。

**失败隔离**：一个源读失败（文件坏了、JSON 不合法）只少那几条，整张列表照常返回。
这条单独写了用例钉住——合并页是主入口，不能因为一个源的历史文件写坏就白屏。

## 二、统一下载 `com.hippo.ehviewer.download.UnifiedDownloads`

```kotlin
suspend fun all(sources: Set<String>? = null): List<UnifiedDownloadEntry>
suspend fun count(sources: Set<String>? = null): Int
```

| 源 | 清单 | 说明 |
|---|---|---|
| E 站 / hitomi / htmanga / 哔咔 | Room `DOWNLOADS` + `DOWNLOAD_DIRNAME`（共用 `DownloadManager`） | 目录由 `DownloadDirs` 查库，页数与大小扫盘 |
| nhentai | `files/nhentai/downloads.json` + `files/nhentai/downloads/<id>/` | 已完成按清单总页算，未完成扫盘 |
| 禁漫 | **没有** | 现在的「下载」只是 `JmDownloader` 往阅读器缓存预热，没记录、没断点、没导出 |

**`downloadedPages` 与 `onDiskSizeBytes` 是扫盘现值，不是库里的数字。** `DOWNLOADS` 没有 `finished`
列（重启后恒为 0），读库会一直显示「未启动」；页数按 `%08d.ext` 的文件名数（`perFilename` 的格式），
`pages.json` / `.nomedia` / 临时文件都不算。目录不存在时页数 0、大小 -1。

`state` 复用 `DownloadInfo.STATE_*`（0 未启动 / 1 等待 / 2 下载中 / 3 完成 / 4 失败），
nhentai 的 `completed` 映射成 `STATE_FINISH`。

**禁漫为什么是空的**：拿缓存目录凑数会把「看过几页」冒充成「下载过」。等禁漫接入
`SourceDownloadRunner`（和 hitomi / 哔咔同一套）再补实现，`JmDownloadSource` 那里留了说明。

## 三、新增的一个小东西

`Sites.indexOf(String)`：`Sites.keyOf(Int)` 的反向，站点标识 → 源序号。合并页条目靠它回原源。
两边 `else` 都落到 E 站，别各写一套。

## 四、测试

`app/src/test/.../history/UnifiedHistoryTest.kt`（9 条）与 `.../download/UnifiedDownloadsTest.kt`（6 条）：

- **合并规则**：排序、去重留最新、`sources` 过滤、分页稳定（时间全相同时三页拼起来不重不漏）、
  offset 越界、limit 0、空输入、一个源抛异常不影响其它源。
- **真实存储**：三家 JSON 写到 `TemporaryFolder` 再按生产解析器读回；E 站用 `27.json` 的真实 DDL
  在临时 SQLite 里建 `GALLERIES / HISTORY / PROGRESS / DOWNLOADS / DOWNLOAD_DIRNAME`，
  用**生产同一条 `EH_HISTORY_SQL`** 查、用生产同一个映射函数转；nhentai 用真清单文件 + 真目录。
- **扫盘**：页文件识别（`00000001.webp` 算、`pages.json`/`.nomedia`/`notapage.png` 不算）、
  目录大小累加、目录不存在返回 -1、子目录（多话源）递归。

**没覆盖到的一层**：`EhDB.unifiedHistoryRows` 里那段游标搬运依赖 Android（Room），hostTest 跑不起来。
搬运代码不含业务判断，会错的地方是 SQL 和映射，两者都验了；连接层由设备/仪器侧覆盖。
