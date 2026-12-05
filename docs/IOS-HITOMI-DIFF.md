# hitomi 在 iOS 侧：接入状态与双端差异清单

状态：**接入骨架已完成，端到端等 core 的 hitomi 实现合入**（2026-12-06，分支 `feat/hitomi-ios-shared`）。
这份文档回答两件事：iOS 侧这轮到底做了什么；Android 与 iOS 在 hitomi 上哪些地方必然不一样。

---

## 1. 这轮做了什么（代码清单）

| 文件 | 作用 |
|---|---|
| `shared/src/iosMain/kotlin/com/hippo/ehviewer/ios/net/DarwinSourceHttp.kt` | **core `SourceHttp` 的 iOS 实现**：Ktor Darwin（NSURLSession）、GET、Range、超时、UA/Referer 兜底、头名小写、错误收敛成 `SourceException.Network` |
| `shared/src/commonMain/kotlin/com/hippo/ehviewer/ios/source/CoreSources.kt` | core 源注册表（按 `SourceId` 存 `Source` 接口实例），core 模型 → iOS `ListEntry` 映射，`SourceException` → 中文文案 |
| `shared/src/commonMain/kotlin/com/hippo/ehviewer/ios/source/SourceBootstrap.kt` + `iosMain/.../SourceBootstrap.ios.kt` | `expect/actual` 装配开关：`App()` 在 commonMain 里调 `installPlatformSources()`，实现落在 iosMain |
| `shared/src/iosMain/kotlin/com/hippo/ehviewer/ios/source/IosSources.kt` | **源安装点**：传输层单例 + hitomi 接入位置（现在留空，见 §5） |
| `shared/src/commonMain/kotlin/com/hippo/ehviewer/ios/ui/HeaderImage.kt` | 带请求头的 Coil 图片请求（`ImageRequest.httpHeaders`），hitomi 的图和缩略图必须走它 |
| `shared/src/commonMain/kotlin/com/hippo/ehviewer/ios/ui/SourceListScreen.kt` | 吃 core 契约的列表：最新 / 热门（今天·周·月）/ 搜索、分页、错误页、源未接入占位 |
| `shared/src/commonMain/kotlin/com/hippo/ehviewer/ios/ui/SourceDetailScreen.kt` | 吃 core 契约的详情：封面、页数、语言、类型、日期、画师/社团/原作/角色、标签分组、视频画廊提示 |
| `shared/src/commonMain/kotlin/com/hippo/ehviewer/ios/source/Site.kt` | 加 `HITOMI("H站")`；`ListEntry` 加 `thumbHeaders`（封面必须带的头） |
| `shared/src/commonMain/kotlin/com/hippo/ehviewer/ios/ui/DetailScreen.kt` | `PageRef` 加 `headers`，阅读器才能带 Referer 拉原图 |
| `shared/src/commonMain/kotlin/com/hippo/ehviewer/ios/ui/ReaderScreen.kt` | 非 E 站分支改用 `HeaderImage`，把 `PageRef.headers` 透传到请求 |
| `shared/src/commonMain/kotlin/com/hippo/ehviewer/ios/App.kt` | 抽屉加「热门」、站点胶囊 `E / N / H / 禁`、`Site.HITOMI` 路由到上面两个新页面、启动时装源 |
| `shared/src/commonMain/kotlin/com/hippo/ehviewer/ios/ui/SettingsScreen.kt` | 新增「hitomi」小节：语言（all/中文/英文/日文）、资源域名兜底、代理说明、接入状态 |

**没动的**：`GalleryListPage.kt` / `DetailScreen.kt`（E/N/禁 三站逻辑）/ `EhSource.kt` / `NhentaiApi.kt` / `JmSource.kt`，一行没改。hitomi 走独立路由，避免污染现有三站。

---

## 2. 架构：iOS 侧是「两套 UI，一套 core」

```
core/common  com.ehviewer.core.source          ← 契约 + hitomi 实现（渔夫）
     │  interface SourceHttp
     ├──────────────► Android: Ktor OkHttp (app/.../hitomi/HitomiHttp.kt)
     └──────────────► iOS:     Ktor Darwin (shared/.../net/DarwinSourceHttp.kt)

shared/src  com.hippo.ehviewer.ios.ui          ← iOS 自己的 Compose UI
     ├─ GalleryListPage    E/N/禁 手写三套（既有）
     └─ SourceListScreen   core 契约一套（本轮新增，hitomi 用）
```

要点：**iOS 不重写解析逻辑**。域名发现、nozomi、b-tree、gg.js 全在 core；iOS 只提供 `SourceHttp` 和界面。
源的实例由 core 提供，iOS 通过 `CoreSources.install(source)` 装进来，UI 只认 `SourceId`。

---

## 3. 双端差异清单（hitomi）

| 项 | Android | iOS | 影响 / 处理 |
|---|---|---|---|
| 网络引擎 | Ktor OkHttp | Ktor Darwin（NSURLSession） | 行为差异主要在 DNS/TLS 和系统分流；两端都由 `SourceHttp` 抹平 |
| **代理** | App 里没有代理设置，靠系统 WiFi 代理 / Clash | **没有系统级 HTTP 代理**，必须在「设置 → 通用 → VPN 与设备管理」里挂一个 VPN（Shadowrocket/Clash/Surge），或让代理 App 全局接管 | 领域名称直连不通时 iOS 会直接 `Network` 错误。设置页已写提示；文案特意点明「检查 VPN」 |
| UA | 桌面 Chrome | 桌面 Chrome（与 Android 一致） | 特意不用 iPhone Safari UA：hitomi 对移动 UA 没有额外优待，两端统一更好排查 |
| Referer（图片） | 必须带 | 必须带，且**透传链更长**：core 的 `SourceImage.headers` → `PageRef.headers` → `ImageRequest.httpHeaders` → Coil | 这是最容易漏的一环。已用 `HeaderImage` 强制走带头的 request；历史记录只存 URL，重开封面会 404，属于已知限制 |
| 域名发现 | 首页正则 + 6h 缓存 | 同一份 core 逻辑 | iOS 不自建 DNS/缓存 |
| 域名兜底 | 设置项手填 | 设置项手填（`Prefs["hitomi.domain"]`），安装时传给 core | 域名轮换时不用重新发版 |
| 分页 | nozomi Range 读 + 25/页 | 同 core | iOS 的 Range 实现要注意：**Ktor Darwin 不会自己加 `Accept-Encoding: identity`**，index 是二进制，压缩会破坏偏移 |
| 搜索 | b-tree 索引 | 同 core | iOS 没有额外的本地索引 |
| 错误文案 | `SourceException` → Android string 资源 | `SourceException` → `userMessage()`（本轮新增，写在 `CoreSources.kt`） | 文案口径按 docs/HITOMI.md §4 对齐：403/503 提示线路被拦、429 提示等待 |
| 阅读器手势 | 点按区域 / 音量键 / 双击 / 缩放 | 只有横向翻页和纵向滚动（`reader.horizontal`），**无点按区域、无音量键、无捏合缩放** | 属于第二批「阅读器增强」，本轮不做；差异留在这里 |
| 收藏 / 下载 | 有（第二批做 hitomi） | 都没有；hitomi 也没有账号体系 | 详情页只保留「开始阅读」，没有下载/收藏按钮 |
| 视频画廊 | 标 `hasVideo`，本批不读 | 同 | 详情页显示「暂不支持播放」 |
| 列表卡片 | Compose 网格 + 分类色角标 | 同款网格，「H站」蓝 | 分类色沿用 E 站那套整数分类；hitomi 不返回分类，角标只显示页数 |
| 阅读进度 | DataStore/Room（后续批次） | `Prefs`（NSUserDefaults），key `progress.HITOMI.<id>` | 系统杀进程后仍保留 |
| 图片缓存 | Coil + 磁盘缓存 | Coil 3 + 默认内存缓存，**磁盘缓存未开启** | 弱网重进页面会重新下载；后续和数据层一起补 |

---

## 4. Android 私有、iOS 必须重写的部分

这些都是 app 模块里的东西，iOS 拿不到，只能按同样的行为重写（已在上面或待办）：

1. `Sites.kt` 的整数站点常量与 `Settings.contentSource` 第三个取值 → iOS 用 `Site` 枚举 + `Prefs`。
2. `SiteSwitcher` 胶囊（E/N/H 三格）→ iOS 胶囊是四格（多了禁漫），本轮加 H。
3. `HitomiHttp.kt`（OkHttp 引擎）→ iOS 的 `DarwinSourceHttp.kt`（已写）。
4. `ui/screen/hitomi/` 的列表/详情/阅读器 → iOS 的 `SourceListScreen`/`SourceDetailScreen`/`ReaderScreen`（前两个本轮已写）。
5. Coil 的 ImageLoader 配置 → iOS 在 `App()` 里 `setSingletonImageLoaderFactory`，全局只装一次；hitomi 的 Referer 不能挂全局（会污染 E/N/禁），必须按请求挂。
6. 下载器、收藏、文件缓存（`cacheDir/hitomi/`）→ iOS 侧还没有目录层，后续与「数据层」批次一起做。

---

## 5. 待接项（唯一的缺口）

`core/common/.../source/hitomi/HitomiSource.kt` 还在 `feat/hitomi-source` 分支（渔夫），没进 main。
所以 `IosSources.installHitomiIfAvailable()` 现在是空的，H 站列表会显示「还没接上」占位。

合入后只需一处改动（约 8 行）：

```kotlin
// shared/src/iosMain/.../source/IosSources.kt
CoreSources.install(
    HitomiSource(
        http = http,
        fallbackDomain = { Prefs.getString("hitomi.domain")?.takeIf { it.isNotBlank() } },
    ),
)
```

**UI、传输层、路由、设置项都已经就位，不需要再改。** 这也是本轮把 UI 做成「吃 `Source` 接口」而不是「吃 `HitomiSource` 类」的原因。

> 若 core 侧 `HitomiSource` 的构造函数签名不同（例如 fallbackDomain 是普通参数、或需要传 `SourceSession`），只改上面这几行，不用碰 UI。签名定下来请码匠同步一声。

---

## 6. 怎么验证

### 6.1 本地 Windows（能做与不能做）

能做的：

```bash
export JAVA_HOME="D:\dev\android-toolchain\jdk\jdk-25.0.5+8"
export ANDROID_HOME="D:\dev\android-toolchain\sdk"
export GRADLE_USER_HOME="D:\dev\android-toolchain\gradle-home"
D:/dev/android-toolchain/gradle/gradle-9.7.1/bin/gradle.bat \
  --no-daemon --console=plain -p . \
  :shared:compileCommonMainKotlinMetadata -PenableIosTargets=true
```

**不能做的**：任何 Apple 目标（`compileKotlinIosSimulatorArm64` / `linkDebugFramework*`）都要 macOS。

**已知阻塞**：`shared` 的 commonMain 只要引用 `com.ehviewer.core.*`，上面这个 metadata 编译就报
`Unresolved reference: ehviewer`。原因是 `:core:common` 的 metadata 产物只有
`META-INF/kotlin-project-structure-metadata.json`，没有 linkdata（`core/common/build/classes` 根本不存在）。
也就是说**本地 Windows 无法类型检查引用 core 的 commonMain 代码**，这一层的验证只能靠 macOS runner。
这一点影响的不只是 iOS，后续任何 shared↔core 的协作都会被它绊住，需要码匠在构建层拍板。

### 6.2 macOS runner（权威验证）

`ios-smoke.yml`：Kotlin framework（simulator arm64）→ XcodeGen → xcodebuild → 模拟器安装启动 → 抓日志和崩溃报告。

```bash
gh workflow run ios-smoke.yml --ref feat/hitomi-ios-shared
gh run list --workflow=ios-smoke.yml --limit 1
gh run view <run-id> --log-failed
```

### 6.3 真机/模拟器上人工点验（需要一台 Mac 或能装包的设备）

1. 抽屉胶囊切到 `H`；
2. 主页出 25 张卡（封面能显示 = Referer 透传成功）；
3. 「热门」→ 今天 / 周；
4. 进详情，页数、标签、画师都对；
5. 「开始阅读」看第 1 页，滑到第 2 页；
6. 搜索 `big breasts`；
7. 关掉 VPN 再进列表，应出错误页且「重试」可用。

（1–7 依赖 §5 的 core 实现，本轮只能验到 6.2 的编译与启动。）

---

## 7. 已知限制（会写进交付说明，不藏）

1. **必须挂 VPN/代理**，iOS 没有系统代理设置；国内直连 hitomi 与资源域名 TLS 失败。
2. 历史记录只存封面 URL，不带 Referer，重开历史条目封面大概率 404（数据层批次补 `thumbHeaders` 持久化）。
3. 阅读器没有手势增强（点按区域/音量键/缩放），属第二批。
4. 图片磁盘缓存没开，弱网重复下载。
5. 域名轮换时若自动发现失败，需要去设置手填一次。
6. `SourceException.Unsupported` 用在「源没装」场景，文案是「这个源不支持该操作」，语义略偏；等 core 合入后不再触发。
