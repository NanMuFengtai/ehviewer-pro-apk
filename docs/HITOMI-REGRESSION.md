# hitomi 回归清单（第一批）

> 谁用：渔夫交付 `feat/hitomi-source` 后，由质检按本文逐条跑，结果发群里。
> 契约与实测事实以 `docs/HITOMI.md` 为准；构建环境细节见 `docs/BUILD-ENV.md`（在 `chore/build-env-verify` 分支，合并后自动生效）。
> 本清单里的命令都在本机实测过（2026-12-05），不是抄的。

## 0. 前置

```powershell
cd D:\dev\EhViewerPro-<worktree>
git fetch origin && git switch <待测分支> && git rebase origin/main
copy local.properties ..\   # 若工作区缺 local.properties，内容为 sdk.dir=D:/dev/android-toolchain/sdk
```

工具链固定位置，不要用系统 PATH 里的 java：

| 用途 | 路径 |
| --- | --- |
| JDK 25 | `D:\dev\android-toolchain\jdk\jdk-25.0.5+8` |
| Android SDK | `D:\dev\android-toolchain\sdk` |
| Gradle 9.7.1 | `D:\dev\android-toolchain\gradle\gradle-9.7.1\bin\gradle.bat` |
| adb / emulator | `D:\dev\android-toolchain\sdk\platform-tools\adb.exe`、`sdk\emulator\emulator.exe` |
| aapt2 | `D:\dev\android-toolchain\sdk\build-tools\37.0.0\aapt2.exe` |

构建入口统一用 `tools\dev-build.ps1`（它设好 JAVA_HOME/ANDROID_HOME/CARGO_HOME/RUSTUP_HOME）：

```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass -Force
```

## 1. 静态检查（5 分钟，先跑这个，红了不用往下走）

```powershell
.\tools\dev-build.ps1 -Task spotlessCheck          # 必须 BUILD SUCCESSFUL
.\tools\dev-build.ps1 -Task ":core:common:testAndroidHostTest"
.\tools\dev-build.ps1 -Task ":app:testDebugUnitTest"
```

Rust 侧（Windows 上只能做编译级检查，host 单测编不过，原因见 BUILD-ENV.md §7.4）：

```powershell
cd native\rust
$env:RUSTUP_HOME='D:\dev\android-toolchain\rustup'; $env:CARGO_HOME='D:\dev\android-toolchain\cargo'
cargo fmt --all -- --check
cargo clippy --locked --workspace --target aarch64-linux-android --all-features -- -D warnings
```

`cargo test -p ehviewer_core` 只在 CI（ubuntu）或 WSL 里跑；本机跑会因 `std::os::fd` 编译失败，不是代码问题。

## 2. 单元测试（hitomi 核心，离线）

契约要求见 `docs/HITOMI.md` §6「单测」1–7 条，落点在
`core/common/src/commonTest/kotlin/com/ehviewer/core/source/hitomi/`，夹具在
`core/common/src/commonTest/resources/hitomi/`。

```powershell
.\tools\dev-build.ps1 -Task ":core:common:testAndroidHostTest"
# 看 XML 报告的等价写法：
D:\dev\android-toolchain\gradle\gradle-9.7.1\bin\gradle.bat --no-daemon --console=plain `
  -p . :core:common:testAndroidHostTest
```

证据要求：`core/common/build/test-results/` 下 XML 的 `tests=`、`failures=`、`skipped=`，
以及逐条对应 §6 的 7 个用例名。**允许 skipped 的只有需要真机的用例，一条都不能是 hitomi 解析用例。**

网络隔离自检（保证单测不偷偷联网）：跑测试时断掉代理/`--offline` 也不应变化；
用 `--offline` 跑一遍作为对照：

```powershell
.\tools\dev-build.ps1 -Task ":core:common:testAndroidHostTest" -Offline
```

## 3. 构建 + APK 校验

```powershell
.\tools\dev-build.ps1 -Abi universal      # 模拟器是 x86_64，必须用 universal 包
```

> `-Abi` 是 `chore/build-env-verify` 新加的参数。那个分支还没合进来时用等价命令：
> ```powershell
> D:\dev\android-toolchain\gradle\gradle-9.7.1\bin\gradle.bat --no-daemon --console=plain `
>   -p . :app:assembleDebug -PreleaseAbi=universal
> ```

APK 身份（必须是 Pro 的包名，**不是** `moe.tarsin.ehviewer.debug`）：

```powershell
$A="D:\dev\android-toolchain\sdk\build-tools\37.0.0\aapt2.exe"
& $A dump badging out\很太之家.apk | Select-String "^package:|targetSdk|native-code"
```

期望：

```
package: name='moe.tarsin.ehviewer.pro.debug' versionCode='<≥180106>' versionName='1.15.4x-SNAPSHOT'
targetSdkVersion:'37'
native-code: 'arm64-v8a' 'armeabi-v7a' 'x86_64'
```

JNI / ABI / ELF 对齐 / 签名一次过（CI 同款校验器）：

```powershell
D:\dev\android-toolchain\gradle\gradle-9.7.1\bin\gradle.bat --no-daemon --console=plain `
  -p tools/verification installDist
tools\verification\build\install\verification\bin\verification.bat apks `
  app\build\outputs\apk\debug --sdk "$env:ANDROID_HOME" --debug `
  --application-id moe.tarsin.ehviewer.pro.debug
```

> 本机只跑 `installDist`，不跑 `check`：那 102 个用例里有 72 个是发布/快照状态机，需要 bash + jq（Windows 没有 jq），属环境限制，见 §8。

## 4. 模拟器冒烟（必跑，hitomi 必须挂代理）

### 4.1 起模拟器

```powershell
$adb = "D:\dev\android-toolchain\sdk\platform-tools\adb.exe"
$emu = "D:\dev\android-toolchain\sdk\emulator\emulator.exe"
& $emu -list-avds          # 没有设备就先建：
# & "D:\dev\android-toolchain\sdk\cmdline-tools\latest\bin\avdmanager.bat" create avd -n pro34 -k "system-images;android-34;google_apis;x86_64"
& $emu -avd pro34 -http-proxy http://127.0.0.1:7890 -no-snapshot-load
```

代理没生效的话，另一种方式（`10.0.2.2` 是宿主机在模拟器里的地址）：

```powershell
& $adb shell settings put global http_proxy 10.0.2.2:7890
& $adb shell settings put global http_proxy :0     # 用完清掉
```

装包：

```powershell
& $adb install -r out\很太之家.apk
& $adb shell am start -n moe.tarsin.ehviewer.pro.debug/com.hippo.ehviewer.ui.MainActivity
```

### 4.2 逐条验收（对应 `docs/HITOMI.md` §6「联调」）

| # | 操作 | 通过标准 | 证据 |
| --- | --- | --- | --- |
| 1 | 切到 hitomi，最新页 | 25 张卡、封面缩略图能显示（不是灰块） | 截图 |
| 2 | 热门 / 今天、热门 / 周 | 两个页签都有内容，不串到 E 站数据 | 截图 |
| 3 | 详情 4380650 | 标题、artist、tags 正确，18 页 | 截图 |
| 4 | 阅读第 1 页 → 滑到第 2 页 | 原图能显示、不 404、翻页不卡死 | 截图 |
| 5 | 搜索 `big breasts`；点标签 `female:sole female` | 都有结果 | 截图 |
| 6 | 关掉宿主代理后下拉刷新 | 出错误页 + 重试按钮可用，**不能白屏或崩溃** | 截图 |

截图存 `docs/` 之外（不进仓库）：`adb exec-out screencap -p > smoke-1.png`。

## 5. 失败判定与要抓的日志

| 症状 | 最可能的原因 | 先看哪里 |
| --- | --- | --- |
| 列表空但 HTTP 200 | nozomi `Range` / `Content-Range` 没解析对（25 条/页、int32 大端） | `HITOMI.md` §3.2、日志里的条数 |
| 图片 404 / 灰块 | 漏了 `Referer: https://hitomi.la/`，或用了 `.avif` | `SourceImage.headers` 是否透传到 Coil |
| 全站 404 | 域名轮换，`ltn.gold-usergeneratedcontent.net` 变了 | 首页正则发现逻辑、兜底设置 |
| TLS handshake 失败 | 代理没生效（不是 app 的错） | 先用 `curl -x http://127.0.0.1:7890` 验通路 |
| 崩溃 / ANR | `IOException` 没映射成 `SourceException` | `AndroidRuntime:E` |
| 搜索没结果 | 走了 nozomi 而不是 `galleriesindex` b-tree | `HITOMI.md` §3.3 |

抓日志（本机 App 日志统一走 `AppLog`，tag 固定）：

```powershell
& $adb logcat -c
& $adb logcat -v time AppLog:V AndroidRuntime:E *:S | Tee-Object -FilePath hitomi-smoke.log
```

报告里贴：日志中 hitomi 的每次请求 URL + 状态码 + 耗时；出错时贴完整堆栈，不要只贴一句「失败」。

## 6. 交付格式（发回给码匠）

```
分支：feat/hitomi-source  commit <sha>
静态：spotlessCheck ✅ / core 单测 ✅ / app 单测 ✅ / clippy ✅
单测：7 条用例 全绿（贴 XML tests/failures/skipped）
构建：BUILD SUCCESSFUL，out\很太之家.apk <大小>，包名 moe.tarsin.ehviewer.pro.debug
冒烟：6 条逐条 ✅/❌ + 截图文件名
失败清单：<哪条没过、根因、谁的活>
```

## 7. 本轮已知阻塞（2026-12-05）

- `spotlessCheck` 在 `ios-src`/`2c70cc0` 上是红的，已在 `chore/format-baseline` 修（换行归一 + 文件名规则 + ci 包名）。**这个分支没合进 main 之前，格式检查的红不要算到渔夫头上。**
- CI 的 Rust `sort::tests::original_oracle_all_pairs` 因基线提交不存在而必然失败，已在 `chore/format-baseline` 标 `#[ignore]`，原因写在该 commit 里。
- 模拟器需要系统代理才能连 hitomi，跑冒烟前必须确认 `7890` 通，否则所有失败都是假的。

## 8. verification 校验器在本机的状态（2026-12-05 实测）

- `-p tools/verification check`：**102 个用例、72 个失败**。失败的全是发布/快照状态机（`prepareStateMachine[...]`、`publishStateMachine[...]`），工具的 README 写明它们需要 bash + jq；Windows 上没有 jq。属环境限制，CI（ubuntu）里正常。本机只跑 `installDist` 拿二进制用。
- 依赖镜像：校验器自己的 `build.gradle.kts` 直接写了 `mavenCentral()`，不走 settings 级仓库，国内的 `aliyun-mirrors.gradle` 覆盖不到，直连会 TLS handshake 失败。已补 `D:\dev\android-toolchain\gradle-home\init.d\aliyun-project-repos.gradle`（只对「自带 repositories 的独立工程」生效，主工程不受影响）。
- `verification architecture` 在 `2c70cc0` 上**本来就失败**，不是这次改动引入：

```
Exception in thread "main" java.lang.IllegalArgumentException:
  build-logic\convention\src\main\kotlin\MultiplatformLibraryConventionPlugin.kt: non-Android product target
```

原因：`tools/verification/src/main/kotlin/verification/Checks.kt:81-84` 用正则禁止 `core/*/build.gradle.kts` 与 `build-logic/convention/**` 里出现 `iosXxx(`、`jvm(`、`js(` 等目标注册，
而 `MultiplatformLibraryConventionPlugin.kt:34-35` 注册了 `iosArm64()` / `iosSimulatorArm64()`（给 shared 模块用，受 `enableIosTargets` 控制）。
规则和「iOS 要共用 core」的目标直接冲突，得码匠定：放行 ios 目标、或把 iOS 目标注册挪出约定插件、或给该文件加白名单。在定下来之前，CI 的这一步也是红的。
