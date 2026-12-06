# iOS 接 picacg（哔咔）源

> 2026-12-07。分支 `feat/ios-picacg`。Android 侧对应实现：`app/.../picacg/` + `core/common/.../source/picacg/`。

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
| 假数据（无账号验收） | ✅ | 等 core `PicacgFake` 进 core | 见 §6 |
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

## 4. 登录态（`IosPicacgSession`）

- token 落 `Prefs`（NSUserDefaults），冷启动可用；email 也存一份用于回填。
- **不存密码**：iOS 没有 Android Keystore 的等价物，明文密码不适合进 NSUserDefaults；
  所以 401 时请用户重新登录，不做自动重登。
- 真机批要做「Keychain + 401 重放」时，补 `refresh()` 即可，调用点不用改。
- 登录入口：设置 → 哔咔 → 「未登录（点此登录）」，弹邮箱/密码框，调 `PicacgSource.signIn`，
  成功后交 token 给 `IosPicacgSession.signIn`。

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
- 无 401 自动重登（见 §4）。
- 服务端收藏/点赞未接。
- iPad 分享面板 popover 锚点仍挂账（M4 遗留）。
- 假数据验收依赖 core 的 `PicacgFake`；它在渔夫那边，落地后本文件 §8 补路由与实拍。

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

### 8.4 core 侧的一处修补

`core/common/.../picacg/PicacgSession.kt` 的 `@Volatile` 在 K/N 上解析不到
（JVM 上是 `kotlin.jvm.Volatile`），已补 `import kotlin.concurrent.Volatile`。
**这一行要并进渔夫的分支**，否则 iOS 每次 rebase 都会在这一行编译失败。

### 8.3 回归

原有 33 条路由必须全绿（`ALIVE` 数不减、`GONE=0`），证明 `Site.PICACG` 的加入没碰坏 E/N/H/漫。
