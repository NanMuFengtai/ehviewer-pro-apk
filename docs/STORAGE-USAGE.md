# 存储占用：分项统计与清理

设置 → 存储。代码 `app/.../util/StorageUsage.kt`（统计与清理）+ `app/.../ui/settings/StorageScreen.kt`（界面）。

## 一、分项与来源

| 项 | 目录 | 能清 | 清了会怎样 |
|---|---|---|---|
| 封面缩略图缓存 | `cache/thumb`（Coil DiskCache，上限 80MB） | ✅ | 下次滚动时封面重新下载 |
| 阅读器图片缓存 | `cache/image_cache`（E 站 SpiderDen）、`cache/hitomi`、`cache/htmanga`、`cache/picacg` | ✅ | 打开画廊时重新从源加载 |
| 已下载图片 | `download/<书名>/…` 里非 `.cbz` 的文件 | ✅ 二次确认 | 删的是书本身，可重新下载 |
| CBZ 归档 | `download/` 下所有 `.cbz` / `.zip` | ✅ 二次确认 | 归档没了，原图还在 |
| 数据库 | `databases/`（整个目录） | ❌ | — |
| 同步日志 | `files/sync/`（`<deviceId>.ops.jsonl` + `.state.json`） | ❌ | — |
| 日志 | `files/logs/` + `files/crash/` | ✅ | 只影响排查问题，不动同步历史 |
| 临时文件 | `cache/` 里除缩略图和阅读器缓存之外的部分（导出、更新包、解析缓存） | ✅ | 需要时重建 |
| 其他 | `files/` 里剩下的（`tag-translations` 等） | ❌ | — |

**为什么同步日志不给清**：`ops.jsonl` 里可能有还没推到远端的 op，删了那部分同步历史就回不来。界面上直接写「不可清理」，不给按钮——按了也没用，不如明说。

**为什么下载要二次确认**：删的是书，不是缓存。原图和归档分开两个按钮，各自只删自己那一类文件；因为一本书的目录里既可能放原图也可能放 `.cbz`，删目录会把另一类一起带走，所以清理实现是删到**文件级**，再清空目录。

## 二、口径：各项之和 = 顶部总数

总量 = `filesDir + cacheDir + databases + download` 四处文件的真实字节数。各分项从总量里分，剩下的进「其他」，所以**各项加起来一定等于顶部那个数**，不会出现「分项比总数还大」。

`sizeOf` 只累加 `isFile` 的 `length()`，不含目录自身占的块。

## 三、设备实测与 `du` 对照（shubook / 5560，2026-12-09）

界面读数：

```
194.3 MiB · 986 files
Thumbnail cache      4.7 MiB
Reader image cache   165.1 MiB
Downloaded images    17.7 MiB
CBZ archives         339.4 KiB
Database             176.0 KiB
Sync log             0 B
Logs                 4.9 MiB
Temporary files      0 B
```

`du -sb`：

```
177,909,946  /data/data/<pkg>/cache
  6,564,181  /data/data/<pkg>/files
    208,952  /data/data/<pkg>/databases
 18,982,297  /sdcard/Android/data/<pkg>/files/download
```

合计 **203,665,376 B = 194.2 MiB**，界面 **194.3 MiB**，差 0.05%。

分项差在哪（都在容忍范围内）：

- **Database 176.0 KiB vs du 204 KiB**：第一版只量 `eh.db` + `-wal` + `-shm`，漏了目录里可能存在的 journal 和目录项；已改成统计整个 `databases/` 目录。
- **Thumbnail 4.7 vs 4.4 MiB**：两次读数的时刻不同（阅读器还在跑，缓存会涨）。
- **Temporary files 0 B**：`cache` 下除 `thumb` 之外的目录都进了「阅读器图片缓存」（按源分目录，未知源的新目录也归这里），所以临时文件只剩 `cache` 根下的散文件，实际几乎没有。

## 四、单测（`StorageUsageTest`，11 条）

全部在临时目录上跑，不碰设备：

| 用例 | 覆盖 |
|---|---|
| `measuresEachKind` | 每一类落对位置，逐文件累加 |
| `entriesSumToTotalOfBothRoots` | 各项之和 = 四个根目录文件的字节总和 |
| `cleanThumbnailsOnly` | 清缩略图不动临时文件和下载，且保留 `thumb` 目录 |
| `cleanImagesKeepsArchives` | 清原图不删 `.cbz`（同一书目录里） |
| `cleanArchivesKeepsImages` | 反过来也不删原图 |
| `cleanReaderCacheOnly` | 清阅读器缓存不动缩略图和临时文件 |
| `cleanTempKeepsThumbnails` | 清临时文件跳过 `thumb` 和阅读器缓存 |
| `cleanAppLogKeepsSyncLog` | 清日志不动同步日志 |
| `inCleanableKindsAreNoOp` | 数据库/同步日志/其他调 clean 返回 0，文件不动 |
| `downloadOnSafIsAbsent` | 下载在 SAF 上时两项直接不出现，不是显示 0 |
| `missingDirectoriesAreZero` | 目录不存在时不抛、不出现负数 |

## 五、已知限制

- **下载目录在 SAF 上时统计不到**：`Settings.downloadScheme` 非空说明用户把下载放到了 `content://`，界面顶部会多一行说明，下载两项不出现在列表里。
- **阅读器缓存按「cache 下除 thumb/temp/update 之外的目录」归类**：新加一个内容源时不用改代码，但如果某个源在 `cache` 下写了非图片的东西，会被算进这一项。
- **清理下载后数据库记录还在**：文件删了，`DOWNLOADS` 表的记录要等下次启动的对账收掉。这是有意的——清理只碰文件，不在这里动库。
