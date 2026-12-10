#requires -Version 5.1
<#
  本地调试构建脚本（Windows）。
  用法：
    .\tools\dev-build.ps1                 # 构建 debug APK（三个 ABI 全编）
    .\tools\dev-build.ps1 -Abi arm64-v8a  # 只编 arm64，本地迭代快很多
    .\tools\dev-build.ps1 -Task testDebugUnitTest
    .\tools\dev-build.ps1 -Task lint
  依赖：JDK 25、Android SDK（platform 37.0 / build-tools 37.0.0 / NDK 29 / CMake 3.31.6）、Rust nightly-2026-08-22。
  工具链位置通过下面的默认值或环境变量指定。
#>
param(
    [string]$Task = ':app:assembleDebug',
    [switch]$Offline,
    # 只编一个 ABI，显著缩短本地构建时间（不传则三个 ABI 全编）
    [ValidateSet('arm64-v8a', 'armeabi-v7a', 'x86_64', 'universal')]
    [string]$Abi
)

$ErrorActionPreference = 'Stop'

$toolchain = if ($env:EHVIEWER_TOOLCHAIN) { $env:EHVIEWER_TOOLCHAIN } else { 'D:\dev\android-toolchain' }
$jdk = Join-Path $toolchain 'jdk\jdk-25.0.5+8'
$sdk = Join-Path $toolchain 'sdk'
$gradle = Join-Path $toolchain 'gradle\gradle-9.7.1\bin\gradle.bat'

foreach ($p in @($jdk, $sdk, $gradle)) {
    if (-not (Test-Path $p)) { throw "工具链缺失：$p" }
}

$env:JAVA_HOME = $jdk
$env:ANDROID_HOME = $sdk
$env:ANDROID_SDK_ROOT = $sdk
$env:GRADLE_USER_HOME = Join-Path $toolchain 'gradle-home'
$env:CARGO_HOME = Join-Path $toolchain 'cargo'
$env:RUSTUP_HOME = Join-Path $toolchain 'rustup'
$env:Path = "$jdk\bin;$env:CARGO_HOME\bin;$sdk\platform-tools;$toolchain\gradle\gradle-9.7.1\bin;$env:Path"

$projectRoot = Split-Path -Parent $PSScriptRoot
Write-Host "JAVA_HOME   = $env:JAVA_HOME" -ForegroundColor Cyan
Write-Host "ANDROID_HOME= $env:ANDROID_HOME" -ForegroundColor Cyan
Write-Host "task        = $Task" -ForegroundColor Cyan

$args = @('--no-daemon', '--console=plain', '-p', $projectRoot, $Task)
if ($Abi) { $args = @("-PreleaseAbi=$Abi") + $args }
if ($Offline) { $args = @('-offline') + $args }

& $gradle @args
$code = $LASTEXITCODE

# 出包后统一改名，产物固定为 out\HentaiWorld.apk（安装后显示的名字同样是「HentaiWorld」）
if ($code -eq 0 -and $Task -eq ':app:assembleDebug') {
    # AGP 9 的产物在 outputs\apk\debug（intermediates\apk\debug 这个老路径已不存在，别再找它）。
    # 有 universal 包就优先拷贝它：一个文件任何设备都能装。
    $apkDir = Join-Path $projectRoot 'app\build\outputs\apk\debug'
    $apk = Get-ChildItem $apkDir -Filter '*universal*.apk' -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $apk) {
        $apk = Get-ChildItem $apkDir -Filter '*.apk' -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
    }
    if ($apk) {
        $outDir = Join-Path $projectRoot 'out'
        New-Item -ItemType Directory -Force -Path $outDir | Out-Null
        # 品牌改成 HentaiWorld 之后产物名直接用 ASCII，不再用码点拼（这本来是为了绕
        # PowerShell 5.1 按 ANSI 读脚本导致的中文乱码，改成英文名之后这个坑一起没了）
        $appName = "HentaiWorld"
        $target = Join-Path $outDir "$appName.apk"
        Copy-Item $apk.FullName $target -Force
        Write-Host "APK -> $target ($([math]::Round($apk.Length / 1MB, 1)) MB, $($apk.Name))" -ForegroundColor Green
    } else {
        Write-Warning "没有找到 APK，检查目录：$apkDir"
    }
}

exit $code
