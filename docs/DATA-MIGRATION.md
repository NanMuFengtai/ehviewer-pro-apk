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

## 五、账号会话落盘是否加密（用户点名要查的）

| 站点 | 存什么 | 存哪 | 明文？ |
|---|---|---|---|
| **哔咔** | 密码 → AES-GCM 密文 | DataStore `picacg_password_cipher` | ❌ 加密（密钥在 AndroidKeyStore） |
| 哔咔 | **token** | **只在内存**，进程死掉就没了 | ✅ 根本不留盘（冷启动用密码重登一次） |
| **禁漫** | cookie 整串（含 `ipb_member_id` / `ipb_pass_hash` / `AVS=`） | `files/jm/auth.json` | **⚠️ 明文** |
| **E 站** | `ipb_member_id` / `ipb_pass_hash` / `igneous` | 系统 `CookieManager`（`app_webview/Cookies` SQLite） | **⚠️ 明文** |
| WebDAV | 密码 → AES-GCM 密文 | DataStore `webdav_password_cipher` | ❌ 加密 |

**结论**：

1. **哔咔这套设计是对的**，值得当成模板：token 不落盘，密码加密，重登失败还拉闸。
2. **禁漫的 `files/jm/auth.json` 是真要处理的**：里面的 `ipb_pass_hash` 等于半个长期凭证，
   拿到就能直接冒充登录，而且它和应用数据在同一目录、备份/导出时会被一起带走。
   建议改成和哔咔一样「密码（或用户手工输入）加密存 + cookie 只在内存」，
   或者至少把这串用 AndroidKeyStore 加密。
3. **E 站 cookie 在系统 cookie 库里是明文**，但位置在应用私有目录
   （`/data/data/<pkg>/app_webview/Cookies`），没有 root 拿不到。
   **真正能让它被拿走的是 `allowBackup=true`**（`adb backup` 能导出整个私有目录），
   这一条码匠今晚改 `allowBackup=false` 就堵上了。
4. 这三处**本轮只给判断，没有改代码**——改会话存储要动登录态的生命周期，
   属于独立的活，按规矩先报。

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
