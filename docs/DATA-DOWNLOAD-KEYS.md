# 下载表主键审计（2026-12-08）

结论先行：**书虫报的「`DownloadEntity` 是 GID 单列主键」在当前 main 上不成立。**
四张下载相关表早在 `24aa594`（站点隔离 M0，v23 → v24）就已经改成 `(SITE, GID)` 复合主键，
外键、join、组装全是复合的。**不需要迁移方案。**

书虫真正踩到的是另一件事：`DOWNLOADS.LABEL` 指向 `DOWNLOAD_LABELS.LABEL` 的外键，
标签不在表里时整条 insert 被拒，报 `FOREIGN KEY constraint failed`——他那个提交信息里自己也写了，
而且已经当场修掉（先写 `DownloadLabel` 再写下载行）。

## 一、四张表的实际结构

来源：`core/data/schemas/com.ehviewer.core.database.EhDatabase/27.json`（Room 编译期导出的权威 schema，
不是手抄的代码）。

| 表 | 主键 | 外键 |
| --- | --- | --- |
| `GALLERIES` | `(SITE, GID)` | — |
| `DOWNLOADS` | `(SITE, GID)` | → `GALLERIES(SITE, GID)`、→ `DOWNLOAD_LABELS(LABEL)` `ON DELETE SET NULL` |
| `DOWNLOAD_DIRNAME` | `(SITE, GID)` | — |
| `DOWNLOAD_ARTISTS` | `(SITE, GID, ARTIST)` | → `DOWNLOADS(SITE, GID)` `ON DELETE CASCADE` |
| `PROGRESS` | `(SITE, GID)` | → `GALLERIES(SITE, GID)` `ON DELETE CASCADE` |

`DOWNLOADS` 的列：`GID, STATE, LEGACY, TIME, LABEL, SITE, GID_TEXT`。
`GID_TEXT` 是 v27 给 picacg 加的过渡列（完整 id 超出 60 bit，`Long` 装不下），
**主键仍是 `(SITE, GID)` 的数字前缀**，两者并存，别把 `GID_TEXT` 当新主键。

## 二、为什么书虫会看成单列主键

`DownloadInfo.kt` 里有一段注释：

> 为什么不用 Room 的 `@Relation`：Room 2.8 的 `@Relation` 只支持**单列**外键
> （`parentColumn`/`entityColumn` 都是 `String`，没有数组形式）。

这段说的是 **`@Relation` 这个注解能力有限**，不是主键单列。正因为 `@Relation` 撑不住复合键，
`loadDownloadInfo()` 才改成「DAO 查扁平行 → 按 `(site, gid)` 手工组装」：

```kotlin
val artists = downloadsDao().allArtists().groupBy { it.site to it.gid }
val galleries = rows.groupBy { it.site }
    .flatMap { (site, group) -> galleryDao().listByGids(site, group.map { it.gid }) }
    .associateBy { it.site to it.gid }
```

join 用的就是 `(site, gid)`。配不到画廊的行会被丢掉并打日志
（`loadDownloadInfo: dropped N/M rows`）——这条日志本身也是「主键对不对」的观测点。

## 三、两站同 gid 的实际行为

书虫要的复现（两站同 gid 各插一行、读回来是不是只剩一行），设备侧测试已经覆盖：

`app/src/androidTest/kotlin/com/hippo/ehviewer/SiteIsolationTest.kt#downloadsResolveGalleryBySite`

```kotlin
db.galleryDao().upsert(gallery(SiteKey.EH, "E 站下载"))
db.galleryDao().upsert(gallery(SiteKey.HITOMI, "hitomi 下载"))
db.downloadsDao().upsert(DownloadEntity(gid = gid, state = 3, site = SiteKey.EH))
db.downloadsDao().upsert(DownloadEntity(gid = gid, state = 3, site = SiteKey.HITOMI))
…
val infos = db.loadDownloadInfo().associateBy { it.site }
assertEquals(setOf(SiteKey.EH, SiteKey.HITOMI), infos.keys)
```

**读回来是两行，不是一行**：标题、dirname、artists 三项都按站点各归各的。
`upsert` 走的是 `OnConflictStrategy`，两站的 `(SITE, GID)` 本来就不同行，不存在互相覆盖。

跑：

```
adb shell am instrument -w -e class com.hippo.ehviewer.SiteIsolationTest \
  moe.tarsin.ehviewer.pro.debug.test/androidx.test.runner.AndroidJUnitRunner
```

2026-12-08 在 emulator-5558 上实跑（分支 `feat/fav-webdav-ui`，主包与 test 包都是当前提交）：

```
com.hippo.ehviewer.SiteIsolationTest:....

Time: 0.851

OK (4 tests)
```

四条全过，包括 `downloadsResolveGalleryBySite`。

## 四、老库升级路径

`24aa594` 的 `Migration(23, 24)` 是手写的：

1. 建 `_new_DOWNLOADS` 等新表（带 `SITE`，复合主键）；
2. 搬数据：`SELECT …, 'eh' FROM DOWNLOADS WHERE EXISTS (SELECT 1 FROM GALLERIES WHERE …GID…)`
   ——旧数据全归 `'eh'`，孤儿行（画廊已不在）用 `EXISTS` 过滤掉，不阻塞迁移；
3. 删旧表、改名、重建索引。

迁移前整库备份到 `filesDir/migration-backup`（只留最近两份），失败不崩，
隔离坏库让空库顶上，`EhDB.migrationFailure` 记现场。

主机侧有 `app/src/test/.../Migration23to24Test`（真实 SQLite 5 条）：
空库迁移、非空库数据与归属、FTS rebuild 可搜、两站同 gid 共存、孤儿行不阻塞迁移，
每张表按 v24 schema 逐列核对列名/类型/非空/默认值/主键位次和外键定义。

**所以「老用户升级会不会丢下载记录」这条路也已经有测试了。**

## 五、这轮补的一条

新增 `core/data/src/androidHostTest/.../DownloadTableKeyTest.kt`（3 条），直接读 v27 schema json 断言：

- 四张下载表的**主键必须是 `(SITE, GID)`**（`DOWNLOAD_ARTISTS` 多一维 `ARTIST`），`GALLERIES` 同；
- `DOWNLOADS → GALLERIES`、`DOWNLOAD_ARTISTS → DOWNLOADS` 的外键**父列与子列都必须是 `(SITE, GID)`**；
- `DOWNLOADS` 必须有 `GID_TEXT` 列，且主键不包含它。

为什么要这条：改回单列主键**不会报编译错**，Room 只校验「实体与 schema 一致」，
不校验「这个主键设计合不合理」。真出了这种回归，表现是下载页悄悄少一本、进度串站，
现有测试里只有需要设备的 `SiteIsolationTest` 能抓到。这条放在 host 侧，跟着
`:core:data:testAndroidHostTest` 一起跑，不需要模拟器。

## 六、这条线剩下的真限制（不是 bug，是待办）

- **`@Relation` 用不了复合键**：`loadDownloadInfo()` 必须手工组装，新增下载相关聚合查询时
  要跟着这个模式走，别再退回 `@Relation`。
- **`DownloadManager` 的 gid 索引是 M5 TODO**：下载目录还原固定判 E 站
  （现有目录只有 E 站格式），多源头目录命名规则还没落地。这条在 `24aa594` 就标了，没动。
- **`downloadArtistDao().deleteByGid(site, gid)` 名字带 `deleteByGid` 但实际按 `(site, gid)`**：
  历史命名，行为是对的，改名字要动调用点，先留着。

## 七、`FOREIGN KEY constraint failed` 到底指哪条外键

`DOWNLOADS` 上有两条外键，**SQLite 对它们报的是同一句话**，所以光看报错分不出是哪条：

| 外键 | 触发条件 | 报错 |
| --- | --- | --- |
| `LABEL → DOWNLOAD_LABELS(LABEL)` | 标签还没写进 `DOWNLOAD_LABELS` | `FOREIGN KEY constraint failed` |
| `(SITE, GID) → GALLERIES(SITE, GID)` | 书不在 `GALLERIES` 里 | `FOREIGN KEY constraint failed`（同句） |

用 v27 的真实 DDL 在内存 SQLite 里逐条试（`PRAGMA foreign_keys=ON`，注意 UNIQUE 索引是
`indices` 里单独的 `createSql`，只执行 `createSql` 会得到一条误导性的
`foreign key mismatch - "DOWNLOADS" referencing "DOWNLOAD_LABELS"`）：

```
[1] 两站同 gid 各插一条 DOWNLOADS（LABEL=NULL）    → OK，两行都在 [('eh',990001),('hitomi',990001)]
[2] 同站同 gid 再插一次                            → UNIQUE constraint failed: DOWNLOADS.SITE, DOWNLOADS.GID
[3] 标签不在 DOWNLOAD_LABELS 里                    → FOREIGN KEY constraint failed
[4] 先把标签写进 DOWNLOAD_LABELS 再插同一行        → OK
[5] 书不在 GALLERIES 里                            → FOREIGN KEY constraint failed
```

**结论**：
- 主键确实是复合的（`[2]` 报的是 `UNIQUE ... SITE, GID`，`[1]` 两站同 gid 并存成功）；
- 书虫那条 `FOREIGN KEY constraint failed` 是 **`LABEL` 外键**——他的 seed 给下载行写了
  `标签A/标签B`，但没先把标签插进 `DOWNLOAD_LABELS`。他自己那个提交里也写了这句，
  并且已经修好（`seedDownloads` 现在先 `addDownloadLabel` 再灌下载行）。

**产品代码里补了一条诊断**（`EhDB.putDownloadInfo`）：写下载行失败时，先查标签在不在
`DOWNLOAD_LABELS`，在就报「下载记录的标签「X」不在标签列表里（写下载行之前先建标签）」，
否则报「所属画廊 (site:gid) 不在库中」。

**为什么不自动补标签**：悄悄建一个没人点过的标签会污染用户的标签列表，而且真出问题时
反而看不出是哪条数据坏了。写一句能定位的错，比猜着修好更有用。

真实用户路径上这条外键很难踩到（正常下载流程里书和标签都已在库），主要出现在
灌测试数据、导入他人数据库这类场景。

## 八、给书虫的回复口径

他 branch 上那次 `FOREIGN KEY constraint failed` 与他自己的判断一致：`LABEL` 外键，与主键无关。
他担心的「两站同 gid 互相覆盖」在当前 schema 下不会发生，`SiteIsolationTest` 有实证。
