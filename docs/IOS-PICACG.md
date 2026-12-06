# iOS 接 picacg（哔咔）源

> 2026-12-07。分支 `feat/ios-picacg`（基于渔夫的 `4436aa2`）。Android 侧对应实现：`app/.../picacg/` + `core/common/.../source/picacg/`。
>
> 状态：**已接入，假数据下八条路由全部跑通**（`run 47709012588`，`ALIVE=42 / GONE=0 / UNKNOWN=0`）。
> 凭据走 Keychain、401 自动重登、iPad 分享锚点都已补。真接口等账号。

## 1. 范围与对齐点

| 能力 | Android | iOS | 说明 |
| --- | --- | --- | --- |
| 列表（最新/热门 24h·7d·30d/搜索） | ✅ | ✅ | 走 core `PicacgSource.list`，`SourceListScreen` 通用 |
| 详情（封面/作者/页数/标签/简介） | ✅ | ✅ | `SourceDetailScreen` |
| 章节列表（一本书多话） | ✅ | ✅ | 详情页「共 N 話」chip，点一话直接进阅读器读那一话 |
| 按话阅读 + 按话进度 | ✅ | ✅ | 进度 key `progress.PICACG.<gid>.c<话号>`，gid 用 `PicacgId.toLongGid`（60 bit） |
| 多话下载 | ✅ | ✅ | `IosDownloader.planOf` 逐话调 `detail(id, chapter, includeRelated=false)`，目录交给 `ChapterLayout` |
| CBZ 导出 | ✅ | ✅ | 多话每话一个包落在该话目录（沿用 M4） |
| 登录/切换账号 | ✅ | ✅ | 设置页「哔咔」一节；登录走 `PicacgSource.signIn`，token 存 Prefs |
| 假数据（无账号验收） | ✅ | ✅（core 的 `PicacgFake`） | 见 §8.2/§8.3 |
| 401 自动重登 | ✅（存密码 + 重放） | ❌ | 这版不存密码，见 §4 |
| 服务端收藏/点赞 | ✅ | ❌ | 未接，挂账 |

## 2. 传输层（`shared/src/iosMain/.../net/DarwinSourceHttp.kt`）

- 新增 `post`：只有 picacg 的登录/搜索用（`SourceHttp.post` 的默认实现是 Unsupported）。
- **默认头只在调用方没给同名头时补**：picacg 自带 `user-agent: okhttp/3.8.1`，追加成两个 UA 会被服务端拒。
- **跳过 `host` 头**：交给 NSURLSession 按 URL 算（Android 的 `PicacgHttp` 同样跳过）。
- `LoggingSourceHttp` 也补了 `post`：只记状态码/长度，**不打印 body**（登录 body 里是明文密码）。

## 3. 源注册（`IosSources`）

```kotlin
CoreSources.install(
    PicacgSource(http = http, session = IosPicacgSession),
)
```

- 解析/签名/错误码全在 core，iOS 不复制一份。
- 没登录也能构造；`list/detail` 时由 core 抛 `SourceException.Unauthorized`（登录闸门），
  界面文案来自 core 的 `Unauthorized.message`（`userMessage()` 不再吞成干巴巴的「需要登录」）。

## 4. 登录态与凭据（`IosPicacgCredentialStore` + `PicacgSession`）

- 会话逻辑用 **core 的 `PicacgSession`**（401 重登、失败拉闸、1029 不重试），iOS 只实现
  `PicacgCredentialStore`。
- 凭据存 **Keychain**（`kSecClassGenericPassword`，service = `moe.tarsin.ehviewer.picacg`），
  条目两条：`picacg.email`、`picacg.password`。
- **为什么存密码、不只存 token**：picacg 服务端没有 refresh 接口，token 过期后唯一的恢复
  方式是拿邮箱密码重登一次。只存 token 的话，冷启动和 401 都只能让用户重新输入；存了密码，
  `session.restore()` 冷启动自动登、401 自动重登都成立。密码进 Keychain（系统加密、受设备锁
  保护）而不是 NSUserDefaults 明文。
- token 只在内存（`PicacgSession` 持有），不落盘。
- 冷启动：`IosSources.install()` 里调 `IosPicacg.warmUp()` → `session.restore()`（失败不打扰，
  设置页显示未登录）。
- 登录入口：设置 → 哔咔 → 「未登录（点此登录）」，调 `session.login(email, password)`，
  成功后由 `PicacgSession` 写 Keychain。

### 4.1 401 → 重登一次 → 重放

`AuthedPicacgHttp`（commonMain，internal）包在 `IosSources.http` 外面做业务请求：

- 只在请求**本来带** `authorization` 时重登（登录请求自己 401 = 密码错，重登没意义）；
- **只重放一次**：重放后仍 401 就原样返回（否则拿错密码会反复撞服务端、触发风控）；
- 签名不含 authorization，重放只换这一个头，不重新签名；
- 1029（时间不同步）不重试，交给 core 映射。

冒烟路由 `picacg-401` 用假传输/假会话验三种情况（日志 `[smoke] 401-A/B/C`）：
A 首次 401 重放成功（calls=2、refresh=1）、B 一直 401 只重放一次（calls=2）、
C 重登失败不重放（calls=1）。

## 5. 阅读器的字符串 id 与 Long 进度（关键改动）

picacg 的 comic id 是 24 位十六进制，装不进 `Long`。所以：

- `Screen.Reader` 新增 `token: String = ""`：下载目录/清单的键（完整 24 hex）。
- `ReaderScreen` 新增 `galleryKey: String = galleryId.toString()`：找下载目录用它，进度仍用 `Long`。
- 进度/本地收藏的 `Long` 用 `PicacgId.toLongGid(id)`（前 60 bit）。和 Android 的 `GID` 同口径。

这条不解决的话，picacg 下载完从阅读器切章节会找不到目录（目录按完整 id 登记）。

## 6. 多话下载目录

- `planOf` 逐话取页，`ChapterPlan(id = "1"/"2", title = 章节名, pages = ...)`，**`dirName` 不填**。
- 子目录名由 core 的 `ChapterLayout.relativeDir` 补零：`01`、`02`。
- 章节名写进 `pages.json` 的 `title`；阅读器按 `chapterId` 匹配，不靠目录名排序。
- 与 Android 的差异：Android 目录是 `01-标题`。iOS 按码匠要求不自己写 `01-` 拼接，所以目录名只有序号。
  如果要求逐字节一致，改一处 `dirName` 即可。

## 7. 已知限制

- **真接口未验**：没有账号，登录/列表/详情/阅读的真链路等账号到位后联调。
- 服务端收藏/点赞未接。
- Keychain 条目没做 iCloud 同步（`kSecAttrSynchronizable`），换设备要重新登录。
- iPad 分享面板的 popover 锚点已补（`sourceView` + `sourceRect`），没有 iPad 真机实测，只在 iPhone 模拟器上确认行为不变。
- 假数据验收已完成（`PicacgFake` 在 core）；真账号到位后要先在设置里登录，再看真接口。

## 8. 验证

### 8.1 编译

本机（Windows）编不了 shared 的 iOS target（缺 `arrow-resilience-iosarm64-2.2.3-metadata.jar`），
权威验证走 GitHub macOS runner：`gh workflow run ios-hitomi-smoke.yml --ref feat/ios-picacg`。

### 8.2 冒烟路由（假数据到位后）

| 路由 | 验什么 |
| --- | --- |
| `picacg-gate` | 真源 + 未登录 → 列表页显示「哔咔需要登录后才能浏览」 |
| `picacg-list` | 假数据 → 列表 6 本 |
| `picacg-detail` | 详情 + 「共 2 話」章节行 |
| `picacg-read` | 点第 1 话进阅读器，1/12，不串话 |
| `picacg-chapter` | 点第 2 话 → 1/12，第二话第一页 |
| `picacg-download` | 多话下载 → 目录 `01`/`02` + `pages.json` 带 chapterId，下完直接读本地第一话（章节行「共 2 話」） |

假图：core 的 `PicacgFake` 只出 `fake-image:` 地址，iOS 端由 `IosFakeImage`（内嵌 96×96 PNG）
供字节，`FakeImageFetcher` 让 Coil 认这个 scheme，`IosDownloader` 下载时直接写这段字节、不走网络。

### 8.3.1 第一轮实拍（run 47690150492）发现了什么

`ALIVE=40 / GONE=0`，编译和路由都跑通，但截图暴露一个真问题：

- **列表/详情封面全空，在线阅读器整页黑**；
- 日志里是 `[http] ERR ... fake-image:/static/... NSURLError -1002 不支持的URL`。

原因不是假图字节，是 Coil 的**组件顺序**：`coil-network-ktor3` 注册了 `String → Url` 的
**Mapper**，Mapper 在 Fetcher 之前跑；`fake-image:/…` 被 Ktor 当成合法 scheme 解析掉，
于是 `Fetcher<String>` 根本轮不到，Coil 直接把字符串交给 NSURLSession。

修法（`FakeImageMapper` + `FakeImageFetcher.Factory<FakeImageData>`）：先注册一个只看
`fake-image:` 前缀的 Mapper，命中就换成自定义类型，Ktor 的 String Mapper 就不再匹配。
`CoverImage` 对假图也短路掉盘缓存（否则会先打一次必败的网络请求）。

**同一轮里已经通过的部分**（不受这个 bug 影响，但封面/在线阅读是空的）：

| 路由 | 结果 |
| --- | --- |
| `picacg-gate` | 「加载失败 / 哔咔需要登录后才能浏览，先去设置里登录账号 / 重试」 |
| `picacg-list` | 6 张卡片，页数角标 48/54/60/66/72/78 |
| `picacg-detail` | 「测试本·図書館の静寂」48 页、画师 haruka、分类 女装 |
| `picacg-read` | 章节行「共 2 話」+ 第 1 话高亮、1/12（页面空白即上面那个 bug） |
| `picacg-chapter` | 第 2 话、1/12 |
| `picacg-download` | 落盘 `downloads/picacg/000000640000000000000000-测试本·図書館の静寂/{01,02}/` 各 12 张 jpg + `pages.json`（`site=picacg`、`chapterId=1/2`、12 页、`fake-image:/static/p1-1`），下完直接读本地第一话出图 |

### 8.3.2 第二轮（run 47696187139）：全部通过

`ALIVE=40 / GONE=0 / UNKNOWN=0`，`picacg-*.png` 六张全在 `out/picacg2/`。

| 截图 | 看到什么 |
| --- | --- |
| `picacg-gate` | 「加载失败 / 哔咔需要登录后才能浏览，先去设置里登录账号 / 重试」——登录闸门 |
| `picacg-list` | 6 本，封面都是假图（蓝条纹），页数角标 48/54/60/66/72/78 |
| `picacg-detail` | 「测试本·図書館の静寂」封面 + 48 页 + 画师 haruka + 分类「女装」 |
| `picacg-read` | 章节行「共 2 話」、第 1 话高亮、**1/12**、页面出图 |
| `picacg-chapter` | 顶栏「第 2 话」、章节行第 2 话高亮、**1/12**、页面出图（不串话） |
| `picacg-download` | 下载后直接读本地：章节行「共 2 話」、1/12、页面出图；落盘 `downloads/picacg/000000640000000000000000-测试本·図書館の静寂/{01,02}/` 各 12 张 jpg + `pages.json` |

`picacg-gate` 之外的五条都走 core 的 `PicacgFake`（登录态也是假的），没有用任何账号。

### 8.3.3 第三轮（run 47703832768 与 47709012588）：凭据 / 401 / iPad 锚点

`ALIVE=41`（401 轮）与 `ALIVE=42 / GONE=0 / UNKNOWN=0`（Keychain 轮，多一条路由）。

**401 重放（`picacg-401`，假传输 + 假会话，日志在 `ios-diag.log`）：**

```
[smoke] 401-A status=200 calls=2 refresh=1   # 首次 401 → 重登 → 重放成功
[smoke] 401-B status=401 calls=2             # 一直 401 → 只重放一次，不死循环
[smoke] 401-C status=401 calls=1             # 重登失败 → 不重放
```

**分享面板**：`downloads-cbz.png` 仍是 iPhone 的 `4383139 / 344 KB / Save to Files`，
加了 popover 锚点代码后行为没变（iPhone 上 getter 返回 nil，直接跳过）。

**Keychain**：`picacg-keychain` 路由把「写 → 读回 → 清空 → 再读」跑一遍，日志
`[smoke] keychain write=true read=true cleared=true`（run 47709012588）。

### 8.4 core 侧的一处修补

`core/common/.../picacg/PicacgSession.kt` 的 `@Volatile` 在 K/N 上解析不到
（JVM 上是 `kotlin.jvm.Volatile`），已补 `import kotlin.concurrent.Volatile`。
**这一行要并进渔夫的分支**，否则 iOS 每次 rebase 都会在这一行编译失败。

### 8.3 回归

原有 33 条路由必须全绿（`ALIVE` 数不减、`GONE=0`），证明 `Site.PICACG` 的加入没碰坏 E/N/H/漫。
