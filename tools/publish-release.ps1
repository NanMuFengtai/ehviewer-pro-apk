#requires -Version 5.1
<#
  把 out\很太之家.apk 发布成 GitHub Release，供 App 的「檢查更新」读取。

  用法：
    .\tools\publish-release.ps1 -Notes "评论分批加载 / N 站标签样式"
    .\tools\publish-release.ps1 -Notes "..." -Force     # 同一构建重新上传

  Tag 规则：build-<git 最后一次提交时间戳>，和 APK 里的 BuildConfig.COMMIT_TIME 一致。
  所以发布前必须先把改动提交（工作树有未提交改动时脚本会提醒）。
#>
param(
    [string]$Notes = "",
    [string]$Repo = "NanMuFengtai/ehviewer-pro-apk",
    [string]$Apk = "",
    [switch]$Force
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($Apk)) {
    $apkName = -join ([char]0x5F88, [char]0x592A, [char]0x4E4B, [char]0x5BB6) # 很太之家
    $Apk = Join-Path $root "out\${apkName}Pro.apk"
}
if (-not (Test-Path $Apk)) { throw "找不到 APK：$Apk" }

$dirty = (& git -C $root status --porcelain) -join ''
if ($dirty) {
    Write-Host "警告：工作树有未提交的改动，发布出去的包可能与 tag 对不上。" -ForegroundColor Yellow
}

$buildTime = (& git -C $root log -1 --format=%ct).Trim()
$commitSha = (& git -C $root log -1 --format=%h).Trim()
$tag = "build-$buildTime"
$sha = (Get-FileHash -Path $Apk -Algorithm SHA256).Hash.ToLower()
$sizeMb = [math]::Round((Get-Item $Apk).Length / 1MB, 1)

$body = @"
$Notes

SHA256: $sha
BUILD_TIME: $buildTime
COMMIT: $commitSha
"@

$notesFile = Join-Path $env:TEMP "ehviewer-release-$buildTime.md"
[System.IO.File]::WriteAllText($notesFile, $body, (New-Object System.Text.UTF8Encoding($false)))

# 资产名固定：客户端只取第一个 .apk 结尾的资产，名字老变就会堆出一串旧包
$assetName = "default.apk"

# gh 不认 "路径#别名" 这种写法，中文路径还会被截断
# （实测 很太之家Pro.apk 上传后变成 Pro.apk）。上传前统一复制到临时目录、
# 再以 default.apk 这个名字传上去，资产名才稳定。
$uploadDir = Join-Path $env:TEMP "ehviewer-release-$buildTime"
New-Item -ItemType Directory -Force -Path $uploadDir | Out-Null
$uploadSrc = Join-Path $uploadDir $assetName
Copy-Item $Apk $uploadSrc -Force
# 注意：PowerShell 5.1 下原生命令往 stderr 写东西会触发 NativeCommandError，
# 这里临时把 ErrorActionPreference 放宽，只看退出码
$prevEap = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
& gh release view $tag --repo $Repo *> $null
$exists = ($LASTEXITCODE -eq 0)
$ErrorActionPreference = $prevEap

$ErrorActionPreference = 'Continue'
if ($exists) {
    if (-not $Force) { throw "Release $tag 已存在；要覆盖上传请加 -Force" }
    Write-Host "覆盖上传到已有 Release $tag ..." -ForegroundColor Cyan
    # 清掉名字不同的旧 apk 资产，否则客户端 firstOrNull 可能拿到旧包；
    # 同名的走 --clobber 原地替换，不会留空窗期
    $stale = (& gh release view $tag --repo $Repo --json assets | ConvertFrom-Json).assets |
        Where-Object { $_.name -like "*.apk" } | ForEach-Object { $_.name }
    foreach ($n in $stale) {
        if (-not [string]::IsNullOrWhiteSpace($n) -and $n -ne $assetName) {
            & gh release delete-asset $tag $n --repo $Repo --yes *> $null
        }
    }
    & gh release upload $tag $uploadSrc --repo $Repo --clobber
} else {
    Write-Host "创建 Release $tag ..." -ForegroundColor Cyan
    & gh release create $tag $uploadSrc --repo $Repo --title "很太之家 $tag" --notes-file $notesFile
}
if ($LASTEXITCODE -ne 0) { throw "gh 发布失败（exit $LASTEXITCODE）" }

# 正文必须跟着资产一起更新。只覆盖资产不刷正文时，客户端会用旧 SHA256
# 去校验新包，结果就是「下載的檔案校驗失敗，已丟棄」。
& gh release edit $tag --repo $Repo --title "很太之家 $tag" --notes-file $notesFile
if ($LASTEXITCODE -ne 0) { throw "刷新 Release 正文失败（exit $LASTEXITCODE）" }

# 以 GitHub 自己算的 digest 回读核对，确认线上就是本地这个包。
# 注意：不要用 --jq 传带双引号的表达式——PowerShell 5.1 调原生命令会把引号吃掉，
# jq 收到 select(.name == default.apk) 就报 "function not defined"。
$info = & gh api "repos/$Repo/releases/tags/$tag" | ConvertFrom-Json
$asset = $info.assets | Where-Object { $_.name -eq $assetName } | Select-Object -First 1
$remoteDigest = if ($null -ne $asset) { [string]$asset.digest } else { "" }
$ErrorActionPreference = $prevEap
if ($remoteDigest -ne "sha256:$sha") {
    throw "线上资产与本地包不一致：本地 sha256:$sha，线上 $remoteDigest"
}

Write-Host ""
Write-Host "已发布：https://github.com/$Repo/releases/tag/$tag" -ForegroundColor Green
Write-Host "  tag        $tag"
Write-Host "  commit     $commitSha"
Write-Host "  APK        $sizeMb MB"
Write-Host "  SHA256     $sha"
Write-Host ""
Write-Host "手机打开 App → 设置 → 检查更新 即可看到这一版。"
