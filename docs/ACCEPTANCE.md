# 很太之家 Pro 验收总表

> 唯一口径。一行一条功能，标「已验 / 代码有未验 / 没做 / 受账号限制」。
> 「已验」必须写清：谁验的 · 哪台机 · 证据在哪。
> 机型代号：5554=质检独占、5556=渔夫、5558=仓库、5560=书虫、iOS=果匠 macOS runner。
> 最后更新：2026-12-09 上午（main `80dce30` / 180669 / 1.15.605-SNAPSHOT；914 条测试：app 398 / core:common 301 / core:data 215）
> CI 状态：`80dce30` 的 CI 被并发取消（不算过），`632473e` 的 CI **failure 834s** —— `:app:lintRelease` 红在 `AutoSyncNotifier.kt:75 MissingPermission`（`runCatching` 挡不住 lint，要显式判 `POST_NOTIFICATIONS`）。Sync E2E / iOS 门禁都是 success。`Sync E2E`（48071674031）job 级 success，`PASS 22 / FAIL 0 / SKIP 4`（S13 跟 `SEED_GID_BASE` 走，已 PASS）。**Sync E2E 首次 job 级真绿**（run 48051690368，145s，`PASS 21 / FAIL 0 / SKIP 5`；seed 实测 `written=5 probe=(e2e-990001|1|10|-2|false)`）。gidBase 对齐 900001 后（d5acf98）`PASS 22 / FAIL 0 / SKIP 4`，S13 转 PASS。
> iOS 编译门禁（9ea2b7d）：**success**。

状态说明：
- ✅ **已验**：有设备/实拍证据，能指出文件
- 🟡 **代码有未验**：实现完成、单测在，缺设备实证
- ⛔ **受账号限制**：要真实账号才能验，目前没有
- ⬜ **没做**：还没实现

---

## 出包门禁（12-11 起）

出包前必跑，跑不过不出包：

```bash
bash tools/qa-smoke.sh -s <serial> --apk out/HentaiWorld-<版本>.apk
```

- 清单与判据：`docs/QA-SMOKE.md`，**10 步全绿**才算过；失败会把截图与 logcat 留在 `out/qa-smoke/<时间戳>/`
- 判据跟着 IA 走：抽屉结构、合并页、齿轮入口一变，脚本必须同步改——不改就是**假绿**
- 门禁别用 `connectedAndroidTest`：它会扫所有在线模拟器，会把别人的机位搞成 offline（12-11 晚发生过一次）

---

## 第一批 · 新内容源

| 功能 | 状态 | 谁验的 · 机位 · 证据 |
|---|---|---|
| hitomi 列表（最新/热门，日/周） | ✅ | 质检·5554·`qa-evidence/09-hitomi-popular-today.png`、`10-hitomi-popular-week.png` |
| hitomi 详情（页数/语言/标签/上传者） | ✅ | 质检·5554·`qa-evidence/11-detail-4380650.png` |
| hitomi 阅读（webp 直链 + Referer） | ✅ | 质检·5554·`qa-evidence/12-reader-p1.png`；`docs/HITOMI.md` |
| hitomi 阅读进度落库（PROGRESS + GALLERIES 最小行） | ✅ | 质检·5554·`docs/QA-MAIN-4DBD737-20261206.md`；`p-base.db`/`p-after.db`/`p-single.db` |
| hitomi 域名动态发现（`ltn.gold-usergeneratedcontent.net`） | ✅ | 渔夫·5556·`docs/HITOMI.md`;静态域名兜底可用 |
| hitomi 下载（整本页表 + pages.json + 断点） | ✅ | 书虫/质检·5554·`docs/MULTI-SOURCE-DOWNLOAD.md` §4.1；`files/download/4383994-…/pages.json` |
| hitomi 断网阅读（飞行模式） | ✅ | 书虫·5556·`docs/MULTI-SOURCE-DOWNLOAD.md` |
| 绅士漫画 htmanga 列表（最新 20 卡 + 分类切换） | ✅ | 质检·5554·`docs/QA-BATCH2-REGRESSION-20261206.md`（62P/18P/30P…、「同人誌·日語」切换） |
| htmanga 搜索（`chinese` 9 卡） | ✅ | 质检·5554·同上 |
| htmanga 详情（`3P · 同人誌／漢化` + 8 标签 + 上传者） | ✅ | 质检·5554·同上 |
| htmanga 阅读 + 进度 | ✅ | 质检·5554·同上（1/3→2/3、62P 本 1/62→2/62） |
| htmanga 下载（24P 整本 + pages.json） | ✅ | 质检·5554·`docs/QA-EB55B06-20261206.md`（`410306,'htmanga',STATE=3`） |
| picacg 登录闸门（未登录不发请求） | ✅ | 质检·5554·`docs/QA-BATCH2-REGRESSION-20261206.md` |
| picacg 账号页 + 内测假数据开关 | ✅ | 质检·5554·同上 |
| picacg 列表（6 本假数据 48/54/60/66/72/78P） | ✅ | 质检·5554·同上 |
| picacg 详情 + 章节（两话、各自进度） | ✅ | 质检·5554·同上（「读到 2 页/4 页」「读到 8 页/4 页」） |
| picacg 相关推荐卡片化 | ✅ | 渔夫·5556 + 质检·5554·`qa-evidence/picacg-ui/13-detail-related-cards.png` |
| picacg 真实登录 / 真实接口 | ⛔ | 没账号；`PicacgSession`/401 重放代码在 |
| picacg 按话下载落盘（只下第 2 话 → 目录只有 `02/`） | ✅ | 质检·5554·`docs/QA-DAD7B5A-20261207.md`（`02-第 2 话 後編/` 14 个文件，无 `01/`） |
| picacg 单话本落盘（`01/` + `chapterId: "1"`） | ✅ | 质检·5554·`docs/QA-567656B-20261207.md`（`01-…/` 14 文件，`chapterId:"1"`，详情页无章节区） |
| picacg 按话下载卡片页数（`1 話 · 12P` / `2 話 · 24P` / 删话回退） | ✅ | 质检·5554·`docs/QA-617D90C-20261207.md`（哔站抽屉 Downloads 入口已到位；只下第 2 话 → `1 話 · 12P`，加第 1 话 → `2 話 · 24P`，删第 2 话 → 立刻回 `1 話 · 12P`，盘上只剩 `01-`） |
| 禁漫 JM（原有，未动） | ✅ | 原著功能；质检·5554 抽查过详情/章节切换 |
| nhentai（原有，未动） | ✅ | 原著功能；质检·5554 无障碍 |

## 第二批 · 阅读器增强

| 功能 | 状态 | 谁验的 · 机位 · 证据 |
|---|---|---|
| 双页（RTL / LTR / coverAlone / 末屏单张） | ✅ | 质检·5554·`docs/QA-BATCH2-REGRESSION-20261206.md`（86 页→44 屏、1/86 封面单独） |
| 双页贴中线（`TwoPageGlue`，28% 最窄回退） | ✅ | 书虫·5560 + 质检·5554·`core:common` `TwoPageGlueTest` 10 条 |
| 双页末屏「下一話」浮层（按屏判边界 `lastPagerIndex`） | ✅ | 书虫·5560 + 质检·5554·`docs/QA-7F6B565-20261207.md`（末屏 `2/3` 出浮层→`1/3` 第二话） |
| RTL 竖条方向（点左缘翻页不跳话） | ✅ | 果匠·iOS + 质检·5554·`docs/QA-D0BEADE-20261207.md`（`2/3 → 3/3` 不跳话） |
| 章节表（`章節 · N 話 · 共 M 頁`，点行进对应话） | ✅ | 质检·5554·`docs/QA-7F6B565-20261207.md` |
| 自动衔接（末页等 2 秒进下一话） | ✅ | 质检·5554 用 `tools/reader-harness.sh` 四条全过：`fire→switch 1->2`、`cancel reason=碰屏`、`skip reason=已是最后一话`、`skip reason=设置已关`；证据 `docs/QA-567656B-20261207.md` |
| 自动翻页（5 秒一屏 / 点中间暂停 / 末屏停） | ✅ | 质检·5554·`docs/QA-BATCH2-REGRESSION-20261206.md`（46→50→52→54、停 30 秒不动） |
| 音量键翻页（工具栏可见时不翻，隐藏后翻） | ✅ | 质检·5554·同上（1/117→4/117、音量面板不出现） |
| 阅读模式切换（底栏点「阅读模式」→ 双页/条漫，立即生效） | ✅ | **更正**：曾判「改了不生效」，实际是我的 harness 快照把首次组合的模式固化了。书虫 `7e3fd33` 修正探针（`rememberUpdatedState`），四路探针 `state/stored/flow` 同步变 6、画面当场切双页、`settings` hash 不变；证据 `docs/READER-GESTURES.md` 与群内 `READER-MODE` 日志 |
| 点按区域（预设：左缘 +1 屏 / 右缘 −1 屏） | ✅ | 质检·5554·同上 |
| 点按区域（自定义 12%：x=162 落中区出菜单、页码不变） | ✅ | 质检·5554·同上 |
| 亮度自定义（竖滑 0.62、退出恢复、横竖屏保持） | ✅ | 质检·5554·同上 |
| 亮度跟随系统（滑块拖 0 显示「跟随系统」不黑屏） | ✅ | 质检·5554·同上 |
| 旧亮度迁移（`custom_brightness` → `reader_brightness`） | ✅ | 质检·5554·`qa-evidence/brightness-mig/` |

## 第三批 · 数据层

| 功能 | 状态 | 谁验的 · 机位 · 证据 |
|---|---|---|
| 本地收藏（E/nhentai/hitomi/htmanga 通用开关） | ✅ | 质检·5554·`docs/QA-FIX-5F40BE7-20261206.md`（`LOCAL_FAVORITES` 有行、列表心形同步） |
| 本地历史（按站点隔离） | ✅ | 质检·5554·`docs/QA-MAIN-4DBD737-20261206.md`（hitomi 不串 E 站） |
| 收藏按钮点不动（`IconToggleButton` / `shapes`） | ✅ 修复 | 质检·5554 定位 + 码匠 5f40be7；`docs/QA-FIX-5F40BE7-20261206.md` |
| 收藏后按钮文案读本地轴 | ✅ | 质检·5554·`docs/QA-MAIN-7F9F9BB-20261206.md`（`Local Favorites`、心形实心） |
| 收藏互转（本地↔网络 10 夹） | 🟡 | 规则 `FavoriteTransferTest` 9 条；设备要登录 E 站 → ⛔ |
| WebDAV 同步（推/拉/应用/摘要） | ✅ | 质检·5554·`docs/QA-MAIN-4DBD737-20261206.md` 起多轮（推 6/拉 6/应用 6） |
| WebDAV 冲突处理（`keepLocal`/`keepRemote`） | ✅ | 质检·5554·`docs/QA-9DAE337-20261207.md`（处理后行立刻消失、`pending=false`） |
| WebDAV 冲突收口不重现（A+C + reanchor + 去重） | ✅ | 质检·5554 + 仓库·5558·`qa-evidence/sync-conflict-resolved/`；`docs/QA-9DAE337-20261207.md` |
| WebDAV 日志补传（远端空/被删） | ✅ | 仓库·5558·`qa-evidence/sync-restore-own-log/`（「补传了本机日志」） |
| WebDAV 日志压实（>2000 条或 >4MB） | 🟡 | 仓库·5558 验过（3860→294）；质检这台的 `ops.jsonl` 只有十几条，验不出来 |
| WebDAV 并发一致性（同 slot 同推 / 落败方一轮收敛 / 同文件多写者） | 🟡 | 仓库·5554+5558·`qa-evidence/sync-concurrency/`；质检未复跑 |
| 下载页（E 站多源卡片 + 站点标签） | ✅ | 质检·5554·`docs/QA-C13C3B3-20261207.md`（`clinit: loaded 8 downloads`、7 张卡） |
| 下载页多话章节（`2 話 · 6P` + 章节表） | ✅ | 质检·5554·`docs/QA-7F6B565-20261207.md` |
| 下载页过滤兜底（失效标签回「全部」、ARTIST 不被误清） | ✅ | 质检·5554·`docs/QA-C13C3B3-20261207.md` + `docs/QA-7F6B565-20261207.md`（`label qa_artist 已不在库里，回「全部」`） |
| 下载页点卡片按站点进对应阅读器 | ✅ | 质检·5554·`docs/QA-MAIN-7F9F9BB-20261206.md`（picacg → 哔咔阅读器 + 需要登录提示） |
| 下载页缩略图按站点进对应详情 | 🟡 | 渔夫·5556·`qa-evidence/picacg-ui/24-thumb-to-picacg-detail.png`；质检这台被空页/无账号挡住 |
| CBZ 导出（Android `archive()`，STORED + ComicInfo 末尾） | ✅ | 质检·5554·`docs/QA-9DAE337-20261207.md`（58 条目、`methods [0]`、`testzip None`） |
| CBZ 导出（iOS STORED 写入器） | ✅ | 果匠·iOS·`docs/IOS-CBZ.md`（344419 B / 7 条目 / Python 复核） |
| 搜索栏多选导出 | ✅ | 质检·5554·`docs/QA-BATCH2-REGRESSION-20261206.md`（SAF 写出 `(2).cbz`） |
| 数据库导出（`VACUUM INTO`） | ✅ | 质检·5554·`docs/QA-617D90C-20261207.md`（instrument：`EXPORT ok size=139264 userVersion=27 stamped=27 rows=23`，与线上行数一致） |
| 数据库导入（整库替换 + 行数校验 + 回滚） | ✅ | 质检·5554（`23 → 17` 行、`GALLERIES 11→10 / HISTORY 12→7`、导入前备份 `import-1796650414720.db`、重启后仍 17） |
| 数据库导入版本闸门（更新的库被拒、线上库不动） | ✅ | 质检·5554（v99 备份被拒：`备份来自更新的版本（v99），当前 App 只支持到 v27`，之后 `counts` 仍是 17 行 / v27） |
| 迁移失败恢复（`user_version=99` 起来是空库 + `failed-<ts>/` + 设置页入口） | ✅ | 质检·5554·`qa-evidence/db-harness/02-migration-failure-entry.png`（进程活着；`failed-1796650524689/` 里 `eh.db`+`-wal`+`-shm`+`recovered.db`；新库 v27 空 0 行可用；设置页「迁移失败：导出旧库备份」+ 原因文案可见） |
| 导出取消再续（不留半截 `.cbz`、不出现 `xx (2).cbz`、能续、删目录后报「目录不可用」） | 🟡 | 质检·5554·`docs/QA-010C318-20261208.md`：取消/续跑/无重名/无半截 ✅（`CANCEL state=2`、`RESUME done=2`、`FINAL state=1`，目录两个 cbz）；**「删掉目标目录再导出」仍待验**——该用例显式要求 SAF tree uri（file:// 会自建目录），需要一次目录授权 |
| SIMPLE_TAGS 脏行（2 MB 反斜杠）不再崩同步 | ✅ 功能 / ⚠️ 日志缺 | 质检·5554·`docs/QA-E7038BE-20261208.md`：手工把基线库改成一行 2 MB 反斜杠 → 冷启动后 `max(length(SIMPLE_TAGS))` 从 2097152 变 189；再跑 `sync-e2e S01` **PASS 4/4**、`pushed=18 pulled=18 applied=18`、全文搜不到 `SQLiteBlobTooBigException`。⚠️ 但那行 `resetOversizedSimpleTags: 清掉 N 行` 日志三次都没出现（渔夫在查） |
| picacg 取图直链过期刷新 + 并发上限 | ✅ | 渔夫·`0c17cfc`：只有 401/403 回详情刷直链重放一次（500/404 不刷）；并发 3、队列 12、连续失败 3 次暂停自动重试、点「重试」清零 |
| 列表断网/空态文案 | ✅ | 书虫·`0c17cfc`·`docs/LIST-EMPTY-ERROR.md`（E/N/hitomi/htmanga 分别给「网络不可用」与「真的没有内容」两种文案） |
| 清单 `bytes` 截断校验（截断页不被当成功） | ✅ | 质检·5554·同上：先把书真下一次（让 store 预热）→ 第 1 页截到 800 字节、清单 `bytes=15020` → 阅读器 `W ChapterStore: page 1 size mismatch: recorded=15020 actual=800`，页面走兜底不渲染破图；另外 `backfilled 11 page size(s)` 说明老清单会按磁盘实际大小补 `bytes` |
| 同步 e2e 脚本（12 场景，可挂 CI） | ✅ | 仓库·`tools/sync-e2e.sh`；质检·5554 跑 `--only S01` PASS 4/4，双机场景由仓库在 5558 上跑 |
| iOS 阅读器异常路径（坏图/缺页/截断/清单坏） | ✅ | 果匠·iOS·`docs/IOS-READER-ERRORS.md`（71 条路由 ALIVE=71；四种场景截图 + 日志） |

## 第四批 · 细节

| 功能 | 状态 | 谁验的 · 机位 · 证据 |
|---|---|---|
| 换源重搜（E→H / E→N / E→漫，含降级提示） | ✅ | 质检·5554·`docs/QA-BATCH2-REGRESSION-20261206.md`（`female:` → nhentai 降级提示） |
| 相关推荐（E 站整行 8 张、nhentai 8 条、hitomi 8 条） | ✅ | 质检·5554·同上（`EhRelated: related for 4382389: 8`） |
| htmanga 相关推荐 | ✅ | 果匠·iOS·`docs/IOS-HTMANGA.md` |
| 搜索栏导出入口（多选态 `导出为归档文件`） | ✅ | 质检·5554·`docs/QA-BATCH2-REGRESSION-20261206.md` |
| 收藏页删除/编辑 | ✅ | 果匠·iOS·`out/favedit/` |
| 详情页返回原页（收藏页→详情→返回） | ✅ | 果匠·iOS·`out/favedit/` |
| 列表/历史卡片心形跟随 | ✅ | 质检·5554·`docs/QA-MAIN-7F9F9BB-20261206.md` |
| 抽屉下载徽标（有下载 → `N 下载中`；无下载 → 站点已完成总数；一条都没有 → 不显示） | 🟡 | 质检·5554·`docs/QA-580D021-20261208.md`：按 `DRAWER-BADGE` 日志判 ✅ —— `text=2 active=0` 基线 → 下载中连打 `text=1 下载中 active=1 total=3` → 下完 `text=3 active=0`；站点过滤也成立。**「全删 → text=null」下轮补**（要先验全选或逐本删） |

---

## 附：受账号限制的清单

| 功能 | 缺什么 |
|---|---|
| picacg 真实登录 / 真实接口 / 真实下载 / 按话下载全链路 | picacg 账号（或内测假数据开关） |
| E 站网络收藏夹（10 夹读写） | E-Hentai 账号 |
| nhentai 网络收藏 | nhentai API 未接 |
| 收藏互转设备链路 | E 站账号 |
| iOS 真账号收藏链路 | E 站账号 |

## 附：已知未修的坑

| 问题 | 状态 |
|---|---|
| **iOS 在 main 上编不过（`e7038be`）** | **已修**（果匠 `4e28070`：`String.format` → `padStart`）。`0c17cfc` 的 iOS 门禁转绿。机制有效——Android CI 绿、只有 iOS 门禁抓得住这类 commonMain 用 JVM 专属 API 的问题 |
| `resetOversizedSimpleTags` 没打日志 | 功能有效（库证明），但那行 `清掉 N 行超长标签` 三次实验都没出现；同一次启动里 `EhDB` 的其它日志正常，建议渔夫查 `cleared` 是否真是 0 |
| 下载页多选长按进不去选择态 | **已修**（渔夫 `72de946`）：根因不是注入，是卡片「外层 CrystalCard + 内层封面 Card」两个可点区域，长按落在封面时被内层消费。现在封面也接 `combinedClickable`，这轮三条日志链都干净 |
| **下载页 FAB「开始/暂停」对非 E 站无效** | **已修 ✅**（`80dce30`）：`DownloadService.kt:158` 改成对称的 `getStringArrayListExtra`。质检·5554 实证：删掉第 2 话 6 页后多选点「开始」，`02-第 2 话 後編` 从 7 项涨回 13 项，logcat 无 `range_keys`/`ClassCastException`。hitomi 侧因记录被对账删除、卡片是残留而没验到（同一 Service 路径） |`DownloadsScreen.kt:973/978` 调的是 `LongArray` 重载，而 `DownloadManager.kt:338/472` 两个重载都写死 `getDownloadInfo(SiteKey.EH, it)` → picacg/hitomi/htmanga 的条目查不到 → `mapNotNull` 滤成空表，点「开始」「暂停」什么都不发生（只剩 `Background started FGS: act=start_range`）。`CommonOperations.kt:132` 的续传入口已按站点逐本修过，FAB 这两处漏了 |
| **`finished` 不落库 → 「已暂停」永不出现** | **部分修好**（`9ea2b7d`）：对账按目录重算 `existing=18` 生效、卡片能显示 `Paused`；但①第一次进下载页仍是 Idle（对账结果不触发卡片重组，退出再进才对）②文案里没有 `18/24` |`DOWNLOADS` 表只有 GID/STATE/LEGACY/TIME/LABEL/SITE/GID_TEXT，没有 finished 列，`DownloadEntity.finished` 默认 0；重启组装 `DownloadInfo` 时恒为 0，`DownloadCard.kt:129` 的 `finished > 0 && finished < pages` 永远不成立。实测：磁盘 18/24 页、杀进程重启，卡片显示 `Idle` 而不是 `Paused` |
| **孤儿下载记录 → 启动必崩** | **已修**（`9ea2b7d`）：`forEachSnapshot` 遍历快照 + `reconcileOne` 包 `runCatching`。实测 6 条孤儿一次清完、`reconciled 6 本`、crash buffer 干净 |外部删掉下载目录（文件管理器清存储）后启动：`reconcile … chapters=0 diskPages=0 action=DropRecord` → `DownloadManager.deleteDownload` 在遍历中改集合 → `ConcurrentModificationException`（`DownloadPageReconcile.kt:61`），每启动崩一次、删掉一条孤儿才前进。本轮连崩 3 次（`htmanga:410306`、`hitomi:4383994`）。修法：遍历前 `toList()` 快照，或 DropRecord 收集后循环外统一删 |
| **向导根目录不存在时提示语说反** | **已修**（`9ea2b7d`）：四态文案。实测 ①`根目录可写` ③`根目录还不存在，首次同步会自动创建` ④`这一级目录不存在、也建不出来：父目录不存在：/ehviewer-pro…这个地址直接同步会失败`；②（在但不可写）缺权限模型未验 |`SyncTestConnection.kt:78` 已经算出「（根目录还不存在，同步时会建）」，但不是显示用的 `message`；末尾 `message = if (writable) 可写 else 不可写（检查目录权限）` 把它盖掉。实测 404 根目录显示「连接正常，但根目录不可写（检查目录权限）」 |
| 下载页删话后卡片 P 自动纠正 | ✅ | 质检·5554·`docs/QA-580D021-20261208.md`（详情页删第 2 话 → `syncPageTotal … action=WriteBack`、`deleteChapter …/2: left=1`，盘上只剩 `01-`，卡片随刷新变） |
| 下载页多选态（封面长按 → 已选 N → 全选 → 退出 → FAB 动作） | ✅ | 质检·5554·`docs/QA-72DE946-20261208.md`：`DownloadSelection` 日志三条链 —— 列表 `select … how=longPress mode=list count=0->1`、网格 `mode=grid`、`toggle … count=1->2`、`exit reason=topBarExit count=8`；全选 `state count=8`（界面「已选 8」）；FAB 展开六个动作（截图 `qa-evidence/dl-sel1.png`）。渔夫诊断成立：封面内层 Card 吃了长按 |
| 同步向导（填地址 → 测试连接 → 首次同步 → 完成页） | ✅ | 质检·5554·同上：`连接正常，根目录可写（3197 ms）` → `第 3/3 步 · 完成` / `推 1 条、拉 132 条、合并 113 条`；之后 `deviceId=262d865a…`、`lastSyncAt=2026-12-08 14:13`、`maxSeq=24305`（`SyncHarnessTest#dumpLog`）。「未测试时下一步禁用」由 `SyncWizardStateTest` 覆盖，设备只验正向 |
| 同步向导「根目录不存在」判成功 | 🟡 | 质检·5554·`docs/QA-DDF2D3E-20261208.md` §二：`pm clear` + Guest mode，填 `http://10.0.2.2:18096/qa-root-xyz`（PROPFIND 404）→ **判成功**、「下一步」可用 ✅；对照 `http://10.0.2.2:18096` → `根目录可写`。**但提示语是「根目录不可写（检查目录权限）」，不是「同步时会自动建」**（`probe()` 那句被末尾 message 覆盖），会误导用户去改权限 → 见坑表 |
| 多话本暂停/继续（§15 四步） | 🟡 1/4 | 质检·5554·`docs/QA-DDF2D3E-20261208.md` §一：②「全下完再点下载 = 已完成」✅（`STATE=3(FINISH)`、TIME 与文件 mtime 全未变、无重下）；①③④ 被两个 bug 堵死——下载页 FAB「开始/暂停」对非 E 站无效、`finished` 不落库导致重启恒显示 Idle 而非已暂停 |
| 预览包节流（一天最多一个 + 只留最近 5 个） | ✅ | 质检·`run 48001931060`·`docs/QA-72DE946-20261208.md`：`今天（UTC 2026-12-08）已有的预览包：4 个总量，当天首个=v1.15.528-preview` → `::notice::今天已经发过…跳过`，Release 列表没多出 `v1.15.544-preview`；修剪 `现有 preview 发布 4 个，保留最近 5 个 / 没有需要清理的` |
| 下载开始后返回列表：主线程卡 1–1.5 秒、整屏空白（顶栏都没了），抽屉打不开 | **已修**（渔夫 `afe795d`：`store()`/`DownloadDirs.warm` 挪进 IO，一次读完各话页数）。本轮复验：同一步操作抽屉 1.2s 就能打开，卡顿消失 |
| 徽标「N 下载中」验不出来 | 假数据下载 <1s，比「点下载→返回→开抽屉」还快。需要一行 `DRAWER-BADGE: text=… active=… total=…` 日志，或用联网慢源验 |
| Release 缺签名 | **已闭环**：`580d021` 上自动跑出 `v1.15.499-preview`（README 首行写明不能覆盖原版、四个 ABI 附件、versionName `1.15.499-SNAPSHOT` 与本地一致、正式链 skipped）。已改成 `--prerelease`，不再抢 Latest。正式包仍等原版 keystore |
| `READER-HARNESS` 快照报旧值（把首次组合的 `effectiveReadingMode` 固化成普通 val） | 已修（书虫 `7e3fd33`，`rememberUpdatedState` + `pagerState.pageCount`）。以后 `STATE ... mode=` 与同一时刻 `READER-MODE: state=` 不一致时，先怀疑快照 |
| 导出取消再续的 instrument 入口仍要一次性 SAF 授权 | 本轮确认 1f4b911 上**没有**「不传 uri 退化写 `getExternalFilesDir/export-test/`」的入口（`ExportHarnessTest` 仍只认 `-e uri`，默认 Download 树，未授权即 `SecurityException`） |
| Release 自动发布跑不起来 | 版本解析已修（CI 实测 `resolved releaseVersion=1.15.468`，与本地一致）；缺签名这条已按码匠拍板改成**预览链**：`mode=preview` → 四个 ABI 用 debug 签名出包 → 发 `v<version>-preview`（标题带 preview、正文写明不能覆盖原版）。仓库仍然 0 secret / 0 variable，正式包要等原版 keystore。分支上 dispatch 已验证：prepare ✅、四个 preview-build 起跑、正式 build/package/publish 正确 skipped |
| **Sync E2E 是假绿（job failure 被 `continue-on-error` 盖成 run success）** | **已真绿**（554572c）。四层修完：①checkout 补 `fetch-depth: 0`（`git rev-list` 128 → 配置缓存存盘失败）②Enable KVM + `disable-linux-hw-accel: false`（`-accel off` 被新版 emulator 拒绝、600s boot 超时）③退出码落地文件（sh 无 `PIPESTATUS`）④逻辑收进 `tools/sync-e2e-ci.sh`（runner 逐行 `sh -c`，变量不跨行、多行 `{}` 块被拆散）。**job 级 success 145s，`PASS 21 / FAIL 0 / SKIP 5`**，seed `written=5 probe=(e2e-990001\|1\|10\|-2\|false)`。S13 的 gid 对齐（`gidBase 900001`，`d5acf98`）后 `PASS 22 / FAIL 0 / SKIP 4`。`continue-on-error` 暂不删（码匠口径：累计 8~10 次 job 级 success 再改阻断） |
| 迁移失败时 `recovered.db` 要 App 版本不低于它才能导回 | 刻意如此，文档已写 |
| Keychain 条目不随 iCloud 同步 | iOS 已知限制 |
| iPad 分享 popover 锚点只保 iPhone 不崩 | 等真机 |
