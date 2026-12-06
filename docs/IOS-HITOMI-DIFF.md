# hitomi 在 iOS 侧：接入状态与双端差异清单

状态：**已接入并在 macOS runner 上跑通**（2026-12-06，main = debdfc2，分支 `chore/ios-sync-20261206`）。
列表 25 本、详情 4380650（18 页）、阅读器第 1 页、`female:sole female` 搜索四项都有模拟器实拍。

这份文档回答两件事：iOS 侧这轮到底做了什么；Android 与 iOS 在 hitomi 上哪些地方必然不一样。

---

## 1. 这轮做了什么（代码清单）

| 文件 | 作用 |
|---|---|
| `shared/src/iosMain/kotlin/com/hippo/ehviewer/ios/net/DarwinSourceHttp.kt` | **core `SourceHttp` 的 iOS 实现**：Ktor Darwin（NSURLSession）、GET、Range、超时、UA/Referer 兜底、头名小写、错误收敛成 `SourceException.Network` |
| `shared/src/commonMain/kotlin/com/hippo/ehviewer/ios/source/CoreSources.kt` | core 源注册表（按 `SourceId` 存 `Source` 接口实例），core 模型 → iOS `ListEntry` 映射，`SourceException` → 中文文案 |
| `shared/src/iosMain/kotlin/com/hippo/ehviewer/ios/net/DiagLog.kt` | `DSH_DIAG=1` 时的请求诊断日志（写 Documents/ios-diag.log）+ `LoggingSourceHttp` 装饰器，定位「只出一本」就靠它 |
| `.github/workflows/ios-hitomi-smoke.yml` | H 站专用冒烟：编 framework → 构建 app → 模拟器依次打开列表/详情/阅读器并截图，抓诊断日志 |
| `shared/src/commonMain/kotlin/com/hippo/ehviewer/ios/source/SourceBootstrap.kt` + `iosMain/.../SourceBootstrap.ios.kt` | `expect/actual` 装配开关：`App()` 在 commonMain 里调 `installPlatformSources()`，实现落在 iosMain |
| `shared/src/iosMain/kotlin/com/hippo/ehviewer/ios/source/IosSources.kt` | **源安装点**：传输层单例 + hitomi 接入位置（现在留空，见 §5） |
| `shared/src/commonMain/kotlin/com/hippo/ehviewer/ios/ui/HeaderImage.kt` | 带请求头的 Coil 图片请求（`ImageRequest.httpHeaders`），hitomi 的图和缩略图必须走它 |
| `shared/src/commonMain/kotlin/com/hippo/ehviewer/ios/source/CoverCache.kt` + `iosMain/.../CoverCache.ios.kt` | 封面磁盘缓存：`NSCachesDirectory/hitomi/covers/`，24h TTL、0 字节无效、`.part` 原子改名，下载走同一套 UA/Referer |
| `shared/src/commonMain/kotlin/com/hippo/ehviewer/ios/ui/CoverImage.kt` | 封面组件：先查盘，命中交给 Coil 解码；未命中下载并落盘；失败回退网络 |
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
| 分页 | nozomi Range 读 + 25/页 | 同 core | **实测踩坑，已修**：Darwin 对带 `Range` 的请求仍协商 gzip，服务端按压缩流切片，客户端拿回半截 gzip 流 —— 表现为 `206` 只有 5 字节（25 个 id 变 1 个，列表只出 1 本）或 `NSURLError -1015 无法解码原始数据`。OkHttp 会自动在 Range 请求上删掉 `Accept-Encoding`，所以 Android 没这问题。iOS 在 `DarwinSourceHttp` 里带 Range 时固定 `Accept-Encoding: identity`，修完 `206 100B`、25 本全出 |
| 搜索 | b-tree 索引 | 同 core | iOS 没有额外的本地索引 |
| 错误文案 | `SourceException` → Android string 资源 | `SourceException` → `userMessage()`（本轮新增，写在 `CoreSources.kt`） | 文案口径按 docs/HITOMI.md §4 对齐：403/503 提示线路被拦、429 提示等待 |
| 阅读器手势 | 点按区域 / 音量键 / 双击 / 缩放 | **点按区域已对齐**（5 个预设：自动/L 形/Kindlish/边缘/左右/关闭）；**音量键不做**（iOS 拦硬件音量键会被 App Store 拒、还会和系统音量 HUD 打架）；RTL 双页与反向模式暂缺；双击缩放两端都没有 | 详见 `docs/IOS-READER-PLAN.md` |
| 收藏 / 下载 | 有（第二批做 hitomi） | 都没有；hitomi 也没有账号体系 | 详情页只保留「开始阅读」，没有下载/收藏按钮 |
| 视频画廊 | 标 `hasVideo`，本批不读 | 同 | 详情页显示「暂不支持播放」 |
| 列表卡片 | Compose 网格 + 分类色角标 | 同款网格，「H站」蓝 | 分类色沿用 E 站那套整数分类；hitomi 不返回分类，角标只显示页数 |
| 阅读进度 | DataStore/Room（后续批次） | `Prefs`（NSUserDefaults），key `progress.HITOMI.<id>` | 系统杀进程后仍保留 |
| 图片缓存 | `cacheDir/hitomi/covers/<hash>.webp`，24h，`.part` 原子改名 | 同语义：`NSCachesDirectory/hitomi/covers/<URL 末段>`，24h，`.part` 原子改名，0 字节无效 | 封面走 `CoverImage` → `CoverCache`（先盘后网，下载用同一套 Referer），正文页不缓存（和 Android 一致）。实测第二次启动 6/6 命中、0 次网络请求 |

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

## 5. 接入结果（已完成）

`core/common/.../source/hitomi/HitomiSource.kt`（渔夫）已进 main，iOS 侧按实际签名接好：

```kotlin
// shared/src/iosMain/.../source/IosSources.kt
CoreSources.install(
    HitomiSource(
        http = http,  // LoggingSourceHttp(DarwinSourceHttp())
        fallbackDomain = Prefs.getString("hitomi.domain")?.takeIf { it.isNotBlank() },
        defaultLanguage = Prefs.getString("hitomi.language")?.takeIf { it.isNotBlank() } ?: "all",
    ),
)
```

**和当初设想的差异**：`fallbackDomain` 是 `String?` 而不是 `() -> String?`，所以域名是构造时快照的。
设置页保存域名后要调一次 `refreshPlatformSources()`（会 `uninstall` 再重建）才生效，这条已经在 UI 里接好。
语言同理。

UI 侧从「吃 `HitomiSource` 类」改成「吃 `Source` 接口」的收益在这里兑现了：
这次接真实实现只改了 `IosSources` 一个文件（加 `refreshPlatformSources`），列表/详情/阅读器一行没动。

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

`ios-hitomi-smoke.yml`（本批新增，专验 H 站）：
Kotlin framework（simulator arm64）→ XcodeGen → xcodebuild → 模拟器里依次用
`DSH_SMOKE_ROUTE=hitomi / hitomi-detail / hitomi-read / hitomi-search` 依次启动四次，各自截图，并抓
`ios-diag.log`（`DSH_DIAG=1` 时记录每条 hitomi 请求的状态/字节数/耗时/异常）。

```bash
gh workflow run ios-hitomi-smoke.yml --ref <分支>
gh run view <run-id> --log
```

**本批实测记录（run 47556985764，SUCCESS）**
| 检查 | 结果 |
|---|---|
| `:shared:linkDebugFrameworkIosSimulatorArm64` | BUILD SUCCESSFUL |
| 模拟器三次启动 | `PROCESS_ALIVE(hitomi)` / `PROCESS_ALIVE(hitomi-detail)` / `PROCESS_ALIVE(hitomi-read)` |
| 崩溃报告 | 无 |
| H 站列表 | 2 列网格铺满，封面全部出图，页数角标正常（405/150/104/12/4…） |
| 详情 4380650 | 标题、**18 页**、english、doujinshi、2026-12-05、画师 fei、原作 original |
| 阅读器 | 第 1 页原图整幅渲染（说明 `SourceImage.headers` 的 Referer 在阅读器同样生效） |
| 请求统计（ios-diag.log） | `galleries/*.js` 26 次（列表 25 + 详情 1），**0 错误** |
| nozomi Range | `range=0..99 → 206 100B 252ms`（修 Accept-Encoding 前是 `206 5B`） |

**同步新 main 后的复验（run 47565379665，main = debdfc2，SUCCESS）**

main 这轮合入了 core 的 hitomi 搜索语法（`female:` / `artist:` / `language:` 命名空间）、封面磁盘缓存、Room v24。
iOS 走同一份 core，所以整条链重跑了一遍，并新增搜索冒烟：

| 检查 | 结果 |
|---|---|
| `:shared:linkDebugFrameworkIosSimulatorArm64` | `BUILD SUCCESSFUL in 13m 02s` |
| 四次启动 | `PROCESS_ALIVE(hitomi)` / `hitomi-detail` / `hitomi-read` / `hitomi-search` |
| H 站列表 | 25 本 2 列网格，封面全部出图 |
| 详情 4380650 | 18 页 / fei / original / english / doujinshi |
| 阅读器 | 第 1 页整幅 |
| **搜索 `female:sole female`** | 搜索框预填、结果整屏出卡，走的是 `n/tag/female%3Asole%20female-all.nozomi`（1.96 MB，496ms），说明 **core 的命名空间语法在 iOS 上是通的** |
| 请求统计（ios-diag.log） | `galleries/*.js` 52 次（列表 25 + 详情 1 + 搜索 25 + 阅读器 1），**0 错误** |
| 崩溃报告 | 无 |

**封面磁盘缓存复验（run 47576232513，SUCCESS）**

launch 顺序：列表 → 列表（新进程）→ 详情 → 阅读器 → 搜索，全程 `DSH_DIAG=1`。
按 `[app] start` 切分 `ios-diag.log` 的 `[cache]` 行：

| 启动 | MISS（走网络） | HIT（读盘） |
|---|---|---|
| 1 列表 | 6 | 0 |
| 2 列表（重复） | **0** | **6** |
| 3 详情 | 1 | 0 |
| 4 阅读器 | 0 | 0（正文页不走封面缓存） |
| 5 搜索 | 4 | 2（与列表重合的封面直接命中） |

第二轮 0 次网络请求 = 二次启动不再重新下载封面；整轮 `ERR` 0 条。
每次只出现 6 张是因为 LazyVerticalGrid 只组合视口内的卡片，不是少拉了数据。

**Android 没被 core 改动带崩**（上一批实测）：`:app:compileDebugKotlin` BUILD SUCCESSFUL 2m 31s。

历史 run 留档对照：

| run | 结果 | 结论 |
|---|---|---|
| 47545069718 | 失败 | `import com.ehviewer.core` 全部未解析 → core 的 iOS 编译是 NO-SOURCE（§6.2 #1） |
| 47546084414 | 失败 | `logcat` 无 native 变体（§6.2 #2） |
| 47552282560 | 通过但只出 1 张卡 | Range 被 gzip 破坏（§3「分页」一行） |
| 47554939282 | 通过（诊断轮） | 定位到 `206 5B` 与 `NSURLError -1015` |

### 6.4 真机/模拟器上人工点验（需要一台 Mac 或能装包的设备）

1. 抽屉胶囊切到 `H`；
2. 主页出 25 张卡（封面能显示 = Referer 透传成功）；
3. 「热门」→ 今天 / 周；
4. 进详情，页数、标签、画师都对；
5. 「开始阅读」看第 1 页，滑到第 2 页；
6. 搜索 `big breasts`；
7. 关掉 VPN 再进列表，应出错误页且「重试」可用。

（1–7 依赖 §5 的 core 实现，本轮只能验到 6.2 的编译与启动。）

---

## 7. 相关推荐（E 站 / nhentai / hitomi）

对齐书虫 Android 版（commit `0c07f58`）。E 站和 nhentai 都没有官方 related 接口，两边都用现有列表能力近似。

| | iOS 实现 | 说明 |
|---|---|---|
| 选词 | `source/RelatedSources.kt` 的纯函数 | E 站：画师/社团优先，其次第一个普通标签组，跳过 `language/temp/reclass/other/mixed`；nhentai：画师标签优先，其次收藏数最高的普通 tag |
| 取数 | `IosRelated.loadEh` / `loadNhentai` | E 站走现有 `EhSource.list(query = "namespace:tag")`（`f_search`），nhentai 走 `NhentaiApi.tagged`（**分页 1-based**，传 0 会拿到空列表——踩过） |
| 合并 | `selectRelatedCandidates` | 排除当前本、按 id 去重、取前 8（`RELATED_LIMIT`） |
| 缓存 | `RelatedCache` | 同本 10 分钟内不重复请求；失败只记 30 秒 |
| 失败 | 静默 | 返回空列表 → 整行不渲染，不占位、不弹错（书虫的取舍，iOS 照做） |
| UI | `ui/RelatedRow.kt` | 详情页最底部横向 8 张卡（封面 + 两行标题），点击进同站详情（`DetailScreen` 的 `onOpenRelated` → `Screen.Detail`） |

**已验证**：nhentai 用冒烟路由 `nh-related`（取热门第一本 → 详情 → 自动滚到底）跑通了，
截图里「相关推荐」8 张卡都出图，标题是同作者作品（`run 47609090666`，
`out/related3/nh-related.png`）。

**只能手测的部分**（冒烟覆盖不到）：
1. **E 站**：runner 上不一定能访问 e-hentai.org（可能要 cookie/被 CF 拦），`eh-related` 路由没加；
   E 站相关推荐需要真机或模拟器手动打开一本详情看底部那一行。
2. **点击跳转**：截图能证明渲染，但「点一张进到那本的详情」要人手点。
3. **10 分钟缓存**：需要退出重进并观察不再发请求，冒烟看不出来。
4. **失败降级**：断网后进详情，应看不到这一行且主内容正常（要人手验）。

**hitomi（本轮补上）**：core 的 `SourceGalleryDetail.relatedIds` 本来就有数据（`galleries/{id}.js`
的 `related` 字段），iOS 之前只是没渲染。现在 `IosRelated.loadHitomi` 去重、排除当前本、取前 8，
逐个 `galleries/{id}.js` 取封面和标题——**单条失败就跳过**，不让一条拖垮整行；同样 10 分钟缓存、
失败静默隐藏。冒烟路由 `hitomi-related` 打开 4380650 并自动滚到底截图。

**绅士漫画（`feat/ios-htmanga-polish` 补上）**：同一个 `RelatedRow`，数据来自 core 的
`HtmangaSource.detail` 解析的 `relatedIds`（详情页底部 `a.ar_item`）。差别是代价更贵：
wnacg 没有「列表项」接口，每张卡要两次请求（详情页 + 图片页），8 张就是 16 次，
所以顺序取、单条失败跳过、按本缓存 10 分钟。冒烟路由 `htmanga-related`。

**换源重搜（iOS 原来没有研究页）**：这轮补了最小版——列表页搜索框旁的「换源」→ 选源 →
按 core 的 `QueryMapping` 映射后换站重搜；不能映射的（`language:`、`-排除`、别的站的编号）
**就地提示，不切站不给空列表**。机制和差异见 `docs/IOS-HTMANGA.md` §3.1。

**已知差异**：E 站的 related 只能手测（见下）；JM（禁漫）没有相关推荐，Android 也没有。
换源方面 iOS 没有 Android 的研究页栈（切站重搜，返回不保留研究记录）。

---

## 8. 踩坑记录（接 iOS 侧接口前先看这里）

| 坑 | 现象 | 结论 |
|---|---|---|
| Range + gzip | nozomi 只回 5 字节 / `NSURLError -1015` | Darwin 对带 Range 的请求也协商压缩；固定 `Accept-Encoding: identity` |
| **nhentai 分页 1-based** | `NhentaiApi.tagged(page = 0)` 返回空列表，看起来像「没有相关推荐」 | v2 接口分页从 **1** 开始（列表页那边传的是 `target + 1`）；传 0 不报错，只是空 |
| `UIScreen.brightness` 是 Double | 赋值报类型不匹配 | Kotlin/Native 里 CGFloat 映射成 Double，要 `.toDouble()` / `.toFloat()` |
| Darwin 的 `stat` 没有 `st_mtime` | `Unresolved reference: st_mtime` | Darwin 用 `st_mtimespec.tv_sec` |
| pager 首帧页号 | 退出重进进度退回第 1 页 | 首帧 `currentPage` 还没按 `initialPage` 落位，等 400ms 再写进度 |
| 双页反向被反转两次 | LTR/RTL 截图逐像素相同 | `TwoPagePager.pagesAt(reversed)` 已经是阅读顺序，别再视觉反转一次 |
| 冒烟看不到页面底部 | 相关推荐/底部内容截不到 | 用 `DSH_SMOKE_ROUTE` + `autoScrollToRelated` 自动滚到底（只在冒烟生效） |
| **冒烟进程判据假阳性** | 截图明明渲染出来了，日志却报 `PROCESS_GONE`，每轮要人工排除 | `simctl spawn launchctl list \| grep <bundle>` 在模拟器里不可靠（App 不一定挂在那个域下）。改用 `simctl launch` 返回的 PID + `kill -0` 探活，并输出 `ALIVE/GONE/UNKNOWN` 小结与截图字节数（`ios-hitomi-smoke.yml`）。换判据后 `run 47643755731`：**ALIVE=23 / GONE=0 / UNKNOWN=0**，之前每轮那种 2–4 条假 GONE 不再出现 |

---

## 9. 已知限制（会写进交付说明，不藏）
1. **必须挂 VPN/代理**，iOS 没有系统代理设置；国内直连 hitomi 与资源域名 TLS 失败。
2. 历史记录只存封面 URL，不带 Referer，重开历史条目封面大概率 404（数据层批次补 `thumbHeaders` 持久化）。
3. 阅读器没有手势增强（点按区域/音量键/缩放），属第二批。当前只有纵向滚动/横向翻页和最基础的进度记忆。
4. 封面磁盘缓存已做（24h），但**正文页不缓存**：重进阅读器会重新拉原图，和 Android 当前口径一致。
   iOS 侧也还没做「预加载下一页」，弱网翻页会比 Android 慢一点。
5. 域名轮换时若自动发现失败，需要去设置手填一次（保存后立即重建源，不用重启 App）。
6. 首次进 H 站要做域名发现（首页 HTML），冷启动可能 1–2 秒，偶尔要 3 次重试（实测最坏 57s 那次是 runner 网络抖动）。
7. 冒烟截图靠 `DSH_SMOKE_ROUTE` 环境变量直接落页，正式包行为不变。
8. **待办**：iOS 的滑动翻页、标签点击、搜索输入仍只能手测——冒烟工作流没有注入/点击能力，
   等有 macOS 真机（或 XCTest UI 测试）再把这几条补成自动化。
