# 换包名之后的数据迁移（2026-12-10）

## 一、为什么会丢

新 App（HentaiWorld，`com.nmft.hentaiworld.app`）与旧版（`moe.tarsin.ehviewer.pro`）
**applicationId 不同 → `/data/data/<包名>/` 整个目录不同**。旧版的收藏、历史、下载记录、
阅读进度、下载目录里的文件，新版一个都看不到。

系统层面没有「跨包名搬数据」的通用办法。能走的路只有一条：
**旧版设置里「导出数据库」→ 新版「整库导入」**。

## 二、迁移链覆盖到哪

当前 `EhDatabase` 版本 27。注册的迁移：

| 方式 | 范围 |
|---|---|
| 自动迁移（Room 生成） | 4→5→…→23 全覆盖，其中 4→5、6→7、9→10、10→11、11→12、12→13、13→14、18→19、20→21、21→22 带 spec |
| 手写迁移 | 17→18、23→24、24→25、25→26、26→27 |

所以 **v4 以上的库都能升到 v27**。v23 之前的手写段只有 17→18，其余靠自动迁移。

`DbImportGuard.check` 的策略和这条链配套：

- 候选版本 **> 当前** → 拒绝（旧 App 不认识新表，导进去只会丢数据）；
- 候选版本 **≤ 当前** → 放行，交给 Room 迁移链升上来；
- 读不出（0 或负）→ 拒绝，这种文件多半不是本 App 导出的。

## 三、这轮修的一个真 bug：孤儿画师行会跟着迁进新表

`MIGRATION_23_24_STATEMENTS` 里，子表搬数据时用 `EXISTS` 过滤孤儿行（书被删了、
下载记录还在——老用户常见）。但 `_new_DOWNLOAD_ARTISTS` 那条写错了：

```sql
-- 错的：查的是旧 DOWNLOADS，它自己就含孤儿，等于没过滤
WHERE EXISTS (SELECT 1 FROM `DOWNLOADS` WHERE `DOWNLOADS`.`GID` = `DOWNLOAD_ARTISTS`.`GID`)

-- 对的：查已经按 GALLERIES 过滤过的 _new_DOWNLOADS
WHERE EXISTS (SELECT 1 FROM `_new_DOWNLOADS` WHERE `_new_DOWNLOADS`.`GID` = `DOWNLOAD_ARTISTS`.`GID`)
```

影响：从 v23 及更早的库升上来的用户，如果曾经删过书、下载记录还留着，
**孤儿画师行会迁进新表**，迁移结束后 `PRAGMA foreign_key_check` 报违规。
表现是下载页偶尔出现「有画师没书」的记录，而且外键校验不干净。

修的是迁移语句本身。已经升到 v24 的用户不会再跑这段，只有**还没升级的**才走到——
所以改它是安全的。

**怎么发现的**：写「v23 整条链升到 v27」的测试时，断言 `DOWNLOAD_DIRNAME` / `DOWNLOAD_ARTISTS` /
`PROGRESS` / `DOWNLOAD_ARTISTS` 的孤儿都要被清掉，前三个过了、画师那条红了。

**证伪过**：把 SQL 改回旧写法，`孤儿子表行被过滤而不是让整个迁移失败` 立刻 FAILED；还原即过。

## 四、验证

### hostTest：`ImportChainMigrationTest`（4 条）

在真实 SQLite 里用 v23 的 schema 造库，按顺序跑 23→24→25→26→27 四条手写迁移：

| 用例 | 断言 |
|---|---|
| v23 库整条链升到 v27，四张表的数据都在 | GALLERIES 3 / DOWNLOADS 2（孤儿被滤）/ HISTORY 2 / LOCAL_FAVORITES 2 / PROGRESS 2 / DIRNAME 1 / ARTISTS 1，全部 `SITE='eh'` |
| 超长 SIMPLE_TAGS 不阻塞迁移，内容原样保留 | 2 MB 反斜杠列原样保留、`user_version` 到 27 |
| 孤儿子表行被过滤而不是让整个迁移失败 | DIRNAME/ARTISTS/PROGRESS 的 GID=999 全部清掉，正经数据一条不少 |
| 迁移后 schema 与 v27 完全一致 | 逐表比对 DDL，`PRAGMA foreign_key_check` 为 0 |

自动迁移那一段（4→23）不在这里测：它的 SQL 是 Room 编译期生成的，测试里拿不到。
那一段靠设备上的真导入覆盖。

### 设备上的真导入

夹具：Python 按 `23.json` 的 DDL 造一份 2.17 MB 的旧库（3 本画廊、含孤儿下载/孤儿画师/
孤儿进度、一行 2 MB 脏 `SIMPLE_TAGS`、`user_version=23`），push 到设备后用
`DatabaseHarnessTest#importDb` 导入，再重启 App 让 Room 跑迁移链。

**导入前（旧库 v23）**：

```
IMPORT candidate userVersion=23
  detail={GALLERIES=3, PROGRESS=3, DOWNLOAD_LABELS=1, HISTORY=2, LOCAL_FAVORITES=2}
IMPORT ok schema=23 rows=11 backup=…/migration-backup/import-….db
```

**重启后（Room 跑完迁移链）**：

```
COUNTS userVersion=27 rows=11
  detail={GALLERIES=3, PROGRESS=2, DOWNLOAD_LABELS=1, HISTORY=2, QUICK_SEARCH=0, LOCAL_FAVORITES=3}
```

对得上，逐条解释：

| 表 | 前 | 后 | 为什么 |
|---|---|---|---|
| GALLERIES | 3 | 3 | 一本不少 |
| PROGRESS | 3 | **2** | 孤儿（书已删）那一行被 `EXISTS` 过滤掉 |
| DOWNLOAD_LABELS | 1 | 1 | |
| HISTORY | 2 | 2 | |
| LOCAL_FAVORITES | 2 | **3** | 见下 |

**`LOCAL_FAVORITES` 多一行不是 bug，是迁移在按设计修数据**：

v24 及以前 `FAVORITE_SLOT = -1` 表示「**只在本地收藏**」，`-2` 才是「无」。
v25 把这两件事拆开（因为「本地也收了、网络夹 3 也收了」以前存不下来），迁移顺手修两种脏数据：

1. 槽位 `-1` 但本地表没行 → **补一行**（TIME 记 0，迁移时确实不知道当初什么时候收藏的）；
2. 本地表有行但槽位 `-1` → 标记置 1 后把槽位归成 `-2`。

设备夹具里三本都是 `-1`（都算本地收藏），原本表里只有 100、300 → **补上 200**，所以 3 行。
这是对的。

**这条是迁移验收最容易误判的地方**：把 `-1` 当成「未收藏」，就会以为「怎么凭空多出收藏」。
判断依据看 `FAVORITE_SLOT` 的语义随版本变了，不是数据坏了。

另外设备上还看到 `resetOversizedSimpleTags: 命中 1 行` —— 那行 2 MB 脏标签是迁移**之后**由
App 启动清理的，迁移本身原样带着它过来了（迁移不该去动业务数据）。

### 新包名 App ← 旧包名导出的库（12-10 夜补验）

上一轮只验了「同一个 App 导入」（旧包名编出来的包），「旧包名导出 → 新包名导入」这一步
当时在等 HentaiWorld 的新包。12-10 夜新包出来后补上了。

设备上两个 App 同时装着：旧包 `moe.tarsin.ehviewer.pro.debug`（1.15.595-SNAPSHOT，库 v27）
和新包 `com.nmft.hentaiworld.app.debug`（1.0.29-SNAPSHOT，`pm uninstall` 后重装，空库）。
流程完全走用户那条路：

```
旧包 exportDb          → /sdcard/Android/data/moe.tarsin.ehviewer.pro.debug/files/db-export/oldpkg-export.db
adb pull + push        → /data/local/tmp/oldpkg-export.db
新包 importDb          → 整库替换
force-stop + 冷启动    → Room 打开、跑任何该跑的迁移
新包 counts + foreignCheck
```

**① 旧包导出（v27，真实使用数据）**

```
EXPORT ok size=147456 userVersion=27 stamped=27 rows=16
  detail={GALLERIES=7, PROGRESS=2, DOWNLOAD_LABELS=1, HISTORY=6}
```

**② 新包导入前是空库**

```
COUNTS size=12288 userVersion=27 rows=0 detail={全部 0}
```

**③ 新包导入 + 冷启动后**

```
IMPORT candidate userVersion=27 detail={GALLERIES=7, PROGRESS=2, DOWNLOAD_LABELS=1, HISTORY=6}
IMPORT ok schema=27 rows=16 backup=…/files/migration-backup/import-1796905344224.db

COUNTS   size=147456 userVersion=27 rows=16
  detail={GALLERIES=7, PROGRESS=2, DOWNLOAD_LABELS=1, HISTORY=6, QUICK_SEARCH=0, LOCAL_FAVORITES=0}
FKCHECK  violations=0 sample=[]
INTEGRITY result=ok
```

四张表条数与旧包**一字不差**，`user_version=27`，外键违规 0，`integrity_check=ok`。
`GALLERIES` 里是真实内容（E 站那本 `[M] Lucilla 高解析`、哔咔那本、hitomi 的种子本都在），
不是「行数对得上但内容是空的」。

**④ 顺手把最老的那条路也走了一遍**：同一台新包再导一次 v23 夹具（2.17 MB、含孤儿行和
一行 2 MB 脏 `SIMPLE_TAGS`）：

```
IMPORT candidate userVersion=23 detail={GALLERIES=3, PROGRESS=3, DOWNLOAD_LABELS=1, HISTORY=2, LOCAL_FAVORITES=2}
冷启动后 COUNTS userVersion=27 detail={GALLERIES=3, PROGRESS=2, DOWNLOAD_LABELS=1, HISTORY=2, LOCAL_FAVORITES=3}
FKCHECK violations=0 / INTEGRITY ok
EhDB: resetOversizedSimpleTags: 命中 1 行（阈值 65536 字节），已清成 NULL
```

也就是 23→24→25→26→27 整条链在**新包名**里照样跑通，孤儿进度被过滤（3→2）、
`-1` 槽位按设计补出第三行收藏、脏标签被启动清理。

**一条环境坑**：`DatabaseHarnessTest` 只在 `debug` 变体里有（`testBuildType` 默认 debug），
所以上面这轮跑的是新包的 `.debug` 变体。库格式、包路径、迁移链与变体无关，
唯一差别是包名多了 `.debug` 后缀——正式包那一条见下。

### 正式包（`out/HentaiWorld-1.0.31-10031.apk`）走用户那条路

harness 那套在正式变体上用不了：`testBuildType` 一改成 `release`，AGP 就会给 androidTest
做 R8 minify，`androidx.tracing.Trace` 被剔掉、runner 一起来就 `NoClassDefFoundError`
（补依赖、加 keep、加 `-dontwarn` 都试过，是 AGP 把测试包和被测包一起 minify 的副作用）。
所以正式包这一轮**走真 UI**，和用户点的完全一样：

1. `adb push` 到 `/sdcard/Download/oldpkg-export.db`；
2. 设置 → 高级 → 导入数据（Import data）→ 系统文件选择器 → 下载 → 选文件；
3. 候选信息对话框：**「来自 v27 的备份 / 共 16 条记录」**（和旧包导出的一模一样）；
4. 点「导入并重启」：

```
EhDB: importDB: schema v27, candidate={GALLERIES=7, PROGRESS=2, DOWNLOAD_LABELS=1, HISTORY=6, …},
      imported=16 rows, backup=/data/user/0/com.nmft.hentaiworld.app/files/migration-backup/import-1796906392895.db
```

5. 起来之后再从 App 里「导出数据库到下载目录」，把导出的库 `adb pull` 回来，在宿主机用
   SQLite 逐表比对（这套不依赖 harness，也不依赖 `run-as`）：

| | 旧包导出 | 正式包导入后再导出 |
|---|---|---|
| 文件大小 | 147,456 B | 147,456 B（144 KB 显示值） |
| `user_version` | 27 | 27 |
| 七张表合计行数 | 16 | 16 |
| GALLERIES / PROGRESS / DOWNLOAD_LABELS / HISTORY | 7 / 2 / 1 / 6 | 7 / 2 / 1 / 6 |
| `PRAGMA foreign_key_check` | 0 条 | 0 条 |
| `PRAGMA integrity_check` | ok | ok |

再把两边**每一张表的内容**做哈希比对（19 张表，含 `GALLERIES_FTS` 那套 FTS 影子表）：

```
SAME  DOWNLOADS / DOWNLOAD_ARTISTS / DOWNLOAD_DIRNAME / DOWNLOAD_LABELS / FILTER
SAME  GALLERIES / GALLERIES_FTS(+docsize/segdir/segments/stat) / HISTORY / PROGRESS
SAME  LOCAL_FAVORITES / QUICK_SEARCH / EXPORT_JOB / room_master_table / sqlite_sequence
DIFF  android_metadata   ← 只有这张，存的是 locale，本来就跟着设备走
```

也就是正式包导入之后，**业务数据一字节不差**，不是「行数对得上」。

**怎么回滚**：导入前 App 自己会把当前库备份到
`/data/user/0/com.nmft.hentaiworld.app/files/migration-backup/import-<时间戳>.db`，
把那份拷回去覆盖 `databases/eh.db`（先删 `-wal`/`-shm`）就回到导入前。
从旧包迁移过来的人想退回去，也在旧包里同样操作一次。

## 五、账号会话落盘是否加密（用户点名要查的）

| 站点 | 存什么 | 存哪 | 明文？ |
|---|---|---|---|
| **哔咔** | 密码 → AES-GCM 密文 | DataStore `picacg_password_cipher` | ❌ 加密（密钥在 AndroidKeyStore） |
| 哔咔 | **token** | **只在内存**，进程死掉就没了 | ✅ 根本不留盘（冷启动用密码重登一次） |
| **禁漫** | cookie 整串（含 `ipb_member_id` / `ipb_pass_hash` / `AVS=`）→ AES-GCM 密文 | `files/jm/auth.json` 的 `cookieCipher` | ❌ **已加密**（12-10 夜修） |
| **E 站** | `ipb_member_id` / `ipb_pass_hash` / `igneous` | 系统 `CookieManager`（`app_webview/Cookies` SQLite） | ⚠️ 明文，但私有目录 + 备份已关 |
| WebDAV | 密码 → AES-GCM 密文 | DataStore `webdav_password_cipher` | ❌ 加密 |

**结论**：

1. **哔咔这套设计是对的**，值得当成模板：token 不落盘，密码加密，重登失败还拉闸。
2. **禁漫那条已经修了**（12-10 夜，码匠）：`JmAuth.persist` 里 cookie 一律走
   `SecretBox.encrypt("ehviewer.jm.cookie", cookie)`，落到文件的是
   `{"cookie":"", "user":{…}, "cookieCipher":"base64(iv12+ct+tag16)"}`，**明文段写空**。
   密钥在 AndroidKeyStore（AES-256-GCM，应用卸载即失效、导不出来），和哔咔密码那套同构。
   老版本留下的明文 `auth.json` 不用用户动手：`load()` 读到非空 `cookie` 就原样读出、
   并立刻用密文重写一遍，盘上不会留下第二份明文。设备上验过（明文 → 密文）。
   代价要说清：**卸载重装 / 清数据后密钥库里的 key 一起没了，cookie 解不开，得重新登录**——
   这是加密带来的固有取舍，不是 bug。
3. **E 站 cookie 在系统 cookie 库里仍是明文**，但位置在应用私有目录
   （`/data/data/<pkg>/app_webview/Cookies`），没有 root 拿不到。
   **真正能让它被拿走的是 `adb backup`**，`AndroidManifest.xml` 里
   `android:allowBackup="false"` 已改（12-10 夜），这条路也堵上了。
   没做的是把 E 站 cookie 从系统 CookieManager 搬到自己的加密存储——那会动 WebView 的
   登录态来源，代价远大于收益，本轮不做。
4. **还没轮到的一处**：iOS 侧的 cookie 落盘没查也没改（iOS 12-10 起停工）。

## 六、用户侧的操作步骤（写进给用户的说明）

1. 旧版（很太之家，旧包名）：设置 → 高级 → 数据库 → **导出数据库**，存到手机里；
2. 新版（HentaiWorld）：设置 → 高级 → 数据库 → **导入数据库**，选刚才那个文件；
3. 导入时先出现「候选库信息」（版本号 + 各表行数），确认后再点导入——这是防手滑的，
   导入是整库替换、一点就覆盖；
4. 下载目录里的**真文件不会跟着走**（它在 `Android/data/<旧包名>/` 下），
   要么重新下载，要么手动把目录搬到新包名的对应位置。

## 七、已知边界

- **下载文件不迁**：只迁数据库。文件在外部存储的应用私有目录，跨包名系统不认。
- **v4 之前的库**：迁移链起点是 v4，更旧的导不进来（会走 `DbImportGuard` 拒绝或 Room 迁移失败）。
  这个区间太老，不打算补。
- **导入失败自动回滚**：`importDB` 里 `verifyTables` 发现少表就回滚到导入前，不会留下半个库。
- **导入是整库替换**：没有「合并两份库」这个功能，也不打算做（冲突语义比数据迁移复杂一个量级）。
