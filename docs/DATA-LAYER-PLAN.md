# 数据层改造方案（第三批：WebDAV 同步 / 收藏互转 / 下载导出）

> 分支 `docs/data-layer`，基于 `origin/main` @ `2c70cc0`，写于 2026-12-06。
> 本文只出方案，不含实现。所有「现状」都是读代码实测的，带文件行号；所有「方案」都按可落地写，不给空话。
> 背景见 [MULTI-SITE-PLAN.md](MULTI-SITE-PLAN.md) §2.3、[NHENTAI.md](NHENTAI.md)、[HITOMI.md](HITOMI.md)。

---

## 0. 结论先行

1. **卡脖子的只有一件事**：`GALLERIES` 主键只有 `GID`，没有站点列。E 站、nhentai、hitomi 的 id 都是纯数字，进同一张表必然撞号。不先做 `(SITE, GID)` 复合主键，收藏/历史/下载/进度在三个站之间会互相串，后面所有功能都是空中楼阁。占 Room `version 24`。
2. **WebDAV 抄 PicaComic 能一天跑通，但会丢数据**。PicaComic 的做法是整包快照 + 时间戳文件名，两台设备各改各的，最后谁上传谁覆盖。要做成按设备追加的 op log + 墓碑 + 确定性合并，合并算法写成纯函数（无 IO），才可单测、才能给 iOS 复用同一份 wire format。
3. **「本地收藏 vs 网络收藏」现在用一个字段双义编码**（`favoriteSlot`：`-1`=本地、`0..9`=网络夹、`-2`=没有），这是历史的债。收藏互转必须先把它拆成「本地看表、网络看槽位」，单独迁移 `24→25`。
4. **下载导出已经有一半了**：单本 CBZ 导出、ComicInfo.xml、写后 SHA-256 校验、staging 目录都是现成的，缺的是批量、断点、失败清单、进度与取消。
5. **版本号排队**：同一时刻只许一个人在动 `EhDatabase` 的 `version` 和 `migration`。本方案占 `24`（站点列）和 `25`（收藏字段拆义），别人要加表先攒着，否则两个分支必然在 `Database.kt` 冲突。

---

## 1. 现状（实测）

### 1.1 库里的表

`EhDatabase` v23（`core/data/.../database/Database.kt:38`），实体清单：

| 表 | 主键 | 外键 | 说明 |
|---|---|---|---|
| `GALLERIES` | `GID` | 无 | 画廊元数据总表，标题/缩略图/页数/标签/收藏槽位都在这里 |
| `GALLERIES_FTS` | — | — | FTS4，`content='GALLERIES'`，索引 `TITLE`/`TITLE_JPN`/`SIMPLE_TAGS` |
| `HISTORY` | `GID` | → `GALLERIES(GID)` | 只有 `GID` + `TIME` |
| `LOCAL_FAVORITES` | `GID` | → `GALLERIES(GID)` | 只有 `GID` + `TIME` |
| `PROGRESS` | `GID` | → `GALLERIES(GID)` CASCADE | 只有 `GID` + `PAGE` |
| `DOWNLOADS` | `GID` | → `GALLERIES(GID)`、→ `DOWNLOAD_LABELS(LABEL)` SET NULL | 状态机 + 标签 + 时间 |
| `DOWNLOAD_DIRNAME` | `GID` | 无 | `GID` → 磁盘目录名 |
| `DOWNLOAD_ARTISTS` | `(GID, ARTIST)` | → `DOWNLOADS(GID)` CASCADE | |
| `DOWNLOAD_LABELS` | `_id` | 无 | `LABEL` 唯一索引 |
| `FILTER` | `_id` | 无 | 屏蔽规则 |
| `QUICK_SEARCH` | `_id` | 无 | |
| `suggestions`（`SearchDatabase` v2） | — | — | 搜索建议，独立库 |

**没有站点列，一处都没有**（`grep "SITE"` 在 `core/data` 里零命中，`app` 里命中的全是 `EhUrl.SITE_E/SITE_EX` 和胶囊动画常量）。nhentai 当初就不进库——`docs/NHENTAI.md:59`、`:300` 明说「id 和 E 站 gid 都是纯数字，混表要改主键 + 迁移」，于是历史走 `filesDir/nhentai/history.json`，下载走自己的 `NhentaiDownloads`。这个临时方案现在到期了。

### 1.2 会话与账号

- 身份 cookie 存在系统 `CookieManager`（WebView 的），`core/data/.../network/EhCookieStore.kt`，键是 `ipb_member_id` / `ipb_pass_hash` / `igneous`。
- 登录态用 `Settings.hasSignedIn`（`app/.../Settings.kt:151`）从 cookie 反推。
- **没有任何密钥库相关代码**：没有 `EncryptedSharedPreferences`，没有 `MasterKey`，没有 Keychain 封装。WebDAV 密码要从零做。
- 依赖现状：`androidx.work` 已在 `app`（2.11.2），`ktor-client-core` 已在 `core/data`，`okio` 全项目可用，`androidx.security-crypto` **没有引入**（且该库已被官方标弃用，不建议引）。

### 1.3 收藏其实是三种状态

`favoriteSlot`（`core/model/GalleryInfo.kt:130-131`）：

```
NOT_FAVORITED  = -2   // 什么都没收藏
LOCAL_FAVORITED = -1  // 只在本地表 LOCAL_FAVORITES 里
0..9                  // E 站网络收藏夹（10 个）
```

写逻辑在 `ui/CommonOperations.kt:180`（`modifyFavorites`）和 `:211`（`doModifyFavorites`）：

- 未登录 → 只能本地收藏；
- 已登录 → 弹窗里给「本地收藏」+ 10 个网络夹 + 「取消收藏」；
- 网络夹操作走 `EhEngine.modifyFavorites(gid, token, slot, note)`（`client/EhEngine.kt:487`），**必须带 per-gallery 的 `token`**；
- 单条加收藏内置 1 秒间隔（`EhEngine.addFavorites`，为了绕 E 站按收藏时间排序的重复 bug，issue #1190）。

**已知缺陷**：同一个字段既表示「在不在本地」又表示「在哪个网络夹」。所以「本地也收了、网络夹 3 也收了」这种状态存不下——`doModifyFavorites` 里 `LOCAL_FAVORITED` 分支只在 `favoriteSlot == NOT_FAVORITED` 时才把槽位改成 -1，否则槽位保持不变，于是「本地有」这个事实只能靠 `LOCAL_FAVORITES` 表存在性（`GalleryDao` 里 `containLocalFavorites`）。语义不统一，跨表一致性没有约束。§3.6 处理它。

### 1.4 下载与归档

- 下载根目录：`Settings.downloadScheme/Authority/Path/Query/Fragment` 拼出来的 SAF URI（`download/DownloadManager.kt:896`），默认 `AppConfig.defaultDownloadDir` = `<externalFilesDir>/download`（`util/AppConfig.kt:62`）。
- 每本一个目录：`<downloadRoot>/<gid>-<sanitized title>/`，目录名存 `DOWNLOAD_DIRNAME` 表（`spider/SpiderDen.kt:611` `downloadDirname()`，从 `EhDB.getDownloadDirname(gid)` 取，没有就生成 `"$gid-$title"`）。
- 目录里：散图 `00000001.jpg`、`.ehviewer`（`SpiderInfo` 快照）、`ComicInfo.xml`。
- 归档：下载完成后可自动压成 `<gid>.cbz`（`SpiderDen.kt:84` `archiveName`），压完删散图（`postArchive`）。
- **导出已经能用**：详情页右上「导出」→ SAF 建文件（`application/vnd.comicbook+zip`）→ `SpiderDen.exportAsCbz(file)`（`ui/screen/GalleryDetailScreen.kt:286` → `SpiderDen.kt:487`）。里面已经是「staging 写 `.part` → 读回算 SHA-256 → 校验一致再拷到目标」，`cbzSidecar(".pending")` 标记半成品，启动清 staging。质量不错，直接复用。
- 任务模型：**单队列**。`DownloadManager` 一个 `mCurrentTask` + `DownloadService` 前台服务，`allInfoList` 里排 `STATE_WAIT`。状态机 `INVALID/NONE/WAIT/DOWNLOAD/FINISH/FAILED`；`legacy = total - finished` 只是失败**页数**，不知道是哪几页。
- 下载量表有 `LABEL`、`TIME`、有 `ARCHIVING` 这种运行时态（`archiving` 是 `@Ignore`，不进库）。
- nhentai 下载是独立实现（`nhentai/NhentaiDownloads.kt`），不进 `SpiderDen`，也不进 `DOWNLOADS` 表。

### 1.5 已有的备份/导入

`ui/settings/AdvancedScreen.kt:95` 的「导出数据库 / 导入数据库」：

- `EhDB.exportDB(file)`（`EhDB.kt:289`）：`PRAGMA wal_checkpoint(FULL)` + `VACUUM` 后整库文件复制出去；
- `EhDB.importDB(file)`（`EhDB.kt:298`）：把文件写进临时库，用 `roomDb<EhDatabase>(tmp)` 打开（只注册了 `Schema17to18`），然后**按表显式合并**：`galleryDao().insertOrIgnore`、`progressDao().insertOrIgnore`、下载标签、目录名。

这是现成的「粗粒度快照 + 合并」通道，WebDAV 的「首同步/灾后恢复」可以直接借它，但注意它是**整文件级**，两台设备同时用会互相盖，不能当日常同步用。

### 1.6 iOS 侧是另一套数据层

`shared/` 不依赖 `core/data`（`shared/build.gradle.kts` 只有 `core.common` / `core.i18n`），历史走 `store/HistoryStore.kt`（NSUserDefaults 里的 JSON，最多 200 条，注释直接写「不同步服务器」），设置走 `store/Prefs.kt`，账号走 `ios/store/Account`（`eh.cookie` / `nh.token` / `jm.cookie` 明文字符串）。

**这条事实决定了 WebDAV 的形态**：如果只做 Room 版本，iOS 永远同步不了；要让两端通，wire format 必须是与 Room 无关的 JSONL，Android 侧做 Room ↔ 记录 的映射，iOS 侧做 NSUserDefaults/JSON ↔ 记录 的映射。所以 §2 里 `SyncEngine` 设计成纯函数 + 可注入存储，不 import 任何 Room 类型。

---

## 2. WebDAV 同步

### 2.1 同步哪些数据

| 实体 | 表来源 | 默认 | 说明 |
|---|---|---|---|
| `favorite` | `LOCAL_FAVORITES` | **开**（不可关） | 核心。两个设备之间对不上收藏，这个功能就没意义 |
| `gallery` | `GALLERIES` | **开**（随依赖项） | 收藏/历史引用到的画廊元数据，必须一起同步，否则另一台只有 gid 没标题 |
| `history` | `HISTORY` | 开（可关，默认保留最近 500 条） | 不留全量，避免越同步越大 |
| `progress` | `PROGRESS` | 开 | 阅读进度，跨设备续读 |
| `download` | `DOWNLOADS` + `DOWNLOAD_DIRNAME` | **关**（可开） | 只同步「清单 + 目录名」，**不同步文件本体**。UI 上必须写清楚，否则用户以为图也过去了 |
| `setting` | DataStore 白名单 | **关**（可开，逐项勾选） | 只允许阅读器/外观/语言这类无副作用项 |

设置**永不同步**的黑名单：下载目录 URI（`download*` 那五个键）、代理、cookie/账号、缓存大小、`has_signed_in`、上次备份时间这类设备本地的。

### 2.2 远端布局

```
<用户填的 basePath>/ehviewer-pro/
├── meta/
│   ├── state.json                  # {schemaVersion, devices:[{id,name,lastSeq,lastSyncAt}]}
│   └── schema.json                 # 可读的字段说明，出问题手工排查用
├── devices/
│   ├── <deviceId>/
│   │   ├── favorite.jsonl          # 只追加自己写的
│   │   ├── gallery.jsonl
│   │   ├── history.jsonl
│   │   ├── progress.jsonl
│   │   └── download.jsonl
│   └── <deviceId2>/...
└── snapshots/                      # M3 才做，压缩用
    └── <entity>.jsonl
```

**为什么按设备分文件**：WebDAV 没有 compare-and-swap，两台设备同写一个文件必然互相截断。按设备分文件后，每个文件只有一个写者，冲突面从「跨设备」降到「同设备并发」——而同一台设备我们自己能串行化（一个 Mutex + 单飞队列）。这是整个方案里最关键的一个决定。

`deviceId`：首次启动生成 UUID v4 存 DataStore（`sync.device_id`），不参与任何上报，只是文件名。

### 2.3 记录格式

一行一条 JSON（JSONL，方便追加和断点续读）：

```json
{"v":1,"seq":1042,"dev":"8f3c...","ts":1764979200000,"e":"favorite","k":"eh:1234567","op":"set","d":{"slot":-2,"time":1764979200000}}
```

| 字段 | 含义 |
|---|---|
| `v` | wire format 版本，现在是 1 |
| `seq` | 单调递增序号，见 §2.4 |
| `dev` | 设备 id |
| `ts` | 记录时间（毫秒），**只用于展示和兜底**，不参与主排序 |
| `e` | 实体：`gallery` / `favorite` / `history` / `progress` / `download` / `setting` |
| `k` | 主键串：`<site>:<gid>`，`setting` 是 `<key>` |
| `op` | `set` / `del` |
| `d` | 载荷（`del` 时可为空） |

`k` 里的 `site` 就是 `SITE` 列的值（`eh` / `nhentai` / `hitomi` / `jm`），**没有站点列这个方案根本没法做**——这也是 §5 必须先做的原因。

### 2.4 增量与冲突：别用墙钟

墙钟不可信（用户改时间、时区、NTP 漂移）。规则：

1. 每次本地写一条 op，`seq = localMaxKnownSeq + 1`；`localMaxKnownSeq = max(见过所有设备的 seq)`。
2. 合并同 key 的多条 op：先比 `seq`，大者胜；`seq` 相等（不同设备撞号）再比 `dev` 字典序，大者胜。**这个规则是确定性的，两台设备各自算，结果一致**，不需要协调。
3. `ts` 只用来：UI 显示「上次同步时间」、墓碑过期判断。

这就是 HLC 的简化版，够用，且实现不到 30 行。

**墓碑**：`op: "del"` 就是墓碑。保留期 90 天；清理条件：所有设备的 `lastSyncAt` 都大于 `墓碑时间 + 30 天`（说明大家都见过了）。清理动作是把 `snapshots/` 重写一遍并丢掉过期墓碑，**不能只删 device log 里的一行**（append-only 文件不能改中间）。

**同 key 同设备的回去重**：正常不会出现（同设备串行），但网络重试可能重发同一条。合并算法按 `(seq, dev)` 去重，天然幂等——所以「重试 3 次」不会写坏数据。

### 2.4.1 冲突提示怎么收口（A+C，2026-12-06 修订）

合并是幂等的：同一个 slot 只要日志里还躺着两台设备的不同值，`SyncMerge` 每次同步都会报同一个冲突。所以用户处理完必须记一笔「收口」，否则提示永远关不掉。

**记什么**：`slot -> 收口 seq`，存 DataStore `webdav_resolved_conflicts`（JSON）。下次同步 `pending` 只滤掉 `resolved[slot] == winner.seq` 的那些；seq 变了就是新分歧，重新出现。

**收口 seq 必须是「处理动作结束后这个 slot 的赢家 seq」**，不是用户点处理时看到的那个：

| 动作 | 做了什么 | 收口 seq |
|---|---|---|
| 保留本地（本地是赢家） | 把本地值打成 `maxSeq + 1` 的新 op 推上去 | **新 op 的 seq** |
| 保留本地（远端是赢家） | 同上，本地值覆盖远端 | **新 op 的 seq** |
| 保留远端 | 把远端值写回本地库，不追加 op | 当前赢家 seq |

前两行记旧 seq 就是 bug：`keepLocal` 一推新 op，下次合并的赢家从 N 变成 N+1，`resolved[slot] != winner.seq` 成立，冲突原样再来一遍。2026-12-06 修的就是这个（`SyncConflictAction.apply` 把「处理 + 记收口」绑成一个调用，`markResolved` 不给默认值，逼调用点显式想一次）。

**A+C 而不是 B**：B 是「把解决记录写进对方的设备日志」，能真正消歧，但破坏「每台设备只写自己的文件」这条底线——两个写者必然互相截断，不要。

**记录的清理**：`prune` 只保留当前冲突集里还存在的 slot，防止同步过多少本就有多少条记录。slot 从冲突里消失了，记录也没意义了。

**收口记录要跟着「本机自己写下的赢家」走**（2026-12-07 补）：`reanchor` 在每次算 `pending` 之前，把已经记过、且当前赢家是**本机**的 slot 对齐到那个赢家的 seq。理由：这种分歧的赢家是本机，说明用户早处理过了，只是之后本机又写了一版（seq 从 N 到 N+1）。远端赢了则一个字都不动——那是真的新分歧，必须提示。

**界面上的两个坑（同一天修）**：

1. 处理完一条后 `reloadSummary()` 会重新读 `webdav_conflicts`，而存储里还是处理前那份——行会立刻被读回来。处理完必须把剩下的列表写回存储，顺带把摘要里的「N 个冲突待处理」改成剩余条数，否则出现「列表空了、摘要还写着 1 个」。
2. 同一台设备对同一 slot 写过多次（历史上被重推过）时，`SyncMerge` 原本给每条落败 op 都记一条冲突，设备上出现过「17 个冲突」其实只有一本书。现在按 `(slot, 失败方设备)` 去重，一台设备对同一本只算一次分歧。

### 2.4.2 处理冲突的体感：只写本地，推送留给下一次同步

用户点「保留本地/保留远端」时，**不要**顺带把本机日志整份推一遍。WebDAV 没有 append，一次推送就是一个 GET + 一个 PUT；设备上日志到 2.4 MB 时实测 30–50 秒，设置页只有一个按钮，用户只会觉得点了没反应。

做法：

1. 处理动作只写本地——保留远端写库，保留本地往本机 `ops.jsonl` 追一条新 op；
2. 同时把 `webdav_own_log_dirty` 置真；
3. 下一次同步读这个标记，`SyncOptions.forcePushOwnLog = true`，**先整份推本机日志、再拉取合并**，成功后清标记。

**为什么语义不变**：引擎本来就把「推」排在「拉」前面。新 op 在合并之前一定已经落到远端，所以那次合并看到的赢家就是它，收口 seq 对得上。差别只是这条 op 从「点的时候上传」变成「下次同步开头上传」。

**失败也不丢**：op 已经写进本地日志，标记还立着，下次同步照推；`forcePushOwnLog` 幂等（整份覆盖），重试几次没副作用。

**界面**：处理期间整列不可点（连点两条会让第一条的收口 seq 被第二条覆盖），行标题变成「`gallery|eh:900002` · 正在处理…」，摘要写「正在把选择写进本机日志」。处理本身是本地写，几十毫秒，所以留 700 ms 最短展示时间，否则闪一下用户什么都看不见。失败时退出繁忙态并 Toast 原因，列表不动。

**边界**：处理完不点同步，这条 op 就只在本机；本机看到的已经是处理后的结果，不影响使用。换设备/重装前先同步一次即可。

**设备实测（5558，18090 端口）**：点处理时远端文件字节数一个没变（2445063 → 2445063），本地日志 859 → 860 行；下一次同步后远端变成 2445294（+231，就是那条 op 的 `set`），冲突区消失、摘要显示「已处理 1 条」。

### 2.4.3 远端本机日志缺失时的补传（2026-12-07）

**问题**：同步第一步只在「本地有变更」时才 PUT。服务端被清空、换了一台、或者有人手动删了 `devices/<id>/ops.jsonl` 之后，只要本机库没有新变化，同步就永远是「推 0、拉 0」——这台设备的整段同步历史在服务器上等于被抹掉，新设备再也拿不到。

**做法**：每次同步开头用 `PROPFIND depth=0` 探一下自己那份文件（`WebDavClient.stat`，不用 HEAD：nginx 和部分网盘对 HEAD 的实现不一致）。满足任一条件就整份 PUT：

- 本地有新 op（原逻辑）；
- `webdav_own_log_dirty` 立着（冲突处理追加过 op，见 §2.4.2）；
- **远端文件不存在，或大小为 0**（新增）。

本地日志为空时推一个空文件也没关系：它表达的是「这台设备存在，而且没有未同步的改动」，别的设备就不会把「文件不存在」当成「这台设备从来没存在过」。

**恢复路径**：每台设备只在下次同步时补传**自己**那份日志（绝不会去写别人的文件，见 §2.2）。所以服务端被清空之后的完整恢复 = **每台设备各同步一次**，谁先同步谁先回来。

**已知限制**：某台设备的文件被清掉、而那台设备再也不同步（卸载、换机、模拟器删了）时，它那份变更在服务器上就永久没了。已经合并到其他设备的数据还留在各自本地库里（不会掉），但**新装的设备**只能从其他设备后续写入的 op 里看到这部分内容。这条写进 §2.2 的取舍里也算合理——为了「每台设备只写自己的文件」这条底线，跨设备的兜底做不了。

### 2.5 合并算法写成纯函数

```kotlin
// core/data/src/commonMain/kotlin/com/ehviewer/core/sync/SyncEngine.kt
data class Op(val v: Int, val seq: Long, val dev: String, val ts: Long, val e: String, val k: String, val op: String, val d: JsonObject?)
data class MergePlan(
    val toApply: List<Op>,       // 远端有、本地该更新/删除
    val toPush: List<Op>,        // 本地有、远端该看到
    val conflicts: List<Conflict>, // 双方都改过且结果被覆盖的（给用户看）
)
object SyncEngine {
    fun merge(local: Map<String, List<Op>>, remote: Map<String, List<Op>>): MergePlan
}
```

要求：纯函数、无 IO、无 `Clock`、无 `Json` 单例。这样才能像 `sort::tests` 那样一把梭单测（§7）。

### 2.6 WebDAV 协议实现

新包 `core/data/src/commonMain/kotlin/com/ehviewer/core/cloud/`，**别放进 `core/source/`**，那里是渔夫的地盘：

| 文件 | 职责 |
|---|---|
| `WebDavClient.kt` | 接口 + 实现；注入 `HttpClient` + base URL + 凭据提供者 |
| `DavXml.kt` | PROPFIND `multistatus` 解析 |
| `SyncCodec.kt` | 记录 ↔ JSONL 编解码 |
| `SyncEngine.kt` | §2.5 纯函数 |
| `SyncRepository.kt` | 串起 IO：读本地 → 拉远端 → merge → 写回 → 推远端 |
| `CredentialVault.kt` | `expect`/`actual` 凭据存储 |

请求细节：

| 动作 | 方法 | 要点 |
|---|---|---|
| 探活 | `PROPFIND` Depth: 0 | 401/403 直接判失败，**不重试**（密码错重试只会触发服务器封 IP） |
| 列举 | `PROPFIND` Depth: 1 | 解析 `d:response` → href / getcontentlength / getlastmodified / getetag / resourcetype |
| 建目录 | `MKCOL` | 逐级建；父目录不存在返回 409，按路径段从浅到深建 |
| 上传 | `PUT` | `Content-Type: application/octet-stream`；本方案所有文件都是「整文件重写」，不做 Range |
| 下载 | `GET` | 支持 `Range`，但小文件一次拉完即可 |
| 删除 | `DELETE` | 只用于清理过期墓碑和临时文件 |
| 移动 | `MOVE` | **不用**。群晖、部分坚果云配置不支持 MOVE；直接 PUT 覆盖 |

XML 解析：项目没有 XML 库。两个选择——加 `nl.adaptivity:xmlutil`（KMP，稳），或手写轻量解析（`<d:response>` 块切分 + 正则取 href/getcontentlength）。**推荐加 xmlutil**，理由是 WebDAV 服务端的 namespace 前缀五花八门（`d:` / `D:` / `lp1:` / 无前缀），正则挨个踩坑不划算。这条要码匠批准加依赖。

上传成功判定：PUT 返回 2xx 之后，**必须 GET 回来算 SHA-256 比对**。理由：部分服务端（尤其开了 WebDAV 的网盘）会静默截断大文件。这是 PicaComic 没做的，我们掉过一次坑就别再掉。

### 2.7 调度、重试、限流

- 手动：设置页「立即同步」。
- 自动：`WorkManager` 周期任务 `ehviewer-sync`，约束 `NetworkType.CONNECTED`，周期 6h（可配 15min~24h），加 `ExistingPeriodicWorkPolicy.KEEP` 防重复。
- 触发式：收藏/历史/进度有变化时 `debounce 30s` 后 enqueue 一次性任务（`ExistingWorkPolicy.REPLACE`），避免刚收藏完就杀进程丢同步。
- 单飞：全局 `Mutex` + 「有任务在跑就只记一个待跑标记」，跑完再补一轮（借 PicaComic `_isOperating`/`_haveWaitingTask` 的思路，但用协程实现）。
- 重试：网络异常/5xx 指数退避 1s/2s/4s/8s，最多 4 次；`429` 读 `Retry-After`；`401/403` 立即失败、弹设置页；`507 Insufficient Storage` 单独文案。
- 限流：对 WebDAV 全局限并发 1（服务器多半限速）。别和下载队列抢网络——同步任务用 `Dispatchers.IO` 但 lib 内部串行。
- 超时：连接 10s，请求 60s（`state.json` 和 JSONL 都小，60s 足够）。

### 2.8 凭据存哪

**结论：密码不进 DataStore、不进数据库、不进日志、不进崩溃上报。**

- 非敏感项（URL、用户名、basePath、开关、周期）→ 现有 `Settings` / DataStore。
- 密码 → `expect object CredentialVault { suspend fun put(id: String, secret: String); suspend fun get(id: String): String?; suspend fun delete(id: String) }`
  - Android `actual`：`AndroidKeyStore` 里生成 AES-256-GCM 密钥（`setUserAuthenticationRequired(false)`、`setRandomizedEncryptionRequired(true)`），密文 + IV base64 后存 DataStore 一个私有 pref。不引 `androidx.security-crypto`（已弃用，且它自己也就是这套封装）。
  - iOS `actual`：`SecItemAdd`/`SecItemCopyMatching`，`kSecClassGenericPassword`，`kSecAttrAccessibleAfterFirstUnlock`。
- UI 只显示「已保存 / 未保存」，密码框永不回填明文；保存后只提供「更换 / 清除」。
- URL 里如果带 `user:pass@host`，保存时**拆分**并清掉 userinfo，避免明文进 pref 和日志。

### 2.9 日志压缩与清理（已实现，2026-12-07）

**现状**：每台设备一个 `devices/<deviceId>/ops.jsonl`，只追加不删。设备上实测已经 2.4 MB / 860 条 op，而且每多一本收藏、每翻一次进度都会再长。整份文件每次同步都要 GET 一遍（`forcePushOwnLog` 时还要 PUT + 校验 GET），体积直接决定同步耗时。

**三条硬约束（先写死，方案里不允许破）**

1. 只动**自己**的文件。写别人的设备文件就等于两台设备同时写一个文件，WebDAV 没有 CAS，必然互相截断——这是 §2.2 的根，不能为了省空间破掉。
2. 压缩不能改变**任何 slot 的赢家**。赢家由 `(seq, dev)` 排序决定，所以每个 slot 只要保住「本文件里 seq 最大的那条」，胜负就不变。
3. 墓碑清理仍走 `purgeTombstones` 的「过期 + 大家都见过」双条件，压缩**不**加速删墓碑。

**规则：压实（compaction），不是快照**

对**本机**日志做一次纯函数压实：

```kotlin
data class CompactLimits(
    val recentKeep: Int = 200,        // 按全局 seq 保留最近 N 条，留作诊断/回溯
    val perSlotKeep: Int = 1,         // 每个 slot 保留 seq 最大的几条（1 就够定胜负）
    val minTotal: Int = 200,          // 压完不能比这个更少，否则跳过（防抖动）
    val triggerOps: Int = 2000,       // 超过这么多条才考虑压实
    val triggerBytes: Long = 4L * 1024 * 1024,
    val minIntervalMs: Long = 7 * 24 * 3600 * 1000,  // 距上次压实至少 7 天
)
fun compact(ops: List<SyncOp>, now: Long, limits: CompactLimits): List<SyncOp>
```

顺序：① 按 `slot` 分组，每组留 seq 最大的 `perSlotKeep` 条（墓碑同规则）；② 再并上「全局 seq 最近 `recentKeep` 条」；③ 两者取并集后按 seq 排序；④ 结果条数 < `minTotal` 就直接返回原列表（不动）。

**为什么这样安全**：合并只看每个 slot 的最大 `(seq, dev)`。被删掉的都是本文件里该 slot 的旧记录，删掉之后该 slot 的最大值不变 → winner 不变 → 收口记录（`slot -> seq`）依然命中，用户不会看到已经处理完的冲突又冒出来。

**唯一可感知的影响：冲突条目可能变少**。`SyncMerge` 是「每个被盖住的异设备 op 记一条冲突」，旧 op 被压实掉之后，那几份历史分歧不再进冲突列表。已经显示过的当天就处理掉了，属于可接受损失；文档和设置页文案都写「冲突只提示最近一次分歧」。

**跨设备不被旧设备回灌**

- 压实只处理本机文件，别的设备的文件原封不动。它们带着旧 op 回来也改不了 winner（seq 更小），最多让冲突列表里多一条 loser 记录。
- 每台设备各自压自己的文件；哪台设备先压，都不影响别人的合并结果。
- 反过来的风险也防住了：`perSlotKeep >= 1` 保证自己压完还能证明自己写过这条记录，不会被别人当成「删除」。
- 旧设备离线很久回来：它的 seq 落后，`SyncLocalLog.collectLocalChanges` 会以它的 `knownMaxSeq` 继续往上写，不会覆盖任何更新的东西。

**触发时机**：只在同步**结束后**判断（`SyncRunner` 一次），满足下列之一才压实：条目数 > `triggerOps`、文件字节 > `triggerBytes`、且距上次压实 > `minIntervalMs`。压实完立刻把新的本机日志 PUT 上去（同一轮同步内），让远端也瘦下来。

**降级与回滚**

- 压实前把当前 `ops.jsonl` 复制成 `ops.jsonl.bak`（保留最近一份）。
- 压实后做一次防御校验：对每个 slot 比较压实前后的最大 `(seq, dev)`，任何一个变了就**整份回滚**（从 `.bak` 恢复）并记 `SYNC` 日志，不再压缩。
- 写文件用「临时文件 + 原子 rename」，中途被杀不会留下半个文件。
- 设置页给一个「还原上一次压缩」入口（M4），点了就把 `.bak` 换回去。
- 大版本回滚：`ops.jsonl` 格式不变（只是条目变少），旧版本 App 读到压缩后的文件照样能合并，不需要迁移；`.bak` 也没有版本概念，存不存在都不影响启动。

**单测清单（M4 落地时补）**

- 压实前后每个 slot 的最大 `(seq, dev)` 完全一致（随机 500 条 op，属性测试）。
- 墓碑仍保留到过期，且 `purgeTombstones` 的双条件不变。
- 结果条数低于 `minTotal` 时返回原列表（不抖动）。
- `recentKeep` 保底条数一定在里面。
- 压实后写回再读，`SyncConflictFilter` 的收口结果不变（同一批 resolved 记录不重现）。
- 回滚路径：模拟校验失败，文件恢复到 `.bak` 内容。

**不做的事**：不删别人的远端文件；不做服务端快照文件（Nextcloud/群晖没事务，多写一份就多一个不同步点）；不引入压缩/编码（JSONL 可读性对排查故障更重要，体积靠条数控制）。

**落地位置**

| 层 | 文件 | 职责 |
|---|---|---|
| core | `com/ehviewer/core/sync/SyncLogCompactor.kt` | `CompactLimits` / `shouldCompact` / `compact` / `winnersPreserved`，全是纯函数 |
| app | `com/hippo/ehviewer/sync/LogCompactor.kt` | 读文件、备份 `.bak`、临时文件 + 原子 rename、读回校验、回滚、PUT 远端、记时间戳 |
| app | `SyncRunner` | 同步收尾时调用；外面包 `runCatching`，压实失败绝不让已成功的同步变成失败 |
| app | `Settings.webDavLastCompactAt` | 冷却时间戳 |

**设备实测（5558，18096 服务端，2026-12-07）**

| 阶段 | 条数 | 字节 |
|---|---|---|
| 起手 | 860 | 2 445 294 |
| 脚本注入 3000 条（30 slot × 100 条重写） | 3 860 | 2 914 154 |
| 压实后 | **294** | **1 159 469** |
| 远端文件（同轮 PUT） | — | 2 445 294 → **1 159 469** |

`I SYNC: compact: 3860 -> 294 ops, 2914154 -> 1159469 bytes`，`ops.jsonl.bak` = 2 914 154 字节原样保留。
再同步一次是「推 0、拉 294、应用 95」，没有重复压实（7 天冷却生效）。
压实后造一条 `devB@30000` 的冲突 → `pending=true` → 处理 → 再同步 `resolved=30000 pending=false`，收口没被压实带坏。

### 2.10 中断与失败恢复（2026-12-07）

以前所有验证都是在「网络好、服务不抖」的前提下做的，真断一次网走到哪一步没人知道。这块补四件事。

**1. PUT 被掐断 → 半份文件**

WebDAV 的 PUT 是整文件覆盖，中途断开会在服务端留下一个**前缀**。这种文件要是被别的设备当完整日志合并，后半段那些记录在它们眼里就等于被删了。判据和处置：

| 远端大小 vs 本地 | 含义 | 处置 |
|---|---|---|
| 不存在 / 0 字节 | 服务端被清、首次同步 | 整份推（§2.4.3） |
| 比本地小或一样大但内容不同 | 半份 / 过期 | 整份重推 |
| 比本地大，且**最大 seq 也更大** | 本地日志丢了尾巴（换机、文件系统出错） | 先把远端那些 op 捡回本地日志（按 `(slot,seq,dev)` 去重），再重推 |
| 比本地大，最大 seq 相同 | 压实之后那次 PUT 没成功 | 直接推本地压缩版，别把压实成果吸回来 |

「远端更大」这两种情况必须分开处理，否则要么丢远端历史、要么把刚压实好的日志又胀回去。判据就是最大 seq——截断一定丢的是尾巴（seq 最大的部分）。

**2. 超时与重试**

- 传输层（`OkHttpDavTransport`）：连接 10s、socket 60s、整请求 60s。同步独占一个 Ktor 客户端，不受别处拦截器影响。
- 应用层（`SyncRunner`）：`maxAttempts = 3`（= 首次 + 2 次重试），指数退避 1s / 2s；`429` 按 `Retry-After` 等（封顶 60s）；`401/403/404` 不重试直接失败。
- 上限的意义：一次 WorkManager 任务最多几十秒就结束，不会卡半小时。

**3. 标记一致性**

`webdav_own_log_dirty` 只在同步**成功**之后的设置写回里清掉（`SyncRunner` 里那次 `withMutableSnapshot`）。推送失败时 `engine.sync()` 直接抛异常，这一步根本走不到，标记自然保持置位；下一次同步照推。为了让这条不依赖标记，推送判定里还有「远端大小与本地不一致就推」，等于双保险。

**4. 孤儿清理**

`ops.jsonl.bak`（压实备份）和 `ops.jsonl.tmp`（PUT 残留）超过 7 天删掉；`<deviceId>.ops.jsonl`、`.state.json` 这些活文件一个字不碰。清理在同步收尾跑一次，失败只记日志。

**设备实录（5558，18096 服务端）**

| 场景 | 结果 |
|---|---|
| 远端 PUT 成半份（1 159 469 → 579 734 字节）后同步 | 远端恢复到 1 159 469 字节；摘要「…；补传了本机日志」 |
| 注入 PUT 503（`fail_times=6`）再同步 | 6 次 PUT 全失败（2 轮 × 3 次），`Worker result RETRY`；远端仍是半份 |
| 清掉故障注入再同步 | 远端恢复到 1 159 469 字节，摘要「补传了本机日志；已处理 1 条」 |

**不做的事**：不做断点续传（WebDAV 没有 append，整份重写是本方案的约定）；不做服务端半份文件的自动清理（别人的文件我们不碰）。

---

### 2.11 并发一致性（2026-12-07）

到 2.10 为止的所有验证都是「单设备同步」或者「手写 devB 日志」串行跑的。两台设备真的同时写同一个 slot 会怎样，一直是空白。这一节把三个写者（App 同步、外部进程追加、日志压实）之间的关系定下来。

**1. 合并本身是确定性的，这是整套方案的地基**

`SyncMerge.merge` 是纯函数：不碰 IO、不读时钟、不依赖全局状态。排序只看 `(seq, dev)`，不看 `ts`——墙钟会被用户改，也会被时区糊弄，用时间戳决定「谁更新」会把旧值覆盖到新值上。

- 两台设备都把自己看到的那批 op 喂进去，**只要喂进去的集合相同，算出来的 `live`、`tombstones`、`conflicts`、`maxSeq` 就必须逐字节相同**。单测里用四种输入顺序（正序、倒序、两个随机种子、按 dev 排）钉住这一条。
- seq 撞车时用 dev 字典序做 tiebreak：`(100, devB) > (100, devA)`。两台算出来是同一个赢家，不存在「两边都认为自己赢」。
- 这不是靠运气：`Comparator` 只看两个字段，两个字符串比较的结果与平台无关。

**2. 并发窗口里两台看到的「落败方」可能不同——这是对的**

设备 A、B 起点都是 maxSeq=23201。两边几乎同时改同一本、同时同步，各自生成一条 `seq=23202` 的 op：

```
设备 A（9b252d60）看到：winner=e4a985d8@23202  loser=9b252d60@23202
设备 B（e4a985d8）看到：winner=e4a985d8@23202  loser=9b252d60@23201
```

**赢家一致，落败方的 seq 相差 1**。原因很直白：B 拉取的时候 A 的那条 23202 还没推完，所以 B 看到的「A 的旧值」是 23201。这不是 bug，是「还没汇合」。

下一轮同步两台都读到全集，冲突就变成同一条（`loser=9b252d60@23202`）。所以判据不是「第一次同步两台完全一致」，而是：

> **winner 在第一次同步就必须一致；loser 允许差一轮，第二轮必须收敛。**

**3. 三个写者别互相覆盖**

本机日志 `<deviceId>.ops.jsonl` 有三个写者：App 同步落盘、外部进程（脚本 / 另一份 App 实例 / 以后的后台 worker）追加、压实后的整份替换。原先都是「读出来、改、整份写回」，并发时后写的会把先写的抹掉，而且**不报错**。

| 写者 | 原来的问题 | 现在的做法 |
|---|---|---|
| `FileSyncLogStore.saveOps` | `writeText` 直接截断写：半途被杀留半份 JSONL，下次同步把它当「本地丢了尾部」 | 临时文件 + `fsync` + `ATOMIC_MOVE`；不支持原子 rename 的文件系统退化成普通替换 |
| `SyncLocalLog.collectLocalChanges` / `absorb` | 内存里的列表是同步开始那一刻读的；这期间外部追加的 op 会在整份写回时消失 | 写盘前 `adoptExternalOps`：重新读磁盘，按 `(slot, seq, dev)` 把没见过的并进来。**必须在算 seq 之前做**，否则新 op 拿到一个比外部更小的 seq，合并时被外部那条压住 |
| `LogCompactor` | 压实算完到 rename 之间有窗口，期间追加的 op 会被压掉 | 写盘前重读一次；变长了就按新全集重压并重新过赢家校验，校验不过就整份放弃（宁可这次不压，也不覆盖） |

代价很小：日志是千条量级（压实后几百 KB），多读一次文件是毫秒级。

**4. 冲突收口只在本机，不随同步传播**

`webdav_resolved_conflicts` 是每台设备自己的 DataStore，**不会同步给别的设备**。实测：

| 操作 | 设备 B（处理的） | 设备 A |
|---|---|---|
| 起点 | 3 条待处理 | 3 条待处理 |
| B 点「保留远端」处理 1 条 | 2 条 | 3 条（下次同步仍是 3 条） |

这是刻意的：另一台设备是另一个用户/另一台手机，它应该自己看到这条冲突、自己做决定。如果收口也同步，就变成「A 替你决定了 B 的数据怎么处理」。

但有一种情况另一台**必须**重新提示：**赢家 seq 变了**。B 把 `4382956` 收口在 `1535`，A 点「保留本地」推了新 op 把赢家换成 `23301`，B 下次同步立刻重新出现这一条（实测 `count 1 → 2`，winner 变成 `@23301`）。这条判据在 §2.4.1 就定了，这一轮用真实双设备复验。

**5. 设备实录（5558 + 5554，同一个 18096 服务）**

两台设备各连同一个本地 WebDAV 服务，各自是独立安装、独立 deviceId、独立 Room。

| 场景 | 结果 |
|---|---|
| 同一 slot 并行推（两台都推 `seq=23202`） | 两台 winner 都是 `e4a985d8@23202`；并行耗时 25.6 秒 |
| 并行那轮之后再各同步一次 | 两台冲突逐字段一致：`winner=e4a985d8@23202 loser=9b252d60@23202` |
| 两台库里的标题 | 都是 `并发B2-e4a9改的`（赢家那条） |
| 外部进程往设备 B 日志追加一条 `seq=23300` 后同步 | 行数 25 → 26 不丢；远端 7366 → 7574 字节；`restored=true`；这条 op 成为赢家 |
| 同步**进行中**往设备 A 日志追加 `seq=23200` | 同步结束后文件仍是 297 行、追加的那条还在；下一轮同步把它推上远端（1159934 → 1160133 字节），赢家变成 `9b252d60@23200` |
| B 点「保留远端」处理一条 | B 从 3 条变 2 条，A 不变 |
| A 点「保留本地」后 B 再同步 | B 重新出现这条（`1535 → 23301`） |

**6. 已知边界**

- **不保证「第一次同步就完全一致」**：并发窗口内落败方的 seq 可能差一轮，见第 2 点。
- **不保证冲突收口跨设备**：每台设备自己处理，见第 4 点。
- **压实写前重读没有做设备时序复验**：那个窗口只有几十毫秒，`am instrument` 的启动延迟比它还长，没法稳定卡点。逻辑上它只会「放弃这次压实」，不会写坏文件；§2.9 的 10 条纯函数单测覆盖了压实本身的正确性。
- **两个进程同时写、且都真的在移动数据**：WebDAV 没有 CAS，远端文件的「最后写者赢」是协议本身的限制。`devices/<deviceId>/ops.jsonl` 一设备一文件就是为了把冲突限制在「同一台设备被两个进程写」这种极少见的情况；真遇到了靠上面第 3 点的对账兜。

**复跑方式**：`app/src/androidTest/.../sync/SyncHarnessTest.kt` 把「同步一次」「读某本当前值」「列冲突」「处理冲突」都做成了一条 `am instrument` 命令，两台设备并行两个 adb 就能重现上表。工具脚本见 `tools/sync-concurrency-check.sh`。

---

### 2.12 已连接的设备（2026-12-07）

`devices/` 下一台设备一个 `ops.jsonl`，只增不减：用户换手机、重装、在别的机器上试一次，都会留下一个文件。以前设置页只有「上次同步/冲突」，用户完全不知道远端还躺着几台设备、各多大、哪台早就没动静了。这一节补上这块。

**1. 列表只读元数据，不下载日志**

一次 `PROPFIND devices/`（depth 1）拿到设备目录，再对每台 `stat` 一次 `ops.jsonl` 拿 `content-length` + `Last-Modified`。**不读文件内容**——本机那份已经 1.1 MB，为了列个清单把所有人的日志都拉下来，一台一台就是几 MB 起步。

目录在但 `ops.jsonl` 不存在（PUT 之前中断）：记成「没有日志文件」，年龄用目录自己的 `Last-Modified` 算，照样能判超期。

**2. 年龄判定：只信服务器给的时间，认不出来就不给删**

- `Last-Modified` 只认 RFC 1123（`Sun, 06 Nov 1994 08:49:37 GMT`）和 RFC 850（`Sunday, 06-Nov-94 08:49:37 GMT`）。两位年份按「未来 50 年内」解释（94 → 1994，不是 2094）。
- 解析不出来 → 状态 `UNKNOWN_AGE`，界面写「时间未知」，**不提供删除**。删一台不知道多久没用过的设备，等于赌它再也不回来。
- 阈值默认 30 天，`SyncDeviceList.STALE_DAYS_DEFAULT` 一个常量。

**3. 本机永远不可删**

`stateOf` 里 `isSelf` 优先返回 `SELF`，`canDelete` 一律 false。底层 `SyncDevices.remove` 还有一层 `require(deviceId != selfId)`——UI 拦过一次，底层再拦一次，别指望所有调用方都记得。

**4. 删除语义**

删 `devices/<id>/ops.jsonl`，然后尽力删空目录（删不掉不算失败，清单按 `ops.jsonl` 判，空目录不会变成幽灵设备）。

确认框写清代价：

> 将删除 `<短 id>` 在服务器上的同步日志。
> 那台设备还没有被合并的变更会永久丢失。如果它还在用，下次同步会重新建一份日志，但已经丢掉的历史补不回来。

**5. 离线要显式失败**

读列表失败时，这一块留下「读取失败：<原因>」+「点这里重试」，**不是**安静地显示成「没有设备」。用户要能分清「远端真的只有我」和「根本没连上」。

**6. 设备实录（5558，18096 服务）**

| 场景 | 结果 |
|---|---|
| 远端两台设备（本机 1.1 MB + devB 197 B） | 列表「已连接的设备（2）」，本机带「· 本机」标记 |
| 把服务端时间偏 45 天 | 本机仍「本机 · 不可删」；devB 变「已超期 · 197 B · 最后写入 2026-10-23 11:02 · 点这里清理这台设备」 |
| 点 devB → 确认框 | 文案含「那台设备还没有被合并的变更会永久丢失」 |
| 确认删除 | 列表变「已连接的设备（1）」只剩本机；远端 `__state` 里 devB 的文件和目录都没了 |
| 停掉服务再刷新 | 「读取失败：网络请求失败（PROPFIND）：unexpected end of stream … 点这里重试」 |

**7. 复跑工具**

`am instrument` 的方法：`dumpDevices`（按设置页同一套判据打印列表，`-e now <ms>` 可指定当前时间）、`deleteDevice`（`-e id <deviceId>`）。

测试服务的 `POST /__control {"mtime_days_ago": 45}` 会把 `Last-Modified` 整体往前偏——服务是纯内存的，文件没有真实 mtime，不偏就永远显示「刚刚写过」，`STALE` 分支在设备上根本走不到。

**8. 已知边界**

- 列表里的「最后写入」是服务器看到的文件时间，不是「最后一次真实数据变更」；服务端对 PUT 的 `Last-Modified` 实现不一致时以它为准。
- 删除只做单台、手动。不做「自动清理超期设备」：删数据这种事不自动做。
- 只删日志文件，不碰该设备的其他东西（以后要是有别的文件也一样）。

---

### 2.13 WebDAV 兼容性加固（2026-12-07）

到 2.12 为止的所有验证都跑在自己写的本地服务上，而真实用户用的是 Nextcloud、群晖、坚果云。这几种服务端在四件事上和测试服务不一样：地址带子路径、会回重定向、路径里有中文空格、错误码含义各不相同。这一节把它们逐条钉住。

**1. 非根路径**

`root` 原样保留（`baseUrl.trimEnd('/')`），我们拼上去的每一段路径单独编码：

```
baseUrl: https://host/dav/user/files/eh
path:    /devices/abc/ops.jsonl
url:     https://host/dav/user/files/eh/devices/abc/ops.jsonl
```

**只编码我们拼的路径、不编码 root**：用户可能填的是已经编码过的地址（`.../my%20dir`），再编一次会变成 `%2520`，服务端找不到目录——这类错误在设备上表现为「地址明明填对了却 404」。

**2. URL 编码**

按 RFC 3986 的 unreserved（`A-Z a-z 0-9 - . _ ~`）之外一律编码，`/` 作为分隔符保留。逐 **UTF-8 字节**处理，不逐 `Char`——emoji 在 Kotlin 里是代理对，逐字符会把 4 字节拆坏。

必须编码的字符和后果：

| 字符 | 不编码会怎样 |
|---|---|
| `#` | 被当成 fragment，请求路径被截断，服务端看到的是不存在的目录 |
| `%` | 被服务端二次解码，`a%20b` 变成 `a b` 或直接 400 |
| 空格 | 部分服务端 400，部分把 `+` 当空格 |
| 中文 | 同上；编成 UTF-8 百分号后各服务端都能认 |
| `?` `&` `=` | 被当成 query，路径丢失 |

**3. 重定向**

`301 / 302 / 303 / 307 / 308` 都跟随，最多 3 次，**方法和请求体原样保持**（PUT 绝不降级成 GET——浏览器对 301/302 会这么干，我们自己在传输层控制就不必）。

`Location` 四种形态都要认：绝对地址、协议相对（`//host/x`）、根相对（`/x`）、路径相对（`../x`）。最后一种要先把 `.` / `..` 规范化掉——Nextcloud 补尾斜杠时给的就是 `../` 形式，字面量 `..` 发给服务端有的 404、有的直接拒。

**4. 状态码 → 用户文案**

| 码 | 类型 | 文案要点 |
|---|---|---|
| 401/403 | `UNAUTHORIZED` | 检查用户名密码或目录权限（不重试：重试只会让服务端封 IP） |
| 404 | `NOT_FOUND` | 找不到目标，检查地址与目录 |
| 405 | `METHOD_NOT_ALLOWED` | **这个地址可能不是 WebDAV 目录**（填成了普通网页或网盘首页） |
| 409 | `CONFLICT` | 父目录不存在，先建目录或检查地址多/少一层 |
| 423 | `LOCKED` | 被其他客户端锁定，等那边写完 |
| 429 | `RATE_LIMITED` | 按 `Retry-After` 等 |
| 507 | `INSUFFICIENT_STORAGE` | **服务器空间不足**，清理远端或换目录 |
| 5xx | `SERVER` | 服务端错误，可重试 |

每条都要能指向「下一步做什么」。只说「同步失败」等于没说——用户会去改密码、改地址、重装 App，而真正的原因可能是空间满了。

**5. 认证：Basic 与 Bearer**

`DavCredentials` 有 `token` 就用 `Bearer`，否则 `Basic`。两者不会同时出现（服务端会判冲突）。

**`toString` 必须脱敏**：data class 自动生成的会带出密码和 token，任何一次「把参数打进日志」就泄露了。现在只输出 `present=true/false` 和模式，单测直接断言字符串里不含密钥。

**6. 设备实录（5558 / 18097）**

| 场景 | 结果 |
|---|---|
| PUT 被 302 到 `/moved/t7.txt` | 两次请求：`PUT /t7.txt → 302`、`PUT /moved/t7.txt → 201`；方法保持、body 写入目标文件 |
| GET 被 302 | 返回重定向目标的内容（不是原路径的） |
| 地址带子路径 `.../dav-sub` | 文件落在 `/dav-sub/ehviewer-pro/devices/<id>/ops.jsonl`，四级目录逐级建好 |
| 文件名 `编 码#1.txt` | 服务端收到 `/%E7%BC%96%20%E7%A0%81%231.txt`，解码后是原名 |
| 409（父目录不存在） | `PUT nope/x.txt 的父目录不存在（HTTP 409）：先在服务器上建好目录，或者检查地址多了一层/少了一层` |
| 405 / 423 / 507 | 三条各有自己的文案，类型分别是 `METHOD_NOT_ALLOWED` / `LOCKED` / `INSUFFICIENT_STORAGE` |

**7. 排查中踩到的一个坑（记下来免得再花半天）**

设备上第一次验 302 时，跟随后的请求全被服务端回 **501**，而且服务端日志里根本没有那个路径。对着 trace 一层层挖，最后靠服务端的 `send_error` 抓到原始请求行：

```
line='trace-bodyPUT /moved/t6.txt HTTP/1.1' msg=Unsupported method ('trace-bodyPUT')
```

**测试服务返回 302 时没有读掉请求体**，keep-alive 连接上残留的 body 和下一个请求行粘在一起，服务端把 `trace-bodyPUT` 当成了方法名。真实服务端不会这么干，但这个坑让我们一度以为「客户端跟随时把方法改坏了」。

修法是在 `_maybe_fail` 回 302/5xx 之前先 `_read_body()`。教训：**注入故障的服务端也要遵守 HTTP 语义**，否则验的是自己的 bug。

**8. 已知边界**

- 303 理论上应该改成 GET，我们保持原方法：同步链路里 303 只出现在登录跳转，保持方法至少不会静默丢数据。
- 只跟随 3 次。真实服务端一般 1 次，连续跳多次说明地址被导到了登录页，报错比死循环好。
- 不处理 `Location` 里的 `#fragment`（WebDAV 不会用）。
- root 里的中文/空格不自动编码：用户要么填已编码的地址，要么填纯 ASCII 路径。这条写在设置页的说明里更合适，不在这里偷偷改用户填的值。

---

### 2.14 同步的端到端脚本化回归（2026-12-08）

同步有 12 个场景，每次改动靠人挑几个跑、质检又跑不起来。现在一条命令跑完整套：

```
tools/sync-e2e.sh                          # 单机，双机场次标 SKIP
tools/sync-e2e.sh --device-a emulator-5558 --device-b emulator-5554
tools/sync-e2e.sh --no-install --only S12  # 包已装、只跑一个场景，调试用
```

每个场景打「期望 vs 实际」和 PASS/FAIL，最后汇总 `PASS n / FAIL m / SKIP k`，**有 FAIL 就 exit 1**。
脚本自己起 WebDAV 测试服务（已有人在跑就复用）、自己清远端、给两台各生成一个固定 deviceId。

| 场景 | 判据 |
|---|---|
| S01 首同步 | `pushed>0`；远端 `ops.jsonl` 200 且非空 |
| S02 二次无变化 | `pushed=0`、`conflicts=0`、`tombstones=0` |
| S03 双设备合并 | B 拉到数据；A 再同步一次后两台 `GALLERY` 值相同（B 可能带着本地没推过的改动，不收敛一次比的是「谁本地更新」，不是合并结果） |
| S04 并发冲突 | 两台并行同步，`CONFLICT` 行里 winner 一致 |
| S05 冲突收口 | B 上收口 → **再同步一次** → 冲突数 -1（`markResolved` 只写「已收口」表，`webDavConflicts` 要下次同步重算才过滤） |
| S06 远端日志补传 | 删掉远端日志后同步 `restored=true` 且远端被补回 |
| S07 日志压实 | `injectOps` 注入 2500 条 → 同步触发压实 → 条数下降、最新 seq 不丢、`.bak` 在、压实后再同步不推新 op |
| S08 中断恢复 | 远端塞半份 JSONL，同步不崩、远端被修复 |
| S09 设备管理 | `dumpDevices` 看到两台；删掉一台后少一台 |
| S10 子路径 | 地址带 `/dav-sub` 时日志落在 `/dav-sub/ehviewer-pro/...` |
| S11 重定向 | 注入 302 的 PUT，客户端跟随后文件落在新位置 |
| S12 URL 编码 | `编 码#1.txt` 用编码后的 URL 取到 200；不编码取不到 |
| S13 本机自洽 | 库里那本的值 == 本机日志里该 slot 末条 op 的 title（抓「合并了但写库没跟上」）。**只在单机跑**：双机时末条 op 可能是对方的 |

**怎么加场景**：写一个 `scenario_sXX_xxx()` 函数，内部用 `expect_eq` / `expect_true` / `do_sync`
断言（失败会自动计数），然后把它加进 `SCENARIOS` 数组。函数返回非 0 就是 FAIL，不用自己计数。

**单机（5558）**：`PASS 22 / FAIL 0 / SKIP 4`，exit 0，实跑 9 个场景（S07 已从 SKIP 变 PASS）。
**双机（5558 + 5554）**：`PASS 22 / FAIL 0 / SKIP 2`，exit 0，实跑 11 个场景
（S13 双机语义不成立，其余都跑）。

两条判据是这轮双机跑出来的、原先写错的：

- **S03 要收敛一次再比**：B 可能带着本地没推过的改动，只同步一次时它推上去会赢，
  「两边同值」比的就是「谁本地更新」而不是合并结果。改成 A 再同步一次再比。
- **S05 收口后要再同步一次**：`markResolved` 只往「已收口」表里记一条，
  `webDavConflicts` 要等下次同步重算时才按表过滤。少跑这次同步会看到
  「点了收口、数量没变」，很容易误判成 bug。
- **S04 的 B 偶发 `Process crashed`**（并行跑时）：串行补一次再取 winner，设备不稳不算判定失败。

### 2.14.1.1 压实场景（S07）和它顺出来的一处真问题

压实阈值是 2000 条 / 4 MB / 7 天冷却，真机攒不到。`SyncHarnessTest.injectOps` 按
`SyncOp` 的形状直接往同一份 `ops.jsonl` 写 N 条（和正常同步同一格式），
`resetCompactClock` 把 7 天冷却清零，然后跑真实同步触发压实。

**顺出来一个真问题**：`syncGalleryRows` 原来是「先试 `GalleryDao.list()`，抛了再兜底截断」。
但 CursorWindow 的大小**不一定**是 2 MB——这台设备上 `SELECT *` 没抛，把那 6 行
2.3 MB / 917 KB / 786 KB 的脏 `SIMPLE_TAGS` 原样读了出来，序列化进 op 和状态快照，
**一次同步写出 22 MB 的 ops.jsonl**，PUT 直接 60 秒超时；连带 S06/S08/S10 一起红。

所以改成**总是**走 `listForSync()`（`SIMPLE_TAGS` 截 8 KB）。「靠异常兜底」这一层
本来就不可靠：不抛的时候它什么都不做。

同一轮还修了测试服务的 `/__reset` 不读 body——带 `Content-Length` 的 POST 不读，
keep-alive 上残留的 `{}` 会被当成下一个请求行，服务端直接 400 并挂掉。
这和 2.13 那个「302 不读 body」是同一个坑，第二次了。

### 2.14.2 挂进 CI（观察期，不阻断）

`.github/workflows/sync-e2e.yml`：只在 `core/data/**`、`app/**/sync/**`、`tools/sync-e2e.sh`、
`tools/webdav-test-server/**` 变动时触发，`timeout-minutes: 20`，起一台模拟器跑单机那 8 个场景
（双机四个会自己 SKIP）。

`continue-on-error: true` —— **失败只报警不阻断合并**，跑两三周稳定后再改成阻断（码匠 2026-12-08 定的）。
失败时把 `/tmp/e2e-*.log` 和测试服务日志传成 artifact，方便对着看是哪一条断言红。

每次跑都会把**退出码、耗时、各场景 PASS/FAIL** 写进 job summary（`$GITHUB_STEP_SUMMARY`）——
观察期要拿的就是这张表，两三周后用它决定能不能改成阻断。

**观察期第一批数据（2026-12-07 21:14 ~ 12-08 06:02，10 次）**：

| 项 | 结果 |
|---|---|
| workflow 结论 | 10 次全 `success` |
| **job 结论** | **10 次全 `failure`** |
| 失败步骤 | 全部卡在「构建 debug 与 androidTest 包」 |
| 耗时 | 5m01s ~ 8m39s，中位约 5m45s |

**这就是 `continue-on-error` 最容易骗人的地方**：workflow 显示绿，job 其实是红的，
一次都没真正跑起来。原因是这个 job 少了 native 前置（autoconf / libwebp / rust android targets），
`:app:assembleDebug` 直接编不出来。已补上并各加 `rust-cache`。

**结论（给决定是否改成阻断用）**：在「能构建」之前，别把这行删掉——它现在挡住的不是
同步回归，而是构建。等补完 native 前置、连续几次 job 级 success 之后，再谈改成阻断。

**观察期第二批（补完 native 前置之后，`48000252040` / `48000415906`）**：job 仍是 `failure`，
5m09s / 6m19s 就结束了，但**失败位置往前挪了一步**——native 前置三步骤（apt、`rustup target add`、
`rust-cache`）全 `success`，红在了「构建 debug 与 androidTest 包」里的另一件事：

```
Build file 'app/build.gradle.kts': failed to compute value with custom source
'org.gradle.api.internal.provider.sources.process.ProcessOutputValueSource'
(output of the external process 'git') with ProcessExecutionException:
Process 'command 'git'' finished with non-zero exit value 128
```

根因是**浅克隆**：`sync-e2e.yml` 的 `actions/checkout@v6` 没写 `fetch-depth`（默认 1），
而 `app/build.gradle.kts` 用 `git rev-list --count 97a7de3..HEAD` 算版本号，基准提交
`97a7de3` 不在浅克隆的历史里 → exit 128 → 配置阶段抛 `ProcessExecutionException`，构建直接红。

主 CI（`ci.yml`）看得到同一个问题吗？看不到——它写的是 `fetch-depth: 0`，完整历史，所以一直是绿的。
**同一个仓库、同一个构建命令，因为 checkout 深度不同，一个绿一个红。** 这类差异只有真的跑一次 job 才暴露。

修法：构建命令加 `-PciBuild`（`app/build.gradle.kts` 里既有的开关，跳过全部 git 查询，
用固定的版本号/commit sha；iOS 那三个 workflow 用的就是它）。e2e 不关心版本号，
比拉全历史省事，也比改成 `fetch-depth: 0` 少花 checkout 时间。

**观察期第三批（`-PciBuild` 之后，`48018837724`）**：**构建第一次 `success`**——观察期以来
头一回走完「构建 debug 与 androidTest 包」。红点又往后挪一格，到「起模拟器跑端到端」：

```
You're running a Linux VM where hardware acceleration is not available.
Disabling Linux hardware acceleration.
$ emulator -port 5554 -avd test ... -accel off
...
error: could not connect to TCP port 5554: Connection refused
```

ubuntu-latest 上 KVM 设备是有的，但**默认没有权限**。`android-emulator-runner` 检测不到就退回
`-accel off` 纯软件模拟，x86_64 镜像 600 秒 boot 不起来，最后只剩一句连不上 5554。
修法是 action README 要求的那条 udev 规则：

```yaml
- name: Enable KVM group perms
  run: |
    echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' \
      | sudo tee /etc/udev/rules.d/99-kvm4all.rules
    sudo udevadm control --reload-rules
    sudo udevadm trigger --name-match=kvm
```

`timeout-minutes` 同时从 20 提到 35：KVM 没开时 boot 就吃掉 10 分钟，场景一个都没跑就超时。

**这五层要连起来看**：`continue-on-error` 掩盖的不是一个 bug，是一串。每修掉一层，
红点往后挪一格，才能看见下一层：

| 层 | 现象 | 根因 | 是不是同步逻辑的问题 |
|---|---|---|---|
| 1 | job 红在「构建」，5~8 分钟 | 缺 native 前置（autoconf/libwebp/rust targets） | 不是 |
| 2 | job 红在「构建」，4 分钟 | 浅克隆，`git rev-list` exit 128 | 不是 |
| 3 | job 红在「起模拟器」，10 分钟 | 没开 KVM，退化成 `-accel off` | 不是 |
| 4 | 场景真的跑了，`PASS 17 / FAIL 4` | S01 假设「本机有数据」，CI 是空库 | **是（脚本前置）** |
| 5 | 场景全过 `PASS 21 / FAIL 0`，job 仍红 | `script:` 逐行执行，多行 `{ }` 块语法错 | 不是（记录代码） |

**观察期第四批（`48022234189`，KVM 之后）**：模拟器终于起来了，12 场景真的跑了：

```
  PASS 17 / FAIL 4 / SKIP 5
  有失败，退出码 1
```

4 个 FAIL 是同一件事：

```
FAIL  S01 首同步有推送   不成立（[ 0 -gt 0 ]）
FAIL  S01 maxSeq>0             不成立（[ 0 -gt 0 ]）
FAIL  S01 远端日志非空   不成立（[ 0 -gt 0 ]）
FAIL  S06 远端补回来了   不成立（[ 0 -gt 0 ]）
```

**根因是脚本的环境依赖，不是同步逻辑**：S01 测「本机有数据 → 首同步推上去」，但它
**没有任何前置数据**。本地 5558 上碰巧有 113 条历史/收藏所以过；CI 的模拟器是全新安装的
空库，`pushed` 自然是 0。

修法（`bab5ed8`）：给 harness 加 `seedGalleries`（写 `GALLERIES` + `LOCAL_FAVORITES`，
收藏才是同步真正要推的），S01 之前灌 5 本，并打一行带 `probe` 的日志确认真的写进去了：

```
== 前置 灌数据
  SYNC-HARNESS: SEED count=5 site=eh gidBase=990001 written=5 probe=(e2e-990001|1|10|-2|false)
== S01 首同步
  PASS  S01 首同步有推送   成立
  PASS  S01 maxSeq>0             成立
  PASS  S01 远端日志 HTTP    = 200
  PASS  S01 远端日志非空   成立
```

**观察期第五批（`48024969151`）**：**场景全过了**——

```
  PASS 21 / FAIL 0 / SKIP 5
  全过
```

但 job 还是 failure，红的不是场景，是记录结果的那段：

```
[command]/usr/bin/sh -c {
/usr/bin/sh: 1: Syntax error: end of file unexpected (expecting "}")
##[error]The process '/usr/bin/sh' failed with exit code 2
```

`android-emulator-runner` 的 `script:` 是**逐行**交给 `/usr/bin/sh` 执行的（日志里一行一条
`[command]/usr/bin/sh -c ...`），多行 `{ ... } >> "$GITHUB_STEP_SUMMARY"` 会被拆成独立命令，
`{` 单独一行就语法错。**同步回归其实全过了，是记录结果的代码把结论判错了。**

修法：整段逻辑挪进 `tools/sync-e2e-ci.sh`（自带 bash shebang，`[[ ]]`、`PIPESTATUS`
也不受限），workflow 只留一行 `script: bash tools/sync-e2e-ci.sh emulator-5554`。
两个分支各自写过一版等价脚本（`ci-e2e-step.sh` / `sync-e2e-ci.sh`），合入时保留后者
（带设备参数与退出码透传），前者删除。本地复跑：`ADB=... bash tools/sync-e2e-ci.sh emulator-5558`。

**顺便记两个「bash 专有语法在 sh 里悄悄失效」的坑**，它们的共同点是**不报语法错**：

- `... | tee log` 之后取 `${PIPESTATUS[0]}`：dash 报 `Bad substitution`，然后把**真实退出码变成 2**。
  跑了 17 PASS / 4 FAIL，summary 里退出码写的是 2。改成先落文件、再从 `$?` 取。
- `{ ... } >> file` 多行块：被逐行执行后语法错，让 `PASS 21 / FAIL 0` 也判失败。

所以 `script:` 块里不要写多行 shell 结构（`{ }`、`if/fi`、`for/done`），
要复杂逻辑就落文件、一行调用——顺带还能本地跑，不用每次都推一次 CI 才能验证。

### 2.14.2.1 观察期收口：连续三次 job 级 success

修到第五层之后，连续跑了三次（`e39ca22`，同一分支，故意串行——同 ref 的
`concurrency` 是 `cancel-in-progress`，同时触发会互相取消）：

| # | run | workflow | **job** | 耗时 | 场景 |
|---|---|---|---|---|---|
| 1 | 48027851985 | success | **success** | 8m40s | `PASS 21 / FAIL 0 / SKIP 5` |
| 2 | 48029484308 | success | **success** | 7m14s | `PASS 21 / FAIL 0 / SKIP 5` |
| 3 | 48030861685 | success | **success** | 7m01s | `PASS 21 / FAIL 0 / SKIP 5` |

耗时 7~9 分钟，中位约 7 分半。**这是观察期以来第一次 job 级真绿**——同步回归真的跑过、
真的全过。之前那 10 次「workflow 绿 / job 红」一次都没跑到过场景。

SKIP 的 5 条是双机场景（S03/S04/S05/S09）和 S13（「库里没有这本书」——CI 上 seed 的是
990001，S13 探的是 900001，触发不了；本地有那本所以 PASS）。**SKIP 不是 PASS**，
双机那四条只有接两台设备时才验得到。

**给决定是否改成阻断的建议：先别删 `continue-on-error`。** 这三次全是同一天、同一环境、
同一份代码修完立刻跑的——修完就跑绿是应该的，**还没证明它在别人改同步代码时也稳**。
建议再看两三天自然触发（`paths` 命中就自动跑），累计到 8~10 次 job 级 success 再改成阻断。
真要现在改，至少把「构建超时」「模拟器 boot 失败」这两种基础设施红和代码回归区分开，
别让它们混进同一个报警。

### 2.14.3 怎么判「workflow 绿」和「job 绿」

`continue-on-error: true` 挂在 job 上时，job 失败 → **workflow 结论仍是 `success`**。
所以「CI 绿了」这句话在这个 workflow 上是无意义的，必须看到 job 级：

```bash
# workflow 级（会被 continue-on-error 掩盖，不要用这个下结论）
gh run list --workflow=sync-e2e.yml --limit 5

# job 级（真正要看的）
gh run view <run-id> --json jobs \
  --jq '.jobs[] | "\(.name) = \(.conclusion) (\(.startedAt) → \(.completedAt))"'

# 失败时看是哪一步
gh run view <run-id> --json jobs --jq '.jobs[0].steps[] | "\(.number). \(.name) = \(.conclusion // .status)"'
```

判据：`.jobs[].conclusion == "success"` 才算过。`.conclusion` 为 `failure` 时，
再看 `steps[]` 里哪一步红——要注意 **`skipped` 不等于 `success`**（本轮前两次就是这样：
「起模拟器跑端到端」是 `skipped`，同步场景一个都没跑）。

### 2.14.1 这个脚本抓到的两个真 bug

**① 一行 2.3 MB 的 `SIMPLE_TAGS` 让整个同步崩死。**
`GalleryDao.list()` 是 `SELECT *`，SQLite 的 CursorWindow 默认 2 MB，一行超限就抛
`SQLiteBlobTooBigException`，同步一步都跑不了。设备上真有一行：GID 4381014 的
`SIMPLE_TAGS` 是 2,359,482 字节的连续反斜杠（写入路径的转义出了问题，属于脏数据）。

修法是两条腿：
- `syncGalleryRows` 先试 `list()`，失败改用 `listForSync()`——同一个查询把
  `SIMPLE_TAGS` 截到 64 KB，正常标签远到不了这个量级；
- 写回时的 `syncUpsertGallery` 原来用 `dao.load()` 整行读、`syncGalleryExists` 也一样，
  全改成只读 `GID_TEXT` 一列 / `COUNT(*)`。

**② 端到端跑不通的另一半是测试服务自己的 bug。**
`/__reset` 只清了 `fail_*`，没清 `redirect_*`。上一轮 S11 注入的 `redirect_times=1`
留到下一轮，把 S01 的 PUT 302 到不存在的 `/moved/...`，报「父目录不存在（409）」——
看起来像客户端建目录失败，其实是上一轮的注入没清。已修 `server.py`。

**③ 三个脚本层面的坑，一起记下来**
- `adb shell` 传参：值里带空格或 `#` 必须自己加引号，否则设备 shell 拆成两个参数，
  `am` 报一个和测试无关的 `Invalid userId`；
- `davPut` 的路径是相对**用户填的服务器地址**，不含 `remoteRoot`（`ehviewer-pro`）；
  多拼一层就是 404；
- `curl --data-binary "$内容"` 会把内容当**文件名**（`File name too long`），长内容走 stdin。

### 2.15 「测试连接」的四种结果（2026-12-08）

向导第 2 步的探测，结论有四个组合，**下一步完全不同**，说错一句用户就去干错事：

| 根目录 | 能写 | 文案 | 用户该做什么 |
| --- | --- | --- | --- |
| 在 | 在 | 连接正常，根目录可写 | 什么都不用 |
| 不在 | 能 | 连接正常，根目录还不存在，首次同步会自动创建 | 什么都不用（首次配置的常态） |
| 在 | 不能 | 连接正常，但根目录不可写：<原因>。检查目录权限 | **去改权限** |
| 不在 | 也不能 | 连接正常，但地址里这一级目录不存在、也建不出来：<原因>。先在服务端把它建好，或者换一个已存在的路径——这个地址直接同步会失败 | **去建目录或换地址**，改权限没用 |

**为什么会有第四种**：`WebDavClient.ensureCollection` 只从相对路径的第一段开始逐级建，
**不管 `baseUrl` 自己的路径部分**。填 `http://host/qa-root-xyz` 而 `qa-root-xyz` 不存在时，
MKCOL `qa-root-xyz/ehviewer-pro` 会 409「父目录不存在」——这时「首次同步会自动创建」
是假的，同步一定会失败。

**之前的问题**：`probe()` 算出的「（根目录还不存在，同步时会建）」被拼进 `serverKind` 字段，
而显示用的 `message` 末尾又重拼成「根目录不可写（检查目录权限）」——第四种情况被说成第三种，
用户跑去改权限。修法是 `Result` 加 `rootExists`、探测失败时留下 `writeFailure` 原因，
文案由纯函数 `messageFor(rootExists, writable, writeFailure)` 决定（5 条单测钉住四种组合）。

`SyncProbeMissingRootTest`（core:data hostTest）钉住背景事实：根目录不存在时 `list` 抛
`NOT_FOUND`；baseUrl 那一级不存在时 `ensureCollection` 409；那一级存在时能建出来。

**`ok` 仍然是 true**：地址通、认证过，这是「连接」的定义。第四种情况留给第 3 步的首次同步
给出更具体的失败原因，而不是在第 2 步拦住用户——向导只做检查，不做判决。

## 3. 收藏互转

### 3.1 三个站的能力差

| 站点 | 能不能做网络收藏 | 前置 | 备注 |
|---|---|---|---|
| E 站 / EX | 能 | 已登录（cookie 在 `CookieManager`）+ 每条要有 `token` | 10 个收藏夹 + 笔记，单条加收藏必须间隔 1s（E 站排序 bug） |
| nhentai | 理论能，**一期做不了** | 要 `POST /api/v2/auth/login` 拿 token，但接口被 Cloudflare Turnstile 签名挡住（`docs/NHENTAI.md:126`），自动化拿不到 | 只保留「手动贴 token」的实验入口，默认隐藏 |
| hitomi | **不能** | 没有账号体系 | 互转按钮直接置灰，文案「hitomi 不支持网络收藏」，不做点了报错的空壳 |

所以「收藏互转」一期实际只是 **E 站 ↔ 本地**，nhentai/hitomi 是本地收藏（跟着 §2 的 WebDAV 在设备间同步）。

### 3.2 本地 → 网络

入口：设置 → 数据 → 「把本地收藏推到网络收藏夹…」；也能在收藏页多选后走同一套。

纯函数先算计划，再执行：

```kotlin
data class LocalFav(val site: String, val gid: Long, val time: Long)
data class RemoteFav(val site: String, val gid: Long, val token: String, val slot: Int, val note: String?, val addedAt: Long?)
data class MigratePlan(val toAdd: List<LocalFav>, val alreadyThere: List<LocalFav>, val unmappable: List<LocalFav>)
fun planLocalToRemote(local: List<LocalFav>, remote: List<RemoteFav>, targetSlot: Int): MigratePlan
```

规则：

- `site != "eh"` 的直接进 `unmappable`（没 token，推不了），UI 告诉用户有 N 本没转；
- 远端已有同 `(site, gid)` → `alreadyThere`，**不重复加**（E 站重复加会让条目在按收藏时间排序时闪烁，就是 #1190 那个 bug）；
- 需要 `token`：本地表里没有 token。`GALLERIES.TOKEN` 有，但可能为空/null（历史遗留）。为空的先走一次 `EhEngine.getGalleryToken` 补，补不到进失败清单；
- 目标夹槽位由用户选（0..9）；可选「按原 `favoriteSlot` 归位」，但绝大多数本地项槽位是 -1，等于没信息，所以默认让用户选一个。

### 3.3 网络 → 本地

- 数据来源：收藏列表页（`FavListUrlBuilder`，`favcat` / `f_search` / `prev` / `next` / `seek` 分页，HTML 解析）；「全部」走 `favcat=all`。
- 逐页拉 → 解析出 `gid + token + title + thumb + pages + category` → 先 `galleryDao().insertOrIgnore` 补元数据 → 再写 `LOCAL_FAVORITES`。
- 去重键 `(site, gid)`；已存在的跳过（`Insert(onConflict = IGNORE)` 天然幂等）。
- 冲突策略（码匠要求「保留双方并标记」）：网络夹 3 有、本地也有 → **两边都留**，并把网络槽位记进 `favoriteSlot`，本地存在性靠表。给用户一条汇总「N 本本来就在本地，已保留双份」。
- 不删任何东西。删除是独立动作（「取消本地收藏」），不在互转里做，避免误删。

### 3.4 站点隔离

- 所有互转 SQL 带 `WHERE SITE = ?`；
- 收藏页按当前内容源过滤（现在是全局视图，§5 会顺带改）；
- 不跨站转：hitomi 的书就算有同名 `gid` 也绝不进 E 站收藏夹。

### 3.5 限速、失败清单、续跑

- 默认 1.2s/条（E 站保守值，可配 1.0~3.0s）。1000 本约 20 分钟，必须前台通知 + 可后台。
- 每条结果落盘：`MIGRATE_JOB`（新表，v25 加或塞 DataStore 一个 JSON，推荐表）：
  `id, direction, targetSlot, state, total, done, failedJson, createdAt, updatedAt`
- 失败清单结构：`[{gid, token, reason}]`，reason 分类：`NO_TOKEN` / `RATE_LIMITED` / `NOT_SIGNED_IN` / `NETWORK` / `UNKNOWN`。
- 续跑：只重跑 `failedJson` 里的项，不重跑已成功的（避免二次加收藏）。
- 取消：协程 cancel；已完成的保留，未做的标记 `CANCELLED`，下次可续。

### 3.6 前置改造：`favoriteSlot` 拆义（迁移 24→25）

现在的编码（§1.3）让「本地有 + 网络夹 3」存不下。拆法：

- `GALLERIES.FAVORITE_SLOT` **只表示网络夹**：`-2` 没收藏，`0..9` 网络夹号。**不再出现 `-1`**。
- 「本地收藏」只由 `LOCAL_FAVORITES` 表存在性决定。
- 迁移清洗（24→25），必须有计数日志：

```sql
-- 1. 槽位是 -1 的，本地表里也该有；缺的补上
INSERT OR IGNORE INTO LOCAL_FAVORITES (GID, SITE, TIME)
  SELECT GID, SITE, 0 FROM GALLERIES WHERE FAVORITE_SLOT = -1;
-- 2. 槽位 -1 归零成「没有网络收藏」
UPDATE GALLERIES SET FAVORITE_SLOT = -2 WHERE FAVORITE_SLOT = -1;
-- 3. 反向脏数据：本地表有行但槽位是 -2，保持不变（本来就该允许）
```

连带要改的判断处（**都是公共 UI，要码匠点头、由我改还是别人改得说清**）：

| 位置 | 现在 | 改成 |
|---|---|---|
| `client/data/GalleryDetail.kt:50` | 槽位 `-2` 且表里有 → 改成 `-1` | 删掉这段，本地状态单独查 |
| `client/EhEngine.kt:481` | 同上 | 同上 |
| `ui/CommonOperations.kt:180` `modifyFavorites` | 用 `-1` 表示本地 | 本地只看 `containLocalFavorites` |
| `ui/CommonOperations.kt:211` `doModifyFavorites` | 上面那套 `when` | 重写成「本地开关」+「网络槽位」两条独立路径 |
| `util/FavouriteStatusRouter.kt:46` | 监听槽位变更 | 同时监听本地表变更 |
| `ui/screen/HistoryScreen.kt:94` / `FavoritesViewModel` | 拿槽位拼收藏夹名 | 槽位 `<0` 时不显示收藏夹名 |

工作量不大，但**它会让「收藏」这块的回归面变宽**（E 站收藏/取消/本地收藏/收藏页筛选都要重测）。所以放在互转阶段，不和站点列迁移挤在一起。

---

## 4. 下载导出

### 4.1 现状哪些能直接用

| 能力 | 现状 | 结论 |
|---|---|---|
| 散图 → CBZ | `SpiderDen.buildCbz` + `CbzCommit` | 直接用 |
| 写后校验 | `copyVerifiedCbz`：写 staging → 读回 SHA-256 比对 | 直接用，别自己再写一套 |
| ComicInfo.xml | `spider/ComicInfo.kt`，`readComicInfo/writeComicInfo`，`buildCbz` 里会刷新元数据 | 直接用 |
| 半成品标记 | `.pending` sidecar，启动清 `cacheDir/cbz-staging` | 直接用 |
| SAF 目标 | `CreateDocument` 单文件；下载根目录可改（持久化权限） | 单文件够，批量要 `OpenDocumentTree` |
| 进度/取消 | 下载侧有；导出侧**没有**，`exportAsCbz` 是同步阻塞跑在 `bgWork` | 要补 |

### 4.2 导出成什么

三档，用户选：

| 模式 | 产物 | 适合 |
|---|---|---|
| CBZ（默认） | `<title> [<gid>].cbz`，内含 `ComicInfo.xml` | 通用阅读器（Kavita、Tachiyomi、Moon+） |
| 原图目录 | `<title> [<gid>]/00000001.jpg + ComicInfo.xml` | NAS、自己脚本处理 |
| 批量打包 | 每本一个 `.cbz`，平铺进目标目录 | 迁移/备份 |

**不做「一堆 CBZ 再打进一个 ZIP」**：单 ZIP 超过 4GB 在 FAT32/exFAT 上直接失败，SAF 也没法流式写入，收益远小于风险。

### 4.3 任务模型

新表 `EXPORT_JOB`（v25 加，和 §3.6 同一个版本号窗口）：

```kotlin
@Entity(tableName = "EXPORT_JOB")
data class ExportJobEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val targetUri: String,     // 目标目录 SAF URI（持久化权限）
    val mode: Int,             // CBZ / RAW_DIR
    val state: Int,            // 0 待跑 1 跑中 2 完成 3 部分失败 4 取消
    val itemsJson: String,     // [{site, gid, dirname, title}]
    val doneCount: Int,
    val failedJson: String,    // [{gid, title, reason}]
    val createdAt: Long,
    val updatedAt: Long,
)
```

每完成一本就 `UPDATE doneCount` 并追加失败项——进程被杀也只丢当前这一本，重启从 `doneCount` 继续。

### 4.4 SAF 与命名

- 选目录：`OpenDocumentTree`，`takePersistableUriPermission(READ|WRITE)`，权限丢了（用户删了授权）→ 任务标 `target_lost` 并让重选。
- 命名：`EhUtils.getSuitableTitle(info)` → `FileUtils.sanitizeFilename`（已有）→ 截断到 120 字符 → 加 ` [gid]` → 碰撞时 `(2)`/`(3)`。注意分卷/特殊字符：`/\:*?"<>|` 和无空格点结尾。
- 为什么带 `[gid]`：用户改标题后还能对上库里的记录；同名不同书（不同站同标题）也能分开。
- 冲突检测：导出前先 `PROPFIND`？SAF 没这能力，用 `DocumentsContract` 查子项名，找不到就撞名覆盖——**默认遇到同名直接 `(2)`，绝不覆盖**（用户塞进来的文件可能已经是整理好的）。

### 4.5 断点、取消、进度

- `CoroutineWorker`（`androidx.work` 已在），`setForeground` 通知：`已导出 12/30 · 63%`，带「取消」。
- 取消 = `worker.foregroundInfo` 里的 PendingIntent 发 broadcast → `job.cancel()` → 在 `finally` 里删 `.part`，`EXPORT_JOB.state = CANCELLED`。
- 并发：串行。CBZ 构建是 CPU（deflate）+ 随机读，两本并行在低端机上只会更慢。
- 大文件保护：单本超过 2GB 提醒（zip64 才行，`ZipOutputStream` 默认不支持）；页面数 > 2000 提醒。

### 4.6 失败清单

每本一行：`{title, gid, reason}`，reason 要能定位：

- `NO_SOURCE`：散图缺页（`archiveSources` 抛的）
- `IO_READ`：源文件读失败（可能是归档后散图已删 → 从 `<gid>.cbz` 拷，`exportAsCbz` 已经处理这个分支）
- `TARGET_WRITE`：SAF 写失败（权限/空间）
- `NO_SPACE`：提前判 `usableSpace`（只能判 app 私有目录，SAF 无法预判，所以 SAF 侧靠写失败）
- `CANCELLED`

结束时给一个可复制/可分享的纯文本清单，别只弹「N 个失败」。

### 4.7 非 E 站怎么办

nhentai 下载不走 `SpiderDen`（`NhentaiDownloads` 自己的目录结构），hitomi 还没下载。导出要抽象成：

```kotlin
interface ExportSource {
    suspend fun pages(): List<ExportPage>   // 有序
    val metadata: ComicInfo
}
```

E 站实现包 `SpiderDen`；nhentai/hitomi 二期各自实现。**一期只做 E 站**，接口先留出来，别等出了需求再返工。

---

## 5. 数据库迁移方案

### 5.1 23 → 24：站点列 + 复合主键

要改的实体：

| 实体 | 改动 |
|---|---|
| `GalleryEntity` | 加 `SITE`，`@Entity(primaryKeys = ["SITE","GID"])`，`GID` 不再是 `@PrimaryKey` |
| `HistoryInfo` / `LocalFavoriteInfo` / `ProgressInfo` / `DownloadEntity` | 加 `SITE`，主键 `(SITE, GID)` |
| `DownloadDirname` | 加 `SITE`，主键 `(SITE, GID)` |
| `DownloadArtist` | 主键 `(SITE, GID, ARTIST)`，FK 到 `DOWNLOADS(SITE,GID)` |
| 所有子表 FK | `parentColumns=["SITE","GID"], childColumns=["SITE","GID"]` |
| `GalleryFtsEntity` | `contentEntity` 不变，但必须重建（见下） |

手写 `Migration(23, 24)`（Room 不能自动推导主键变更），注册在 `EhDB.kt:48` 的 `addMigrations(...)` 里：

```sql
-- 1) GALLERIES 重建
CREATE TABLE `_new_GALLERIES` (
  `SITE` TEXT NOT NULL, `GID` INTEGER NOT NULL, `TOKEN` TEXT NOT NULL,
  `TITLE` TEXT, `TITLE_JPN` TEXT, `THUMB` TEXT, `CATEGORY` INTEGER NOT NULL,
  `POSTED` TEXT, `UPLOADER` TEXT, `RATING` REAL NOT NULL, `SIMPLE_TAGS` TEXT,
  `PAGES` INTEGER NOT NULL DEFAULT 0, `SIMPLE_LANGUAGE` TEXT, `FAVORITE_SLOT` INTEGER NOT NULL,
  PRIMARY KEY(`SITE`, `GID`));
INSERT INTO `_new_GALLERIES`
  SELECT 'eh', `GID`, `TOKEN`, `TITLE`, `TITLE_JPN`, `THUMB`, `CATEGORY`, `POSTED`,
         `UPLOADER`, `RATING`, `SIMPLE_TAGS`, `PAGES`, `SIMPLE_LANGUAGE`, `FAVORITE_SLOT`
  FROM `GALLERIES`;
DROP TABLE `GALLERIES`;
ALTER TABLE `_new_GALLERIES` RENAME TO `GALLERIES`;

-- 2) 子表照抄，模式一样：建新表 → INSERT SELECT 'eh', ... → DROP → RENAME
--    顺序必须由外到内：GALLERIES 先，然后 HISTORY / LOCAL_FAVORITES / PROGRESS /
--    DOWNLOADS，最后 DOWNLOAD_DIRNAME / DOWNLOAD_ARTISTS。
--    注意先把外键检查关掉：PRAGMA foreign_keys=OFF ... 结束时开回来。

-- 3) FTS 外部内容表必须重建（主键变了，rowid 全变）
DROP TABLE `GALLERIES_FTS`;
CREATE VIRTUAL TABLE `GALLERIES_FTS` USING FTS4(
  `TITLE`, `TITLE_JPN`, `SIMPLE_TAGS`, content=`GALLERIES`);
INSERT INTO `GALLERIES_FTS`(`GALLERIES_FTS`) VALUES('rebuild');

-- 4) 索引（按实体里的 indices 声明逐个重建，漏一个 Room 会校验失败）
```

三个坑，写测试专门盯：

1. **FTS 不 rebuild = 全文搜索静默失效**（搜不到任何东西，也不报错）。迁移后必须有一条测试：插入中文标题 → `MATCH` 能搜到。
2. **Room 会校验 FK 定义**，DDL 里列的列名/顺序/`ON DELETE` 必须和实体完全一致，差一个字就在打开库时抛 `IllegalStateException`。
3. **`PAGES` 的 `defaultValue = "0"`** 也要在 DDL 里写上，Room 的 schema 校验会比对默认值。

### 5.2 回滚

Room 迁移失败默认是抛异常 → 崩在启动。所以：

1. 迁移**之前**备份：`EhDB` 初始化时读 `PRAGMA user_version`，`< 24` 就把 `.db` 拷到 `filesDir/migration-backup/eh-v23-<ts>.db`，只留最近 2 份。
2. 迁移失败 → catch 住，**不要直接崩**：提示「数据库升级失败，已备份到 …，可联系或从高级设置导入备份」，同时把 `user_version` 保持原样（失败时 Room 本身会回滚整个事务）。
3. 真正的回滚 = 装回旧版本 + 从备份恢复。给用户可操作路径：高级设置 → 导入数据库 → 选那份备份。注意：`importDB` 用 `roomDb<EhDatabase>(tmp)` 打开临时库，当前版本是 24，会**自动跑 23→24 迁移**，等于再导一遍 — 这在回滚场景下是可接受的（数据还是旧的，结构新），但文档要写清楚，别让用户以为「导入回来的是 v23 结构」。
4. 迁移前必做 `PRAGMA wal_checkpoint(FULL)`（否则 `.db` 备份缺 WAL 里的新数据）——`exportDB` 里已经有这个写法，照抄。

### 5.3 连带改动清单（做完能编译 = 基本做完了）

复合主键的波及面实测不大，但很碎：

| 位置 | 改法 | 量 |
|---|---|---|
| `core/data` 的 DAO（`USING(GID)` 共 9 处、`gid` 引用 22 处） | join 改 `USING(SITE, GID)`，方法签名加 `site: String` | 9 个 DAO 文件 |
| `app/EhDB.kt`（22 处 `gid`） | 转发加 site 参数 | 1 个文件 |
| 按 gid 直接查库的调用点（实测 21 处：`getReadProgressFlow`×4、`containLocalFavorites`×4、`putDownloadDirname`×3、`removeDownloadDirname`×2、`putDownloadArtist`×2、`getDownloadDirname`×2、`updateGalleryPageCount`、`updateFavoriteSlot`、`putReadProgress`、`getReadProgress`） | 加 site | 分散在各 UI，逐个改 |
| `GalleryInfo` 接口（`core/model/GalleryInfo.kt`） | 加 `var site: String` | **公共契约，要码匠批** |
| 本地收藏回填：`client/data/GalleryDetail.kt:50`、`client/EhEngine.kt:481` | 带 site 查 | 2 处 |
| `EhApplication.kt:139` 的 detailCache 槽位镜像 | 无改动（`GalleryInfo` 自带） | 0 |
| `SpiderDen` / `PageLoader` 的缓存 key | `gid` → `site:gid` | 2~3 处 |
| Coil 图片缓存 key（`getImageKey`） | 同上 | 1 处 |
| `DownloadManager` 的 `mAllInfoMap`（`associateBy { it.gid }`） | key 改 `site:gid` | 1 处 |
| 下载目录名 `<gid>-<title>` | **不改**。目录名是用户可见的，改了等于所有老用户的下载目录搬家。靠 `DOWNLOAD_DIRNAME` 表记映射即可 | 0 |

`GalleryInfo.site` 是唯一要跨模块谈的：渔夫的 hitomi 源、书虫的阅读器都会用到。**建议现在就加，默认值 `"eh"`**，谁先合谁先受益。

### 5.4 旧数据归属

- `GALLERIES` / `HISTORY` / `LOCAL_FAVORITES` / `PROGRESS` / `DOWNLOADS` 全部 `'eh'`。
- nhentai 的历史/下载**不迁**：还在 `filesDir/nhentai/history.json` 和它自己的下载目录里，二期做一次「nhentai JSON → Room」的一次性导入工具（读 JSON、`insertOrIgnore`、写完把原 JSON 改名 `.imported`，失败可回退）。一期不要碰，碰了就是双份数据。
- 站点代码用短字符串而不是 enum：`"eh"` / `"nhentai"` / `"hitomi"` / `"jm"`。理由是 DB 里存字符串、跨端（iOS）传字符串、JSON 里也是字符串，用 enum 只会在 `TypeConverter` 上多一层，且加新站要改库。

### 5.5 24 → 25：收藏字段拆义 + `EXPORT_JOB`

- §3.6 的清洗 SQL；
- 新表 `EXPORT_JOB`、`MIGRATE_JOB`；
- 若是 23 直升 25（漏了中间版本的用户），Room 会顺序跑 23→24→25，两个迁移都要能单独跑通，测试要覆盖 `23→25` 直跳。

---

### 5.6 导入导出与迁移失败的恢复（2026-12-07）

**导出：`VACUUM INTO`，不拷主文件**

老的实现是「checkpoint 之后拷 `eh.db`」。问题有两个：要对线上库做一次全量 `VACUUM`（锁库、耗时），中途失败留半截。改成 `VACUUM INTO`：SQLite 自己写一份干净副本，**已经提交进 WAL 的内容也带上**，整个过程不碰线上库。副本的 `user_version` 就是 schema 版本（还会显式再写一次），导入时用它做「来自更新版本」的判定。临时文件在 `finally` 里删掉，SAF 写失败/用户取消都不留垃圾。

**导入：整库替换 + 导入前备份 + 校验 + 回滚**

这里有个必须说清楚的坑：**同一进程里再开一个 Room 实例并不可靠**。设备上实测，`roomDb("import-tmp.db")` 读出来的行里混着线上库的数据（AndroidSQLiteDriver 的连接池让两个实例互相看到对方）。表现就是「导入」一直显示成功、行数 +0——它其实在把线上库导给线上库，从来没真正导入过。

所以导入改成换文件：

1. 拷到临时文件，读 `user_version`，比当前 App 新就拒绝（旧版本走 Room 迁移链）；
2. 用框架 SQLite 读一遍关键表行数（顺便验证文件可读，全空直接拒绝）；
3. `VACUUM INTO` 备份当前库到 `files/migration-backup/import-<ts>.db`，只留最近两份；
4. **关库** → 覆盖 `eh.db`，并且**删掉旧的 `-wal`/`-shm`**（不删会把旧页面重放回来）；
5. 重新读行数，`DbImportGuard.verifyTables` 发现候选里有、结果没有的表就整份换回备份并报错；
6. 库已经关了，`EhDB.db` 这个 lazy 实例不能重开，所以提示后**重启进程**。

版本判定和完整性校验抽成了 core 的纯函数 `DbImportGuard`（`check` / `verifyTables`），五条单测覆盖：更新版本拒绝、同/旧版本放行、读不出版本拒绝、候选有行结果为空判失败、候选为空不算失败。

**迁移失败恢复：以前从来没生效过**

`openDatabase()` 里那套「备份 → 隔离 → 空库顶上 → 设置页导回」写得挺全，但一次都跑不到：**Room 的迁移是懒的**，`databaseBuilder().build()` 不碰文件，异常要等第一次真正取连接才抛——那时已经在我们 try/catch 之外。设备上把 `user_version` 改成 99，表现就是启动直接崩、备份目录里什么都没有。

改法：抽出 `openMigrated()`，建完实例再**主动开一次连接**（`useWriterConnection` + 空事务），把「迁移真正执行」这一步纳入 try/catch。主线程不做这一下（Room 自己也禁止主线程写入），避免把「主线程访问」误判成迁移失败去隔离一个没问题的库。

隔离开的目录里除了原始的 `eh.db`/`-wal`/`-shm`，还会尽力用 `VACUUM INTO` 生成一个单文件 `recovered.db`——因为备份在应用私有目录里，系统的文件选择器够不着，用户没法直接「导入回来」。设置页在迁移失败时会多出一行「迁移失败：导出旧库备份」，点它走 SAF 把 `recovered.db` 导出，再用「导入数据」导回。

顺带修了个小门槛：以前 `backupBeforeMigration` 只备份 `user_version <= 23` 的库，24/25/26 升级失败时没有迁移前快照。现在改成「任何比当前版本旧的都备份」。

**设备实录（5558）**

| 场景 | 结果 |
|---|---|
| 导出（设置页「导出数据」→ SAF 保存到 Download） | `exportDB: schema v27, 1290240 bytes`；导出文件 `user_version=27`、`GALLERIES=54`（含导入进来的 `999999002`）、`DOWNLOADS=45`、`HISTORY=10`、`PROGRESS=2`，与线上一致；文件比主库小（1 298 432 → 1 290 240），说明是新写的紧凑快照而不是原样拷贝 |
| 导入候选库（54 本书、多一行 `eh:999999002 / import-check`） | `importDB: schema v27, candidate={GALLERIES=54,...}, imported=66 rows`；进程自动重启；重启后 `GALLERIES=54` 含 `999999002`、`HISTORY` 从 11 变 10（整库确实被替换）；`migration-backup/import-*.db` 两份备份在 |
| 把 `user_version` 改成 99 再启动 | App 正常起来（空库）；日志 `Database migration failed: A migration from 99 to 27 was required but not found…`；`migration-backup/failed-<ts>/` 里有 `eh.db` 和 `recovered.db`；`recovered.db` 的 `user_version=99`、`GALLERIES=54`；设置页出现「迁移失败：导出旧库备份」 |
| 导回 | 用「导入数据」选导出的文件即可（同一套版本闸门：v99 会被判「来自更新的版本」——这正是它该有的行为，用旧 App 导回一个未知版本本来就不安全） |

**已知限制**：迁移失败后 `recovered.db` 的 `user_version` 还是旧版本号，导回要求目标 App 的版本不低于它；要是备份来自更高版本的 App，只能升级 App 再导。导入是整库替换，导入后当前库里的东西（包括导入之后新增的）会被覆盖——这正是「先备份」存在的理由。

---

### 5.6.1 导入导出的确定性入口（2026-12-07）

Advanced 页那三个入口都走 SAF，`exportDatabase(uri)` 用的是 **OpenDocument**（选文件）而不是
OpenDocumentTree（选目录），模拟器上拉起的 `documentsui.picker.PickActivity` 里找不到
「保存/输文件名」，点不出结果。加了个 instrument 入口，直接调同一对 `EhDB.exportDB` /
`EhDB.importDB`，只是不过 SAF：

```
R=moe.tarsin.ehviewer.pro.debug.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e class com.hippo.ehviewer.db.DatabaseHarnessTest#counts     $R
adb shell am instrument -w -e class com.hippo.ehviewer.db.DatabaseHarnessTest#exportDb   -e name backup.db $R
adb shell am instrument -w -e class com.hippo.ehviewer.db.DatabaseHarnessTest#importDb   -e path <文件> $R
adb shell am instrument -w -e class com.hippo.ehviewer.db.DatabaseHarnessTest#makeFutureDb $R
```

导出落在 `/sdcard/Android/data/<pkg>/files/db-export/`，`adb pull` 能直接拿。

5558 实录：导出 `user_version=27`、86 行、1302528 字节；把副本删掉 5 条历史再导回，
`86 → 81`、导入前备份在、重启后仍是 81；`user_version=99` 的副本被拒（
「备份来自更新的版本（v99），当前 App 只支持到 v27」）；把 v99 直接盖到 `databases/eh.db`
后冷启动，进程活着，`failed-<ts>/` 里有 `eh.db` / `-wal` / `-shm` / `recovered.db`，
新库 `user_version=27` 且为空。证据 `qa-evidence/db-import-export/`。

两个操作坑：`adb push` 的源参数是**本机**路径，想把设备上的 A 拷到设备上的 B 必须先 pull
再 push；Windows 版 python 不认 MSYS 的 `/tmp`（会当成 `C:\tmp`），传路径用 `cygpath -w`。

### 5.7 批量导出与清理回归（2026-12-07）

早轮验过「45 本 / 600MB → 41 DONE + 1 FAILED + 3 PENDING」，之后数据层、下载、CBZ 都改过好几轮，这套用当前代码重跑了一遍，顺带补了「打包后删除源图」。

**1. 夹具与入口**

导出要过 SAF 目录选择器，模拟器上点一次七八步、点歪了就分不清是导出的问题还是手抖。所以加了 `ExportHarnessTest`（instrument）：

- `exportBatch`（`-e items site:gid,… -e policy`）
- `exportCancelAndResume`（`-e cancelAfterMs`）
- `dumpJob` / `downloadState` / `setExportOptions`

**前置只有一次 SAF 授权**：用系统选择器选过 `Download/EhExport` 之后持久权限就在，之后同一个 tree URI 直接用。

夹具是三本带原图的下载，跨站点跨扩展名（`eh` 3 页 jpg、`hitomi` 2 页 webp、`htmanga` 3 页 jpg），库里的三行是改库插的。

**2. 结果**

| 场景 | 结果 |
|---|---|
| 三站混合批量 | `total=3 done=3 failed=0`，1025ms |
| CBZ 结构 | 全 STORED、`testzip=None`、图片在前 `ComicInfo.xml` 在后、`PageCount` 等于实际页数 |
| 缺页 | `failed=1 failures={散图缺失=1}`，目标目录空（不留半截） |
| 失败不删源 | 开着删除开关时导出失败，源目录和下载记录都还在 |
| 打包后删除源图 | 导出成功后源目录整个消失、`DOWNLOAD` 记录没了（阅读器回落「未下载」） |
| 取消再续 | 取消点 900ms（已完成两本）：`state=2`、快照 `D,D,P`；续跑补第三本；目录没有 `(2)` 重名 |

**3. 这轮修的两个 bug**

都是同一个模式：**suspend 调用跑在已取消的协程里，一进去就抛**。

- `persist(..., CANCELLED)` → 任务永远停在 RUNNING，界面显示「进行中」，其实是取消了
- `directory.delete(target)` → 取消时半截 CBZ 删不掉，续跑时又生成一个 `xxx (2).cbz`

两处都包进 `withContext(NonCancellable)`。

**4. 新增：打包后删除源图**

设置 · 下载里一个开关（默认关），只在 CBZ 生成**并校验通过**之后删；导出失败、取消都不删。

实测：`exp-htmanga` 三张图 → 导出成功 → 目录整个没了、`DL present=false`；缺页导出失败时源目录完好。

**5. 顺手修的一处**

非 E 站的 `Web` 字段原来固定写 `https://e-hentai.org/g/...`，hitomi/绅漫的 CBZ 里带着一条 E 站链接是错信息。现在只有 `site == EH` 才写。

**6. 一条误判，记下来**

历史 CBZ（`test1/900001.cbz`，12-06 生成）导出后 ComicInfo 只有 `<Title>`、没有 PageCount，一度以为当前代码写坏了。查下来：`exportAsCbz` 对「下载目录里已有 CBZ」是**直接复制**、不重建元数据——那是旧文件的内容。新生成的三本字段是齐的。**别拿历史产物当当前代码的证据。**

**7. 已知问题**

- **目标目录不可用**：已修，见 5.9。原来返回 `cancelled=true`（界面「已取消」），根因是 `resolver.query` 对不存在的目录返回 **null cursor 而不是抛**，所以「目录不可用」那条分支永远走不到，真正失败发生在 `create()` 抛 `FileNotFoundException`，被 `run()` 的兜底 `catch (t: Throwable)` 当成用户取消。
- **磁盘满没有设备证据**：模拟器 /sdcard 几十 GB，造不出来。只有代码里两道闸（开跑前 <100MB 直接标 `NO_SPACE`、`classify` 认 `ENOSPC`），没有实机验证。

### 5.8 设置持久性的诊断入口（2026-12-07）

书虫报「阅读模式改了不持久」：进程内读回新值、`force-stop` 后回旧值，同一进程里 `autoNextChapter` 却正常。这条落在数据层，先定性再动手。

**判据不看「读回几」，看两样一起对不对**：

| 观察点 | 含义 |
|---|---|
| `SNAPSHOT present=true` | DataStore 内存里提交了（`dataStore.edit` 的 block 跑了） |
| `PB rawContainsKey=true` | key 真写到 `preferences_pb` 的原始字节里了 |

内存提交了、文件里没有 → 才是「没落盘」。

`PrefPersistenceTest`（androidTest）把这两样打出来，另外**两个写入口都覆盖**：测试线程 `edit(blocking = true)`，和 `Dispatchers.Main` 上 `withMutableSnapshot`（书虫 `mode:N` 的写法）。后者是唯一能想到的差异，排除它才算干净。

```
adb shell am instrument -w -e class com.hippo.ehviewer.prefs.PrefPersistenceTest#dumpState \
  moe.tarsin.ehviewer.pro.debug.test/androidx.test.runner.AndroidJUnitRunner

adb shell am instrument -w -e class com.hippo.ehviewer.prefs.PrefPersistenceTest#writeReadingModeOnMain \
  -e value 6 \
  moe.tarsin.ehviewer.pro.debug.test/androidx.test.runner.AndroidJUnitRunner
```

**5558 实测（19:25）**：`writeReadingModeOnMain 4` → `present=true value=4 rawContainsKey=true`，pb 496 字节、mtime 更新；下一进程读回 `4`；再写 `6`；`force-stop` 后 `dumpState` 读回 `present=true value=6 rawContainsKey=true`。

结论：**DataStore 的写入与持久化在 5558 上是好的，两种写法都落盘**，`readingMode` 与 `autoNextChapter` 走的是同一条链路（`PrefDelegate.set` → `Settings.edit` → `dataStore.edit`）。所以书虫那条不在数据层，要么是他那台设备的 pb 被还原/判坏过，要么是 `force-stop` 之后读的不是这个文件。

给他复跑时的顺序：先 `run-as ls -la files/datastore/` 看有没有多个 `*.preferences_pb`，再 `dumpState` 看 `present`，最后才看「重启回几」——**先确认读的是同一份文件**。

### 5.9 目标目录不可用：从「已取消」改成「重选位置」（2026-12-07）

**根因**（设备上三次探测钉死的，不是猜的）：

```
目录在：rootQuery cursorNull=false rows=1  childQuery cursorNull=false rows=0  create → URI
目录删：rootQuery cursorNull=true         childQuery cursorNull=true          create 抛
        java.io.FileNotFoundException: Missing file for primary:Download/EhExport at /storage/emulated/0/Download/EhExport
```

`SafDirectory.names()` 写的是 `resolver.query(...)?.use { ... }`，**null cursor 被当成空目录**，`getOrElse` 那条「目录不可用」分支永远不进；接着 `exportOne` 里 `directory.create(target)` 抛 `FileNotFoundException`，它不在 try 里，冒到 `run()` 的 `catch (t: Throwable)`，那儿一句 `queue.cancel()` —— 于是「目录被删」在界面上长成了「用户取消」。

**修法**：

| 位置 | 改动 |
|---|---|
| `SafDirectory.exists()` | 新增。查根文档 `rows > 0` 才算在——这是唯一能在动手写之前问出来的方式 |
| `SafDirectory.names()` / `find()` | null cursor **抛** `TargetUnavailableException`，不再静默当空目录 |
| `SafDirectory.create()` | 把 `FileNotFoundException` 转成 `TargetUnavailableException` |
| `SafDirectory.delete()` | 目录不在就返回 `false`，不往上抛（删除本来就是「删不掉也不要紧」） |
| `ExportRunner.run()` | 前置 `exists()`；失败时 `failAllPending()` 把没做的条目逐条标失败，`ExportJobState.FINISHED`，**不 cancel** |
| `ExportRunner.exportOne()` | `create` 移进 try，异常按 `reasonFor()` 归类 |
| `ExportReason` | 新增 `TARGET_UNAVAILABLE = "导出目录不可用，请重新选择位置"`，和「写入目标失败」分开——下一步是重选目录，不是重试 |

`reasonFor()` 里 `TargetUnavailableException` 必须排在 `IOException` 前面：它是 `IOException` 的子类，顺序反了会归成「读取失败」。`ExportReasonTest` 6 条钉住，其中一条专门钉这个顺序。

**设备实录（5558，`adb shell rm -rf /sdcard/Download/EhExport` 之后）**：

```
EXPORT  : 目标目录不存在 job=29 uri=…EhExport
MISSING-DIR job=29 total=2 done=0 skipped=0 failed=2 cancelled=false
            failures={导出目录不可用，请重新选择位置=2}
OK (1 test)
```

`exportToMissingDir` 这个 case 自己断言：`cancelled=false`、`failed==条数`、`done==0`、失败原因集合、任务 `FINISHED`、**源记录与源目录都在**、**目标目录没被重建**。断言不过 instrument 就是 FAIL。

「打包后删除源图」在失败路径下也不删：把开关设成 `true` 再跑同一个 case，`OK`，把 `exp-eh`（3 张 jpg）/ `exp-hitomi`（2 张 webp）原样数了一遍。

**没做到的**：跑的中途把目录删掉（`exists()` 通过、`create()` 之前的窗口只有几十毫秒），设备上造不出干净时序。这条只有代码路径覆盖——`create` 在 try 里、`reasonFor` 认 `TargetUnavailableException`——没有时序证据。

---

## 6. 安全与边界

| 边界 | 处理 |
|---|---|
| WebDAV 密码 | AndroidKeyStore AES-GCM / iOS Keychain；不进日志、不进崩溃上报、不进 DataStore 明文 |
| 明文 HTTP | 默认拒绝，允许但要在 UI 上二次确认并明确写「密码会明文过网」 |
| 自签证书 | 首次连接把证书 SHA-256 指纹显示给用户，确认后 pin 住；指纹变了 → 直接拒 + 提示可能的中间人 |
| URL 里的 userinfo | 保存时拆出去，清掉 |
| 日志脱敏 | `Authorization` 头、URL userinfo、密码字段一律打码；`logcat` 已经有统一入口（`core/util/logcat`），集中加过滤 |
| 收藏内容隐私 | WebDAV 上的 JSONL 是**明文标题**。文档里要说清，并提供「不同步标题、只同步 gid」的开关（关了以后另一台要联网补元数据）。可选加密（AES-GCM + 口令）做二期 |
| 磁盘满 | 导出前判 `usableSpace`；写失败清理 `.part`；`EXPORT_JOB` 记 `NO_SPACE` 后整批暂停，不当成一条条失败刷屏 |
| 文件名 | `sanitizeFilename` + 长度截断 + Windows 保留名（`CON`/`PRN`/`AUX`/`NUL`/`COM1`…）也挡一下 |
| 并发 | 同一本同时「下载中 + 导出」→ 复用 `SpiderDen` 现有 `lock`；导出任务和下载队列**互不排队**（两套 Worker），但网络同步让着下载 |
| 时钟乱跳 | 排序不用墙钟（§2.4）；墓碑过期判断用 `lastSyncAt` 而不是本地 `now` |
| 服务端差异 | Nextcloud（207 + 相对 href）、坚果云（限流 5 req/s）、群晖（MOVE 不支持）、RaiDrive（Windows 映射，大小写）各跑一遍，夹具来自真实响应 |

---

## 7. 验收与测试计划

### 7.1 能自动化的（必须写）

**`SyncEngine` 合并纯函数**（放 `core/data/src/commonTest`，跑 `:core:common:testAndroidHostTest` 同款任务；纯函数不碰 Room，`jvm` 也能跑）：

1. `merge_singleDevice_noop`：本地=远端 → 计划为空
2. `merge_lww_by_seq`：远端 seq 大 → 应用远端
3. `merge_seq_tie_by_dev`：seq 相等、dev 不同 → 结果确定且两端一致（同一输入跑两次断言相等）
4. `merge_tombstone_wins`：set(seq 5) + del(seq 6) → 删除
5. `merge_resurrect_after_delete`：del(seq 6) + set(seq 7) → 保留（重新收藏）
6. `merge_clock_skew`：ts 倒流但 seq 正常 → 仍按 seq
7. `merge_idempotent`：同一远端日志应用两遍 → 结果相同（重试安全）
8. `merge_empty_remote` / `merge_empty_local`：首同步两向
9. `merge_history_cap`：历史超 500 条按 ts 截断

**`DavXml` 解析**：Nextcloud / 群晖 / 通用 nginx-dav 三份真实 `multistatus` 夹具（脱敏后进 `test resources`），断言 href 解码（`%20`、中文）、`resourcetype` 目录判定、缺字段容错。

**`WebDavClient`**：Ktor `MockEngine`，断言：
- 401 → 不重试、直接失败；
- 429 + `Retry-After: 3` → 等 3 秒重试；
- 500 → 重试 4 次后失败；
- PUT 后 GET 校验哈希不一致 → 判失败（模拟截断）；
- 超时 → 抛 `SourceException` 而不是漏 `IOException`。

**收藏互转 `plan*` 纯函数**：去重、`unmappable`（非 E 站）、双向冲突保留、失败续跑（只重跑 failed）。

**导出**：命名/sanitize/冲突后缀/保留名；`EXPORT_JOB` 的 `doneCount` 续跑（喂一个假 job，跑 2 本然后断言从第 3 本继续）。

**Room 迁移**（`MigrationTestHelper`，instrumented 或新的 `androidHostTest`）：
- v23 造 500 条 E 站数据（画廊/收藏/历史/下载/进度，含中文标题和特殊字符）
- 跑 `23→24`：断言 `SITE='eh'`、FK 完整（`PRAGMA foreign_key_check` 空）、FTS 能 `MATCH` 到中文标题、`PAGES` 默认值在
- 跑 `23→25` 直跳
- 迁移前后行数一致（一笔不丢）

### 7.2 必须手测的

- **WebDAV 三家**：Nextcloud、群晖、坚果云。每家跑：建目录 → 上传 → 断网中断 → 恢复续传 → 第二台设备拉下 → 删除传播（墓碑） → 清理过期墓碑。
- **自签证书**：拒绝 → 显示指纹 → 确认 → 通过；换证书 → 报警并拒。
- **两台设备真机**：A 收藏 3 本、B 同时取消 1 本、进度不同 → 同步后两边一致，冲突提示正确。
- **大数据量**：500 收藏 + 1000 历史 + 200 进度，测同步耗时和目标文件大小，`PROPFIND` 次数（别每次扫全目录）。
- **导出 20 本**：中途 adb kill 进程 → 重启 → 从断点续、不重复导出；取消按钮生效；目标目录被删 → 提示重选。
- **磁盘满**：`adb shell dd if=/dev/zero of=/sdcard/fill` 填满，导出要给出明确失败而不是 ANR。
- **E 站互转 50 本**：验证 1.2s 间隔、失败清单、续跑、限速触发后不封号（说明：E 站没有公开限流阈值，按保守值）。
- **回归**：E 站收藏/取消/本地收藏/收藏页筛选/阅读进度/下载/归档/导出全列一遍（§5.3 的连带面）。

---

## 8. 工作量与依赖顺序

| 包 | 内容 | 人日 | 依赖 |
|---|---|---|---|
| **M0** 站点列 | 实体 + DAO + `EhDB` + 21 处调用点 + 迁移 23→24 + 迁移测试 | 3 | **码匠批 `GalleryInfo.site`**；没有它谁都别开始 |
| **M1** WebDAV 客户端 | `WebDavClient` + `DavXml` + 错误映射 + 连接测试 UI + 凭据库 | 2 | 可与 M0 并行（不同文件） |
| **M2** 同步引擎 | `SyncEngine` 纯函数 + `SyncCodec` + 单测 9 条 | 2 | M0（要 site）、M1（接口形状） |
| **M3** 同步落地 | `SyncRepository` + WorkManager + 冲突提示 + 设置页 | 2 | M2 |
| **M4** 收藏互转 | 24→25 迁移 + 拆 `favoriteSlot` + 拉列表 + 推送 + 限速/失败续跑 | 3 | M0、E 站登录态、码匠批 UI 改动 |
| **M5** 下载导出 | `ExportSource` + 批量 `EXPORT_JOB` + 三种模式 + 进度/取消/失败清单 | 3 | M0（库里要 site）、v25 版本窗口 |
| **M6** 回归与文档 | 真机+三家 WebDAV 回归、`docs/DATA-LAYER.md` 用户手册 | 1 | 全部 |

合计约 **16 人日**，按 M0→(M1 ∥ M2)→M3→M4→M5→M6 推；M1 和 M5 可以单独给第二个人，但 **M0 必须一个人一口气做完**（改主键是全局手术，切开就会长时间编不过）。

### 版本号排队

| 版本 | 内容 | 谁 |
|---|---|---|
| 24 | 站点列 + 复合主键 | 本方案 M0 |
| 25 | `favoriteSlot` 拆义 + `EXPORT_JOB` + `MIGRATE_JOB` | 本方案 M4/M5 |
| 26+ | 别人的 | 先攒着，等 25 合了再动 |

---

## 9. 要码匠拍板的 5 件事

1. **`GalleryInfo.site` 加不加**（`core/model/GalleryInfo.kt`）。加：所有站点统一，代价是渔夫/书虫/果匠的代码都要跟着传 site。不加：只能用命名空间偏移 `gid`（`nhentai` 用 `1<<50+id` 之类），零迁移但每个发请求的地方都要还原，埋雷。**我推荐加。**
2. **`androidx.work` 之外要不要加 XML 解析依赖**（`nl.adaptivity:xmlutil`）。不加就得手写正则解析 `multistatus`，多服务端前缀会让你查到怀疑人生。**我推荐加。**
3. **`favoriteSlot` 拆义做不做**。不做，收藏互转的「本地+网络同时存在」状态就存不下来，只能二选一。做了要动 `CommonOperations` 这段公共 UI，回归面变宽。**我推荐做，放在互转阶段单独一个迁移。**
4. **同步默认范围**。我建议：收藏/画廊/进度默认开，历史开（限 500 条），下载清单默认关，设置默认关。要不要更保守（全默认关、用户手动开）？
5. **`M0` 什么时候动**。它会碰 `core/data` 全部 DAO + `EhDB`，和渔夫的 hitomi 接入、书虫的阅读器改造有交叠。建议在第一批 hitomi 合进 main 之后**立刻**开始，让所有人先 rebase 一次，别在别人改到一半时掀桌子。

---

## 10. 已知待办（M0 落地后追加，2026-12-06）

M0（站点隔离，v24 复合主键）已合入 main。实施过程中发现、但按当时范围没做的：

| 待办 | 位置 | 什么时候做 |
|---|---|---|
| 下载索引只按 `gid` 存，别的站点也落盘下载后会串 | `download/DownloadManager.kt` `mAllInfoMap`（代码里留了 `TODO(数据层 M5)`） | M5 下载导出，和 `site:gid` 一起改签名 |
| nhentai 的历史/下载还在 `filesDir/nhentai/history.json` 和自己的目录里，没进库 | `nhentai/NhentaiHistory.kt`、`nhentai/NhentaiDownloads.kt` | 单独一次「JSON → Room」一次性导入工具，失败可回退 |
| 下载目录还原固定判 `eh`（现有目录只有 E 站格式） | `ui/settings/DownloadScreen.kt` | 别的站点也落盘下载时按来源判站 |
| 迁移失败走「隔离 + 空库顶上」，缺一个提示用户导入备份的 UI | `EhDB.migrationFailure` | 等设置页改版时接一个横幅，现在只有日志和高级设置的导入入口 |
| `SiteIsolationTest` 是设备侧测试，主机跑不了 | `app/src/androidTest/.../SiteIsolationTest.kt` | 有设备/CI 有 device lane 时跑，别指望 `testAndroidHostTest` 罩住它 |

**事实澄清（2026-12-06，质检升级验证后提出）**：「本地历史/收藏按关键词过滤」的入口不是漏的。历史页和收藏页顶栏的搜索框展开后直接回车，`HistoryScreen` 会走 `EhDB.searchHistory(site, keyword)` → `GALLERIES_FTS MATCH`，收藏页同理走 `searchLocalFav`；`SearchBarScreen` 的 `localSearch` 默认 true，建议列表走标签库而不是 `o:/p:/g:` 全局搜索。质检看到「跳 E 站」是点了建议列表里的条目（那些是全局搜索入口）。发现性确实一般，但这属于交互打磨，不是数据层缺口。
