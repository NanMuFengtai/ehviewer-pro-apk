# 构建环境（Windows / 很太之家 Pro）

> 本文是「从零到出包」的唯一入口文档。换机器、重装系统、新同事接手，照本文命令逐条执行即可复现。
> 适用范围：`D:\dev\EhViewerPro`（很太之家 Pro，`moe.tarsin.ehviewer.pro`），项目原文见 `docs/ENV-SETUP.md`（那份是老项目 `D:\dev\EhViewer` 的记录，路径与产物名不同，不要混用）。

## 0. 结论先说

- 本机（ThinkPad T14 Gen 3 / i7-1260P / 32G / Win11）工具链**已备齐**，全部在 `D:\dev\android-toolchain`，与项目分离，仓库里不带二进制。
- 出 debug 包只需一条命令：`powershell -ExecutionPolicy Bypass -File .\tools\dev-build.ps1`
- 冷启动（全新 clone + 空 build 目录）要编 Rust + CMake 三方库 × 3 个 ABI，**约半小时**；增量改 Kotlin 后重出包约 1–2 分钟。
- 不要直接跑 `.\gradlew`：`rustc` 不在系统 PATH 里，Gradle 的 corrosion 插件会失败。必须走 `dev-build.ps1`（它设好 `JAVA_HOME` / `ANDROID_HOME` / `GRADLE_USER_HOME` / `CARGO_HOME` / `RUSTUP_HOME` 和 PATH，完整清单见 §4.2）。

## 1. 工具链位置与版本

| 组件 | 版本 | 路径 |
| --- | --- | --- |
| JDK | Temurin 25.0.5+8 (LTS) | `D:\dev\android-toolchain\jdk\jdk-25.0.5+8` |
| Android SDK | platform `android-37.0` | `D:\dev\android-toolchain\sdk` |
| Build-Tools | 37.0.0 | `sdk\build-tools\37.0.0` |
| Platform-Tools | 37.0.3 | `sdk\platform-tools` |
| NDK | 29.0.14206865 (r29) | `sdk\ndk\29.0.14206865` |
| CMake | 3.22.1 / 3.31.6 | `sdk\cmake\3.22.1`、`sdk\cmake\3.31.6` |
| Gradle | 9.7.1（脚本直接调用，不走 wrapper 下载） | `D:\dev\android-toolchain\gradle\gradle-9.7.1` |
| Rust | nightly-2026-08-22 (rustc 1.100.0-nightly c656540d6) | `D:\dev\android-toolchain\rustup`、`...\cargo` |
| Rust 目标 | `aarch64-linux-android`、`thumbv7neon-linux-androideabi`、`x86_64-linux-android` | 同上 |
| Gradle 用户目录 | 依赖缓存 + 阿里云镜像 init 脚本 | `D:\dev\android-toolchain\gradle-home` |

### 1.1 版本实证（本机实际输出）

```
> D:\dev\android-toolchain\jdk\jdk-25.0.5+8\bin\java -version
openjdk version "25.0.5" 2026-10-20 LTS
OpenJDK Runtime Environment Temurin-25.0.5+8 (build 25.0.5+8-LTS)
OpenJDK 64-Bit Server VM Temurin-25.0.5+8 (build 25.0.5+8-LTS, mixed mode, sharing)

> sdkmanager --list_installed      # 只摘相关行
  build-tools/37.0.0                       37.0.0          Android SDK Build-Tools 37
  cmake/3.22.1                             3.22.1          CMake 3.22.1
  cmake/3.31.6                             3.31.6          CMake 3.31.6
  cmdline-tools/latest                     24.0.0          Android SDK Command-line Tools (latest)
  ndk/29.0.14206865                        29.0.14206865   NDK (Side by side) 29.0.14206865
  platform-tools                           37.0.3          Android SDK Platform-Tools
  platforms/android-37.0                   2.0.0           Android SDK Platform 37.0

> rustup show            # 在 D:\dev\EhViewerPro 下执行
active toolchain
----------------
name: nightly-2026-08-22-x86_64-pc-windows-msvc
active because: overridden by 'D:\dev\EhViewerPro\rust-toolchain.toml'
installed targets:
  aarch64-linux-android
  thumbv7neon-linux-androideabi
  x86_64-linux-android
  x86_64-pc-windows-msvc

> gradle --version
Gradle 9.7.1
Launcher JVM:  25.0.5 (Eclipse Adoptium 25.0.5+8-LTS)
OS:            Windows 11 10.0 amd64
```

## 2. 从零安装（新机器照抄）

### 2.1 JDK 25

Temurin 25 LTS（解压版即可，不要装进带中文/空格的路径）：

```
https://api.adoptium.net/v3/binary/latest/25/ga/windows/x64/jdk/hotspot/normal/eclipse
```

解开到 `D:\dev\android-toolchain\jdk\jdk-25.0.5+8`。`.java-version` 里写的是 `25`，CI 用 `setup-java` 读这个文件，本地保持大版本一致即可。

### 2.2 Android SDK 组件

```powershell
$env:JAVA_HOME = 'D:\dev\android-toolchain\jdk\jdk-25.0.5+8'
$sdk = 'D:\dev\android-toolchain\sdk'
D:\dev\android-toolchain\sdk\cmdline-tools\latest\bin\sdkmanager.bat --sdk_root=$sdk `
  "platforms;android-37.0" "build-tools;37.0.0" "ndk;29.0.14206865" `
  "cmake;3.22.1" "cmake;3.31.6" "platform-tools"
D:\dev\android-toolchain\sdk\cmdline-tools\latest\bin\sdkmanager.bat --sdk_root=$sdk --licenses
```

国内直连 Google 源经常挂起，可用腾讯镜像下 zip 再手工解压（`platforms/android-37.0`、`ndk/29.0.14206865`、`cmake/3.31.6`）。
**注意：官方 zip 里没有 `package.xml`，AGP 会认为"未安装"并重新下载**，必须按官方格式补一个（老项目 `docs/ENV-SETUP.md` 有记录，本机已补好）。
另外 `sdkmanager` 现在会提示自己已废弃、首次运行还会下 `Android CLI`，属正常，不影响上面命令。

### 2.3 Rust（版本由 `rust-toolchain.toml` 锁定）

```powershell
$env:RUSTUP_HOME = 'D:\dev\android-toolchain\rustup'
$env:CARGO_HOME  = 'D:\dev\android-toolchain\cargo'
rustup toolchain install nightly-2026-08-22 --profile minimal
rustup target add --toolchain nightly-2026-08-22 `
  aarch64-linux-android thumbv7neon-linux-androideabi x86_64-linux-android
```

> **坑：目标名不是 `armv7-linux-androideabi`。**
> 项目 `rust-toolchain.toml` 要的是 `thumbv7neon-linux-androideabi`（armeabi-v7a 用 NEON），和 CI `ci.yml` 里 clippy 的循环一致。加错名字不会报错，但构建时会因缺 `rust-std` 失败。

### 2.4 Gradle

用发行版 `gradle-9.7.1` 解压到 `D:\dev\android-toolchain\gradle\gradle-9.7.1`（脚本里 `$gradle` 指向它的 `bin\gradle.bat`）。不要依赖 `gradlew` 的在线下载。

### 2.5 依赖镜像（国内必需）

`D:\dev\android-toolchain\gradle-home\init.d\aliyun-mirrors.gradle` 会在 settings 解析前把仓库替换成阿里云：

- 插件：`gradle-plugin`、`google`、`central`、`public`
- 依赖：`google`、`central`、`public`

**别把 `gradle-plugin` 加进依赖仓库列表**——它有些模块只镜像了 POM，会挡住真正的构件。
CMake `FetchContent`（libarchive / libwebp / xz / corrosion）走 GitHub，国内建议配镜像：

```bash
git config --global url."https://ghproxy.net/https://github.com/".insteadOf "https://github.com/"
```

（本机当前没配这条，仍能编过；网络抽风时优先怀疑这里。）

## 3. 仓库侧准备

`local.properties` 不进 git，必须自己生成：

```properties
sdk.dir=D:/dev/android-toolchain/sdk
```

`dev-build.ps1` 会自己设 `ANDROID_HOME`，但 AGP 仍会读 `local.properties`，缺了会直接报错。

## 4. 构建

```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass -Force
cd D:\dev\EhViewerPro

.\tools\dev-build.ps1                          # debug APK
.\tools\dev-build.ps1 -Task testDebugUnitTest  # 只跑单测
.\tools\dev-build.ps1 -Task spotlessCheck      # 只查格式
```

脚本做的三件事：设环境变量 → 调 `gradle-9.7.1\bin\gradle.bat --no-daemon --console=plain -p <项目根> <Task>` → 成功后把 APK 改名拷到 `out\`。
产物：`out\很太之家.apk`（脚本打印大小），原始产物在 `app\build\intermediates\apk\debug\*.apk`。

工具链不在默认位置时用环境变量覆盖：`$env:EHVIEWER_TOOLCHAIN = 'E:\tools\android-toolchain'`。

### 4.1 只编一个 ABI（省时间）

```powershell
.\tools\dev-build.ps1 -Abi arm64-v8a      # 只编 arm64，手机测试够用
.\tools\dev-build.ps1                     # 不传 = 三个 ABI 全编 + universal 包
```

`-Abi` 取值 `arm64-v8a` / `armeabi-v7a` / `x86_64` / `universal`，脚本内部转成 Gradle 的 `-PreleaseAbi=`。
实测：三个 ABI 全编冷启动 7m57s，同一棵源码改 Kotlin 后单 ABI 增量 19–32s。

等价手工命令（不想用脚本时）：

```powershell
$env:JAVA_HOME='D:\dev\android-toolchain\jdk\jdk-25.0.5+8'
$env:ANDROID_HOME='D:\dev\android-toolchain\sdk'
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$env:GRADLE_USER_HOME='D:\dev\android-toolchain\gradle-home'
$env:CARGO_HOME='D:\dev\android-toolchain\cargo'
$env:RUSTUP_HOME='D:\dev\android-toolchain\rustup'
$env:Path="$env:JAVA_HOME\bin;$env:CARGO_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:Path"
D:\dev\android-toolchain\gradle\gradle-9.7.1\bin\gradle.bat --no-daemon --console=plain `
  -p D:\dev\EhViewerPro :app:assembleDebug -PreleaseAbi=arm64-v8a
```

> **坑：`gradle-home\gradle.properties` 里的 `android.injected.build.abi=arm64-v8a` 已经无效。**
> AGP 9.x 不再读这个注入属性，实测仍会 `configureCMakeDebug[x86_64]` / `[arm64-v8a]` / `[armeabi-v7a]` 三个都编。
> 要单 ABI 必须用上面的 `-PreleaseAbi`。所以本地全量 debug 构建比老文档说的慢约 3 倍。

### 4.2 环境自检：编不过先查这五个变量（2026-12-10 补）

五个变量缺一个都会红，而红的样子长得像 native 编译失败——所以先花 30 秒自检，别一头钻进代码。

```powershell
$env:JAVA_HOME        = 'D:\dev\android-toolchain\jdk\jdk-25.0.5+8'
$env:ANDROID_HOME     = 'D:\dev\android-toolchain\sdk'
$env:GRADLE_USER_HOME = 'D:\dev\android-toolchain\gradle-home'
$env:CARGO_HOME       = 'D:\dev\android-toolchain\cargo'
$env:RUSTUP_HOME      = 'D:\dev\android-toolchain\rustup'
$env:Path = "D:\dev\android-toolchain\cargo\bin;$env:Path"   # corrosion 找 rustc 靠这条
```

```powershell
rustc --version   # 期望 rustc 1.100.0-nightly (c656540d6 2026-08-21)
cargo --version   # 期望 cargo 1.100.0-nightly (514c56dd7 2026-08-19)
java  -version    # 期望 openjdk 25.0.5
```

各变量缺了会怎样：

| 变量 | 缺了的表现 |
| --- | --- |
| `JAVA_HOME` | 配置阶段就红，报找不到 JDK |
| `ANDROID_HOME` | `SDK location not found`（`local.properties` 能兜住，但也只兜这一项） |
| `GRADLE_USER_HOME` | **不报错**，但绕过 `gradle-home\init.d\aliyun-mirrors.gradle`，依赖直连 Google / Plugin Portal → 挂起或超时 |
| `CARGO_HOME` + `cargo\bin` 进 PATH | corrosion 红：`rustc: command not found` / `Failed to run rustc` |
| `RUSTUP_HOME` | 能找到 rustc 但找不到 `rust-toolchain.toml` 指定的 nightly，报 toolchain 未安装 |

> **一句话记法：报错看着像 native 编译失败（`configureCMakeDebug[abi]` 红、corrosion 拉不起来、`rustc: command not found`），先查环境变量，再查代码。**
> 2026-12-10 又栽过一次：另开一个干净 worktree 做验证，第一次 `assembleDebug` 直接红在 `configureCMakeDebug`，差点当成代码或 NDK 问题；带齐上面五个变量，同一个 commit 顺利编完。

**耗时基线（带齐环境后，同一台机器）**：

| 场景 | 耗时 | 记录 |
| --- | --- | --- |
| `:app:assembleDebug` 冷构建（全新 worktree、空 build 目录、三 ABI 全编） | **17m26s** | 2026-12-10，commit `9d13f87`，worktree `D:\dev\EhViewerPro-favreal` |
| `:app:assembleRelease` 增量 | 约 **2.5 分钟** | 2026-12-10 |
| 全 ABI 冷构建（依赖缓存已热、CMake 三方库已下） | 7m57s | 见 §8 附录 A，2026-12-05 |

> 17m26s 与 7m57s 的差不在代码：前者是真正意义上的第一次——Gradle 依赖、CMake `FetchContent`（libarchive / libwebp / xz / corrosion）和 Rust 目标全都要现下现编。换机器或新 worktree 排时间时按 **17 分钟上限**算，别按 8 分钟估。

> 路径提醒：主工作树现在叫 `D:\dev\EhViewerPro-main`（本文正文里写的老路径 `D:\dev\EhViewerPro` 按需替换，验证用的临时 worktree 同理）。

## 5. 回归 / 验收命令清单

提交前（单机跑得动的部分）：

```powershell
.\tools\dev-build.ps1 -Task ":app:assembleDebug"
.\tools\dev-build.ps1 -Task ":app:testDebugUnitTest"
.\tools\dev-build.ps1 -Task ":core:data:testAndroidHostTest"
.\tools\dev-build.ps1 -Task "spotlessCheck"
```

2026-12-05 在本分支的实测状态（不是推测）：

| 命令 | 结果 |
| --- | --- |
| `:app:assembleDebug` | ✅ BUILD SUCCESSFUL |
| `:app:testDebugUnitTest` | ✅ BUILD SUCCESSFUL（1m） |
| `cargo clippy --target aarch64-linux-android -D warnings` | ✅ 24s 通过 |
| `spotlessCheck` | ❌ FAILED —— 仓库换行不一致 + 一处文件名违规，见 §7.1（跟环境无关，CI 同样会挂） |
| `cargo test -p ehviewer_core`（Windows host） | ❌ 编不过，代码用了 Unix 专用 API，见 §7.4 |

Rust 侧（需要 `CARGO_HOME`/`RUSTUP_HOME`、在 `native/rust` 下）：

```powershell
cargo fmt --all -- --check
cargo test --locked -p ehviewer_core
cargo test --locked --features jvm --lib
cargo clippy --locked --workspace --target aarch64-linux-android --all-features -- -D warnings
```

CI 同款（`tools/verification` 那个 Kotlin 校验器，本地也能跑）：

```powershell
.\tools\dev-build.ps1 -Task "architecture"   # 注意：verification 是独立 gradle 工程，需在其目录下跑
```

出包验收看四点：`BUILD SUCCESSFUL`、APK 存在且大小合理、`aapt2 dump badging` 的 `package name` / `versionCode` 对得上、`lib/<abi>/libehviewer.so` 在包里。

## 6. 已知坑汇总

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| `rustc: command not found` / corrosion 失败 / `configureCMakeDebug` 红 | 五个环境变量没带齐（`cargo\bin` 不在 PATH 里最常见） | 用 `dev-build.ps1`，或按 **§4.2** 手工设齐；先查环境再查代码 |
| CMake 警告「未检测到可用的 WSL 发行版，跳过 libnettle」 | 加密压缩包支持要 WSL | 只影响加密压缩包；普通下载/阅读/图片不受影响。要完整支持的装 WSL |
| AGP 说 `platforms;android-37.0` 未安装但目录在 | 手工解压的 zip 缺 `package.xml` | 按官方格式补 `package.xml` |
| 依赖解析挂起 | Google Maven / Plugin Portal 直连不通 | 依赖阿里云 init 脚本；别把 `gradle-plugin` 塞进依赖仓库 |
| 单 ABI 构建开关不生效 | AGP 9 不再读 `android.injected.build.abi` | 用 `.\tools\dev-build.ps1 -Abi arm64-v8a` |
| `sdkmanager` 首次运行去下 `Android CLI` | 新 CLI 拆分 | 正常，等它下完；离线环境可忽略该提示 |
| **脚本跑成功了但 `out\` 里没有 APK，也没有任何报错** | `.ps1` 存成 UTF-8 **无 BOM**，PowerShell 5.1 按 GBK 解码，中文注释会把后面的代码吃掉一段 | 脚本一律存 **UTF-8 with BOM**（`publish-release.ps1` 早就这么存了）。`dev-build.ps1` 已修 |
| 找不到 APK 产物 | AGP 9 输出在 `app\build\outputs\apk\debug\`，老路径 `intermediates\apk\debug` 已不存在 | 脚本已改指新路径；优先拷 universal 包 |
| **模拟器连本地 WebDAV 测试服务总回 502** | 模拟器配了全局代理（`settings get global http_proxy` 常见是 `10.0.2.2:7890`，指向宿主机的代理工具），连 `10.0.2.2:18080` 的请求也被代理转走 | 设备上真要连本地服务，先 `adb shell settings put global http_proxy :0`，用完再设回去。另一条路是 `adb reverse tcp:18080 tcp:18080` 然后用 `127.0.0.1:18080`，但代理同样会劫持，还是得关 |

## 7. CI 现状与待修（2026-12-05 核对）

`main` 上最近一次 push 的 CI 是**红的**（run 47502790471，1m18s 失败）。本地复现后确认是两个独立原因，都跟环境无关：

### 7.1 格式检查（spotlessCheck）在两边都过不了

- **仓库里 6 个 `.kt` 文件按 CRLF 入库**（`git ls-files --eol` 显示 `i/crlf`）：
  `app/src/main/kotlin/com/hippo/ehviewer/{image/Image.kt, ui/Theme.kt, ui/reader/ReaderGeneralSetting.kt, ui/reader/Widget.kt, ui/screen/UpdateScreen.kt, util/CrashHandler.kt}`
  CI（Linux）期望 LF → 这 6 个文件必挂。
- **`Spotless.kt` 没固定 `lineEndings`**，Spotless 8 默认 `PLATFORM_NATIVE`：Windows 上期望 CRLF、Linux 上期望 LF。
  所以本机 Windows 跑 `spotlessCheck` 时，所有 LF 文件全被判违规（实测 `:app:spotlessKotlinCheck`、`:core:common:spotlessKotlinGradleCheck` 均 FAILED）。
- **一处真实违规**（与换行无关，两个平台都会挂）：
  `app/src/main/kotlin/com/hippo/ehviewer/nhentai/NhentaiDateSearch.kt` → `ktlint(standard:filename) File 'NhentaiDateSearch.kt' contains a single top level declaration and should be named 'NhentaiDateIndex.kt'`

三步修法（我已在本地验证每条可行性，未提交，等拍板）：

1. `build-logic/convention/src/main/kotlin/com/ehviewer/Spotless.kt` 加 `lineEndings = LineEnding.UNIX`（import `com.diffplug.spotless.LineEnding`，注意类名是 `LineEnding` 不是 `LineEndings`）；
2. `git add --renormalize .` 把那 6 个 CRLF 文件按 LF 重新入库（`spotlessApply` 会顺手改，但会带进 27 个文件的空白修正，见下）；
3. 改 `NhentaiDateSearch.kt` 文件名（或把顶层声明并进同包其它文件，或 `suppressLintsFor`）。

> 跑 `spotlessApply` 一次的代价：33 个文件变动，其中 6 个是 CRLF→LF、27 个是 ktlint 空白/换行修正（`Image.kt` 398 行、`UpdateScreen.kt` 490 行都是纯换行）。
> 建议挑一个没人正在改这些文件的时机做，否则会和别人的分支打架。

### 7.2 Rust 测试缺基线文件

CI 的 `cargo test --locked -p ehviewer_core` 挂在：

```
test sort::tests::original_oracle_all_pairs ... FAILED
thread panicked at core/src/../tests/support/mod.rs:14:5:
Missing test baseline; fetch full Git history: fatal: path 'native/test-fixtures/sort-oracle.json'
does not exist in '8fdfb6c5550fab506759a5587b1c8ee4050f507e'
```

即排序 oracle 测试要从 git 历史里取 `native/test-fixtures/sort-oracle.json`，但那个提交里没有这个文件。
要码匠确认：是补 fixture 进仓库，还是把这个 oracle 测试标 `#[ignore]`（它现在对所有人都是红的）。

### 7.3 包名对不上

- `.github/workflows/ci.yml:145` 校验 debug APK 写死 `--application-id moe.tarsin.ehviewer.debug`；
  Pro 实际是 `moe.tarsin.ehviewer.pro.debug`（`applicationId = moe.tarsin.ehviewer.pro` + debug 后缀）→ 这一关改了包名之后必挂。
- `.github/workflows/ios-smoke.yml:108`、`:112` 的 bundle id 还是 `moe.tarsin.ehviewer`，等果匠确认 Pro 的 iOS bundle id。
- `releases.yml` 的 `:app:assembleRelease` 依赖签名 secrets，PR 分支没有就只验到 assembleDebug。

### 7.4 Windows 上跑不了 Rust host 测试

`cargo test -p ehviewer_core` 在 Windows 上直接编译失败：

```
error[E0432]: unresolved import `std::os::fd`
error[E0425]: cannot find type `mode_t` in crate `libc`
error[E0599]: no associated function or constant named `from_raw_fd` found for struct `File`
```

这套代码用的是 Unix 专用 API（`std::os::fd`、`mode_t`、`fcntl`），host 目标是 Windows 时编不过。
本机能跑的等价检查是 **Android target 的 clippy**（实测 24s 通过）：

```powershell
cd native\rust
$env:RUSTUP_HOME='D:\dev\android-toolchain\rustup'; $env:CARGO_HOME='D:\dev\android-toolchain\cargo'
cargo clippy --locked --workspace --target aarch64-linux-android --all-features -- -D warnings
```

Rust 单测只能在 CI（ubuntu）或 WSL 里跑。


## 8. 附录 A：验证记录

### 2026-12-05 冷启动复验（分支 `chore/build-env-verify`）

在 `D:\dev\EhViewerPro-verify`（独立 worktree，全新 build 目录、无本地缓存）执行：

```powershell
cd D:\dev\EhViewerPro-verify
powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\dev-build.ps1
```

结果：

```
JAVA_HOME   = D:\dev\android-toolchain\jdk\jdk-25.0.5+8
ANDROID_HOME= D:\dev\android-toolchain\sdk
task        = :app:assembleDebug
BUILD SUCCESSFUL in 7m 57s
106 actionable tasks: 74 executed, 32 from cache
```

产物（AGP 9 的 split 输出，四个都在）：

| 文件 | 大小 |
| --- | --- |
| `app\build\outputs\apk\debug\app-arm64-v8a-debug.apk` | 105.3 MB |
| `app\build\outputs\apk\debug\app-armeabi-v7a-debug.apk` | 99.2 MB |
| `app\build\outputs\apk\debug\app-x86_64-debug.apk` | 108.5 MB |
| `app\build\outputs\apk\debug\app-universal-debug.apk` | 131.2 MB |
| `out\很太之家.apk`（脚本拷的 universal） | 131.2 MB / 137,532,038 字节 |

`aapt2 dump badging` 关键项：

```
package: name='moe.tarsin.ehviewer.pro.debug' versionCode='180105' versionName='1.15.41-SNAPSHOT'
compileSdkVersion='37'  targetSdkVersion:'37'
application-label:'很太之家'
launchable-activity: name='com.hippo.ehviewer.ui.MainActivity'
lib/arm64-v8a/libehviewer.so  14.3 MB
```

增量复测（改完脚本、源码未动）：

```
.\tools\dev-build.ps1 -Abi arm64-v8a   → BUILD SUCCESSFUL in 30s
.\tools\dev-build.ps1                  → BUILD SUCCESSFUL in 17s（全 UP-TO-DATE + 拷贝）
APK -> D:\dev\EhViewerPro-verify\out\很太之家.apk (131.2 MB, app-universal-debug.apk)
```


## iOS 编译的强制检查（改 core 的枚举 / 密封类 / 并发原语时）

core 是双端共用的，Android 侧改动经常在 iOS 上当场编不过，而本机（Windows）编不了 iOS，
只有 macOS runner 的 `Build Kotlin framework (simulator arm64)` 这一步会照出来。

已经踩过三次：

| 改动 | iOS 报什么 | 修在哪 |
| --- | --- | --- |
| `ResearchSource.PICACG`（渔夫 `43506e5`） | 穷尽 `when` 少分支：`must be exhaustive. Add the 'PICACG' branch` | `c255645`（iOS `ResearchSheet.kt`） |
| `PicacgFake` 用 `java.util.concurrent...` + `@Volatile`（渔夫 `3331d52`） | `Unresolved reference 'java'` / `'Volatile'` | `ccb264f`（改 `AtomicReference` + `kotlin.concurrent.Volatile`） |
| `PicacgSession` 的 `@Volatile`（更早） | 同上 | `91ad053` |

**规矩：PR 里只要动了 `core/` 的枚举、密封类，或 commonMain 里的并发原语（`@Volatile`、`java.*`、`synchronized`），必须附一次 iOS CI 结果。**

```bash
gh workflow run ios-hitomi-smoke.yml --ref <分支>
gh run view <run-id> --json jobs -q '.jobs[].steps[]|(.number|tostring)+" "+.name+" "+(.conclusion//"")'
# 第 6 步 Build Kotlin framework (simulator arm64) 必须是 success
```

JVM 单测（`:core:common:testAndroidHostTest`）**照不出**这类问题：JVM 上 `java.*` 和 `@Volatile` 都是合法的。

---

## CI 耗时基线口径（2026-12-08 起）

**不看单次绝对值，看同提交两次里较快的那次。** 同一个提交 `010c318` 跑了两遍：

| | 总耗时 | Build verification tools | Check, test, lint and build |
| --- | --- | --- | --- |
| attempt 1 | 1257s（20.9 分） | 124s | **972s** |
| attempt 2 | 541s（9 分） | 88s | **356s** |
| `1f4b911` | 857s（14.3 分） | 84s | 662s |

同一提交差 **2.7 倍**，差的是 runner 缓存与排队，不是我们的代码。所以：

- **退化的判据**：同一提交重跑一次，取较小值；比历史同口径的值高 20% 以上才叫退化。
- 拿不到重跑时，只看固定开销那几项（`Verify Kotlin boundaries`、`Verify APK identity…`、
  `native-debug-symbols` 合并这类不依赖缓存的步骤），别拿主步绝对值说话。
- 「主步超过 N 秒就拆任务」这种阈值没有意义——它测的是 runner，不是我们。

查重跑的命令：

```bash
gh run rerun <run-id> -R NanMuFengtai/ehviewer-pro-apk
gh api repos/NanMuFengtai/ehviewer-pro-apk/actions/runs/<id>/attempts/2/jobs \
  -q '.jobs[].steps[] | select(.name|test("Check, test, lint")) | [.started_at,.completed_at] | @tsv'
```

另一个坑：**`gh run view` 的 `status` 会滞后**，`010c318` 的 attempt 1 在日志齐全后仍显示
`in_progress` 十几分钟，结果最后是 success。判定只看 `conclusion`，或直接看 `--json jobs`。
