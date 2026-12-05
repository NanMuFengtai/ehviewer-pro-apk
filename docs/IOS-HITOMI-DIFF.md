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

**已知阻塞**（本轮已定位并修掉，见 §6.2）：修之前，`shared` 的 commonMain 只要引用
`com.ehviewer.core.*`，这个 metadata 编译就报 `Unresolved reference: ehviewer`，macOS 上也一样。
修完之后本机还会停在镜像缺 `arrow-resilience-iosarm64` 的 metadata jar 上（Central 有、aliyun 没有），
所以**这个 task 只能当「没有明显语法/类型错」的粗略检查，权威还是 macOS runner**。

### 6.2 构建层：iOS 复用 core 原本是走不通的（本轮修掉）

这是本轮最要紧的发现，和 hitomi 无关、但卡住整条 iOS 线：

| # | 现象（证据） | 根因 | 修法 |
|---|---|---|---|
| 1 | CI run 47545069718 里 `:core:common:compileKotlinIosSimulatorArm64` = **NO-SOURCE**；shared 里 `import com.ehviewer.core.*` 全部 `Unresolved reference: ehviewer`（macOS 上与 Windows 上一样报） | `MultiplatformLibraryConventionPlugin` 用的 `applyHierarchyTemplate {}` 是**从零定义一套层级模板**，只声明了 `common → jvm`，`native/ios` 的源集关联被丢掉了 | 换成 `applyDefaultHierarchyTemplate {}`（在默认模板上追加 jvm 组） |
| 2 | 修完 #1 后立刻露出：`No matching variant of com.squareup.logcat:logcat:0.4`（consumer 要 `platform.type=native`） | `core/common` 的 commonMain 依赖了只有 JVM 变体的 `logcat` | `Logcat.kt` 挪到 `core/common/src/androidMain`（core 零调用、只有 app 用），依赖从 commonMain 移到 androidMain |

| 3 | 修完 #1/#2 后 core 第一次开始编 iOS 源文件，又露出存量问题（CI run 47546084414）：`SourceHttp.kt:29` `ByteArray.toString(Charsets.UTF_8)` 是 JVM 扩展、`CoroutinesExtensions.kt:20,27` `Dispatchers.IO` 在 Native 上是 internal、`Paths.ios.kt` 拿 okio 的 `FileSystem.source()` 去接 `kotlinx.io` 的 `Source/Sink`（类型对不上） | core 的 `iosMain` / commonMain 从没被真正编译过，写的时候没验证 | `decodeToString()`；新增 `expect/actual ioDispatcher`（android=IO，ios=Default）；`Paths.ios.kt` 改用 `kotlinx.io.files.SystemFileSystem` |

两个修法都在 commit `5510492` + `1959957`，只碰 `build-logic` 和 `core/common`，app 侧 import 路径不变、Android 行为不变（`ioDispatcher` 在 android 上仍是 `Dispatchers.IO`）。
**这是 shared ↔ core 协作的前提**：不修，iOS 侧一行 core 代码都引用不了，任何「iOS 复用 core」的方案都不成立。
建议这两个 commit 单独 cherry-pick 先合，和 hitomi 功能代码解耦。

> 本地 Windows 还有一个只属于本机的问题：aliyun 镜像缺 `arrow-resilience-iosarm64-2.2.3-metadata.jar`
> （Maven Central 上有这个文件，CI 直连能解析），所以本地 `compileCommonMainKotlinMetadata` 仍会被它挡住。
> 本机的 metadata 类型检查因此还不能完全当作权威，以 macOS runner 为准。

### 6.3 macOS runner（权威验证）

`ios-smoke.yml`：Kotlin framework（simulator arm64）→ XcodeGen → xcodebuild → 模拟器安装启动 → 抓日志和崩溃报告。

```bash
gh workflow run ios-smoke.yml --ref feat/hitomi-ios-shared
gh run list --workflow=ios-smoke.yml --limit 1
gh run view <run-id> --log-failed
```

**本轮实测记录（run 47546893216，SUCCESS）**

| 检查 | 结果 |
|---|---|
| `:shared:linkDebugFrameworkIosSimulatorArm64` | `BUILD SUCCESSFUL in 10m 32s`（含 core:common 的 iOS 编译） |
| xcodebuild（simulator, Debug） | 通过，产出 `EhViewer.app` |
| 模拟器安装 + 启动 | `PROCESS_ALIVE`（启动 25s 后进程仍在） |
| 崩溃报告 | 无（`DiagnosticReports` 与模拟器 `.ips` 均为空） |
| 截图 | 列表页正常渲染，E 站首屏 6 张封面出图，分类角标正常 |

**Android 没被这几个 core 改动带崩**（本轮本地实测）：

```
:app:compileDebugKotlin   BUILD SUCCESSFUL in 2m 31s
```
`ioDispatcher` 在 androidMain 里仍是 `Dispatchers.IO`，`Logcat.kt` 挪到 androidMain 后 app 的
`import com.ehviewer.core.util.logcat` 路径不变，所以调用方零改动。

失败的三轮也留了记录，可供对照：

| run | 失败点 | 结论 |
|---|---|---|
| 47545069718 | `import com.ehviewer.core` 全部未解析 | core 的 iOS 编译是 NO-SOURCE（§6.2 #1） |
| 47546084414 | `logcat` 无 native 变体 | §6.2 #2 |
| （中间一轮本地） | `arrow-resilience-iosarm64` metadata jar | 仅本机镜像缺，Central 有 |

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
