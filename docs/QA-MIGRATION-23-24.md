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

## 七、CI（run 47558279923）：签名那步修好了，但构建步骤红在两个别的原因

签名修复**生效**：

```
✓ Detect signing secrets
- Restore original signing for trusted builds      ← 无 secrets 时跳过，不再挂
X Check, test, lint and build                      ← 真跑起来了，跑了 10m49s
```

`Check, test, lint and build` 失败（15m34s 整体失败），两个原因：

### 7.1 `:app:lintRelease` 6 个 lint error（代码问题）

```
app/src/main/kotlin/com/hippo/ehviewer/ui/screen/UpdateScreen.kt:148
  Error: Reading locale in a non-observable way in a composable function [NonObservableLocale]
app/src/main/kotlin/com/hippo/ehviewer/ui/settings/LogScreen.kt:182 / 229 / 248 / 256 / 269
  Error: Querying resource values using LocalContext.current is not configuration-aware
  [LocalContextGetResourceValueCall]
```

共 6 errors / 72 warnings / 14 hints，全文在 `qa-evidence/ci-artifacts/app/build/reports/lint-results-release.txt`（从 CI 的 verification-reports artifact 拉的）。
修法：`Locale.getDefault()` 换 `LocalLocale.current.platformLocale`；`LocalContext.current.resources.getString(...)` 换 `LocalResources.current`/`stringResource`。

### 7.2 配置缓存阶段 `git` 退出 128（版本号基准提交不在远端）

```
Configuration cache problems found in this build.
- Build file 'app/build.gradle.kts': failed to compute value with custom source
  'ProcessOutputValueSource' (output of the external process 'git'):
  Process 'command 'git'' finished with non-zero exit value 128
```

`app/build.gradle.kts` 用 `git rev-list --count e32f0d6..HEAD` 算 versionCode。
`e32f0d6` 这个对象**只在本地存在**（`git branch -r --contains e32f0d6` 为空），CI 上 `git rev-list` 直接 128 → 配置缓存报错 → 整个构建失败。
修法二选一：把 `e32f0d6` 所在历史推到远端；或 CI 传 `-PciBuild`（`app/build.gradle.kts` 里有这个开关，传了就不查 git、用固定值）。

> 注意：`runCatching{}.getOrDefault(0)` 挡不住这个错误——它是配置缓存对 provider 的求值失败，不是普通异常。

## 八、FTS 的验证口径（说明白）

数据库层逐项验证通过（中文整词 `巨乳`、前缀 `中文*`、整串、join 取标题都对，见第四节）。
App 层这轮没走到本地搜索：历史页/收藏页顶栏的搜索框接的是**全局搜索**（输入后弹出 `o:/p:/g:` 建议并跳 E 站结果），不是本地 FTS 过滤。
代码里 `HistoryScreen.kt:87` 确实调 `EhDB.searchHistory(keyword)`（走 `GALLERIES_FTS MATCH`），但没找到能触发它的独立入口。
即：**迁移后的 FTS 数据是好的，UI 上暂时没有可点的本地搜索入口**——要仓库确认这是设计如此还是漏了入口。


## 九、复现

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
