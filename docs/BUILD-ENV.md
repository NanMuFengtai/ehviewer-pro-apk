# 构建环境（Windows / 很太之家 Pro）

> 本文是「从零到出包」的唯一入口文档。换机器、重装系统、新同事接手，照本文命令逐条执行即可复现。
> 适用范围：`D:\dev\EhViewerPro`（很太之家 Pro，`moe.tarsin.ehviewer.pro`），项目原文见 `docs/ENV-SETUP.md`（那份是老项目 `D:\dev\EhViewer` 的记录，路径与产物名不同，不要混用）。

## 0. 结论先说

- 本机（ThinkPad T14 Gen 3 / i7-1260P / 32G / Win11）工具链**已备齐**，全部在 `D:\dev\android-toolchain`，与项目分离，仓库里不带二进制。
- 出 debug 包只需一条命令：`powershell -ExecutionPolicy Bypass -File .\tools\dev-build.ps1`
- 冷启动（全新 clone + 空 build 目录）要编 Rust + CMake 三方库 × 3 个 ABI，**约半小时**；增量改 Kotlin 后重出包约 1–2 分钟。
- 不要直接跑 `.\gradlew`：`rustc` 不在系统 PATH 里，Gradle 的 corrosion 插件会失败。必须走 `dev-build.ps1`（它设好 `JAVA_HOME` / `ANDROID_HOME` / `CARGO_HOME` / `RUSTUP_HOME` 和 PATH）。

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
$env:CARGO_HOME='D:\dev\android-toolchain\cargo'
$env:RUSTUP_HOME='D:\dev\android-toolchain\rustup'
$env:Path="$env:JAVA_HOME\bin;$env:CARGO_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:Path"
D:\dev\android-toolchain\gradle\gradle-9.7.1\bin\gradle.bat --no-daemon --console=plain `
  -p D:\dev\EhViewerPro :app:assembleDebug -PreleaseAbi=arm64-v8a
```

> **坑：`gradle-home\gradle.properties` 里的 `android.injected.build.abi=arm64-v8a` 已经无效。**
> AGP 9.x 不再读这个注入属性，实测仍会 `configureCMakeDebug[x86_64]` / `[arm64-v8a]` / `[armeabi-v7a]` 三个都编。
> 要单 ABI 必须用上面的 `-PreleaseAbi`。所以本地全量 debug 构建比老文档说的慢约 3 倍。

## 5. 回归 / 验收命令清单

提交前（单机跑得动的部分）：

```powershell
.\tools\dev-build.ps1 -Task ":app:assembleDebug"
.\tools\dev-build.ps1 -Task ":app:testDebugUnitTest"
.\tools\dev-build.ps1 -Task ":core:data:testAndroidHostTest"
.\tools\dev-build.ps1 -Task "spotlessCheck"
```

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
| `rustc: command not found` / corrosion 失败 | 直接跑 `gradlew`，PATH 里没有 `cargo\bin` | 用 `dev-build.ps1`，或手工设 `CARGO_HOME`/`RUSTUP_HOME` 并加 PATH |
| CMake 警告「未检测到可用的 WSL 发行版，跳过 libnettle」 | 加密压缩包支持要 WSL | 只影响加密压缩包；普通下载/阅读/图片不受影响。要完整支持的装 WSL |
| AGP 说 `platforms;android-37.0` 未安装但目录在 | 手工解压的 zip 缺 `package.xml` | 按官方格式补 `package.xml` |
| 依赖解析挂起 | Google Maven / Plugin Portal 直连不通 | 依赖阿里云 init 脚本；别把 `gradle-plugin` 塞进依赖仓库 |
| 单 ABI 构建开关不生效 | AGP 9 不再读 `android.injected.build.abi` | 用 `.\tools\dev-build.ps1 -Abi arm64-v8a` |
| `sdkmanager` 首次运行去下 `Android CLI` | 新 CLI 拆分 | 正常，等它下完；离线环境可忽略该提示 |
| **脚本跑成功了但 `out\` 里没有 APK，也没有任何报错** | `.ps1` 存成 UTF-8 **无 BOM**，PowerShell 5.1 按 GBK 解码，中文注释会把后面的代码吃掉一段 | 脚本一律存 **UTF-8 with BOM**（`publish-release.ps1` 早就这么存了）。`dev-build.ps1` 已修 |
| 找不到 APK 产物 | AGP 9 输出在 `app\build\outputs\apk\debug\`，老路径 `intermediates\apk\debug` 已不存在 | 脚本已改指新路径；优先拷 universal 包 |

## 7. CI 现状与待修（2026-12-05 核对）

- `.github/workflows/ci.yml:145` 校验 debug APK 时写死 `--application-id moe.tarsin.ehviewer.debug`。
  Pro 的 `applicationId` 是 `moe.tarsin.ehviewer.pro`，debug 变体加 `.debug` → 实际为 `moe.tarsin.ehviewer.pro.debug`，**这一关必然失败**，要改成新包名。
- `.github/workflows/ios-smoke.yml:108`、`:112` 的 bundle id 还是 `moe.tarsin.ehviewer`，Pro iOS 侧包名要果匠确认后同步。
- `releases.yml` 的 `:app:assembleRelease` 依赖签名 secrets（`ANDROID_KEYSTORE_BASE64` 等），PR 分支没有就只验到 assembleDebug，别把签名失败当代码问题。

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

