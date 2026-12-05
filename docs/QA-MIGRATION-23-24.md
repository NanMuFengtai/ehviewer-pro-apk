# 数据库 v23 → v24 真机升级验证（2026-12-06）

> 被测：`origin/main` @ `d2f1e82`（含数据层 M0、阅读方向修复、双页映射、iOS H 站接入）。
> 旧包：`180127 / 1.15.63-SNAPSHOT`（DB v23）；新包：`180139 / 1.15.75-SNAPSHOT`（DB v24）。
> 设备：AVD `qa-20261206`（android-34 google_apis x86_64，emulator-5554），**覆盖安装保留数据**，不卸载。
> 证据：`D:\dev\EhViewerPro-qa\qa-evidence\`（截图 + 升级前/后数据库导出）。

## 结论

**升级成功，无崩溃，数据零丢失，FTS 迁移后中文可搜。**

## 一、升级前基线（v23）

原 AVD 里只有一个游客会话、没有落过任何数据，直接升级等于没验。所以先往旧库里造了一批结构化数据（直接写 SQLite，字段按 v23 建表语句来；其中 `THUMB` 用的是假 URL `th101` 之类），再让旧版读一遍确认有效：

| 表 | 行数 |
| --- | --- |
| GALLERIES | 3（两条中文标题、一条英文） |
| HISTORY | 2 |
| LOCAL_FAVORITES | 1 |
| DOWNLOADS | 1（+ DOWNLOAD_DIRNAME 1 / DOWNLOAD_ARTISTS 1） |
| PROGRESS | 1 |
| GALLERIES_FTS | 3 |

旧版界面确认：历史页出现「中文测试画廊一 / 中文测试画廊二 巨乳」两条（截图 `25-before-history.png`）。

升级前活库：`qa-evidence/db-pre-upgrade/eh.db`，`pragma user_version = 23`。

## 二、升级后（v24）

`adb install -r app-universal-debug.apk` → 启动 → 无 `AndroidRuntime` 崩溃，前台正常。

| 检查项 | 结果 |
| --- | --- |
| `pragma user_version` | **24** |
| GALLERIES | 3（不变） |
| HISTORY | 2 |
| LOCAL_FAVORITES | 1 |
| DOWNLOADS | 1 |
| DOWNLOAD_DIRNAME / DOWNLOAD_ARTISTS | 1 / 1 |
| PROGRESS | 1 |
| GALLERIES_FTS | 3 |
| 迁移备份 | `files/migration-backup/v23-1796498233128/` 已生成 |

## 三、SITE 归属与复合主键

七张表逐一查 `distinct SITE`，全部是 `eh`：

```
GALLERIES [('eh',)]   HISTORY [('eh',)]   LOCAL_FAVORITES [('eh',)]
DOWNLOADS [('eh',)]   DOWNLOAD_DIRNAME [('eh',)]   DOWNLOAD_ARTISTS [('eh',)]
PROGRESS [('eh',)]
```

主键位次（`pragma table_info` 的 pk 列）：`GALLERIES / HISTORY / DOWNLOADS` 均为 **SITE(1), GID(2)**。
`GALLERIES` 列末尾新增 `SITE`，`DOWNLOADS` 列末尾新增 `SITE`。

数据本身没变形：

```
('eh', 101, '中文测试画廊一', 20)
('eh', 102, '中文测试画廊二 巨乳', 30)
('eh', 103, 'English Sample Gallery', 15)
```

## 四、FTS（仓库专门盯的坑）

迁移后 FTS 各种检索都活（docid 因为新表重插变为 1/2/3，join 走 rowid 不受影响）：

```
MATCH 'sample'            -> [(3,)]
MATCH '中文*'              -> [(1,), (2,)]
MATCH '巨乳'               -> [(2,)]
MATCH '中文测试画廊二 巨乳'     -> [(2,)]
join: ('eh', 102, '中文测试画廊二 巨乳')
```

界面侧：历史 2 条、本地收藏 1 条（English Sample Gallery）、下载 1 个任务（Idle）都在。

## 五、日志里那 4 条 `RealImageLoader: IllegalStateException: Check failed`

时间 03:18:29–03:18:40，出现在我造的假数据上——那三条画廊的 `THUMB` 是我填的假值 `th101/th102/th103`，图片加载器拿不到真图就报解码检查失败。**不是迁移或产品问题**，真数据不会有这个。除此之外全程没有 `AndroidRuntime` 异常、没有 Room/SQLite 迁移报错。

## 六、hitomi 回归（新包，RTL 口径）

- 切 H 站列表：正常出卡（可见 9 行，滚动计 25）。
- 详情 4380650：18 頁 / 作者 fei / english / doujinshi。
- 阅读器：`1/18` → **向右滑（150→950）→ `2/18`** → **点左缘 → `3/18`**，与渔夫修复分支的口径一致。

## 七、CI（run 47558279923）

签名那步的修复生效：

```
✓ Detect signing secrets
- Restore original signing for trusted builds      ← 无 secrets 时跳过，不再挂
* Check, test, lint and build                      ← 真跑起来了
```

前面几步（Rust format/测试/Clippy、verification 工具、架构检查）全绿。

## 八、复现

```powershell
# 1) 旧包装好、造数据（本次用 SQLite 直写，字段见 v23 建表语句）
# 2) 拉活库做基线
adb -s emulator-5554 exec-out run-as moe.tarsin.ehviewer.pro.debug cat databases/eh.db > before.db
# 3) 覆盖升级（保留数据）
adb -s emulator-5554 install -r app-universal-debug.apk
adb -s emulator-5554 shell am start -n moe.tarsin.ehviewer.pro.debug/com.hippo.ehviewer.ui.MainActivity
# 4) 拉升级后库核对
adb -s emulator-5554 exec-out run-as moe.tarsin.ehviewer.pro.debug cat databases/eh.db > after.db
```

模拟器 `emulator-5554` 保持在 v24 + 这批数据的状态，仓库可以直接拿去跑 `SiteIsolationTest`。
