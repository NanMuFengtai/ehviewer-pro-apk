#!/usr/bin/env bash
# HentaiWorld 换品牌 / 报毒治理的可复现比对。
#
# 用法：
#   bash tools/qa-brand-check.sh <旧包.apk> <新包.apk>
#
# 输出：包名、显示名、版本、签名证书摘要、allowBackup、高危权限的存在情况，
#       以及两份 APK 的权限差集（多了什么 / 少了什么）。
#
# 为什么单独写：报毒（a.gray.BulimiaTGen.h）在模拟器上复现不出来，能拿出的硬证据
# 就是「签名换了、权限少了、包名变了」这三样，必须能用一条命令重复出来。

set -uo pipefail

OLD="${1:?用法: qa-brand-check.sh <旧包.apk> <新包.apk>}"
NEW="${2:?用法: qa-brand-check.sh <旧包.apk> <新包.apk>}"

BT="${BUILD_TOOLS:-/d/dev/android-toolchain/sdk/build-tools/37.0.0}"
AAPT="$BT/aapt.exe"
AAPT2="$BT/aapt2.exe"   # xmltree 只有 aapt2 的输出好解析
APKSIGNER="$BT/apksigner.bat"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# 中文文件名过不了 aapt 的参数，先拷成 ASCII
cp "$OLD" "$TMP/old.apk"
cp "$NEW" "$TMP/new.apk"
OLD="$TMP/old.apk"
NEW="$TMP/new.apk"

field() { # field <apk> <grep 模式>
    "$AAPT" dump badging "$1" 2>/dev/null | grep -E "$2" | head -1
}

perms() { # perms <apk> -> 排序后的权限名
    # 必须用 aapt2：aapt(v1) 的 badging 会把 WRITE_EXTERNAL_STORAGE 隐含带出的
    # READ_EXTERNAL_STORAGE 也打成 uses-permission，导致「已经删掉的权限」假阳性。
    "$AAPT2" dump permissions "$1" 2>/dev/null |
        sed -n "s/^uses-permission: name='\([^']*\)'.*/\1/p" | sort -u
}

allow_backup() {
    "$AAPT2" dump xmltree --file AndroidManifest.xml "$1" 2>/dev/null |
        grep -oE 'allowBackup\(0x01010280\)=[a-z]+' | head -1 |
        sed 's/.*=//'
}

signer() {
    "$APKSIGNER" verify --print-certs "$1" 2>/dev/null |
        grep -oE 'certificate SHA-256 digest: [0-9a-f]+' | head -1 |
        sed 's/.*: //'
}

echo "== 包标识"
for f in "$OLD" "$NEW"; do
    tag=$([ "$f" = "$OLD" ] && echo "旧" || echo "新")
    pkg=$(field "$f" "^package:" | sed -E "s/^package: name='([^']*)'.*/\1/")
    ver=$(field "$f" "^package:" | sed -E "s/.*versionName='([^']*)'.*/\1/")
    vc=$(field "$f" "^package:" | sed -E "s/.*versionCode='([^']*)'.*/\1/")
    label=$(field "$f" "^application-label:" | sed -E "s/^application-label:'([^']*)'.*/\1/")
    printf '  %s  package=%s  label=%s  version=%s(%s)\n' "$tag" "$pkg" "$label" "$ver" "$vc"
done

echo
echo "== 签名证书（SHA-256）"
printf '  旧  %s\n  新  %s\n' "$(signer "$OLD")" "$(signer "$NEW")"

echo
echo "== allowBackup（期望：false）"
printf '  旧  %s\n  新  %s\n' "$(allow_backup "$OLD")" "$(allow_backup "$NEW")"

echo
echo "== 高危权限（期望：新包里一个都没有）"
for p in REQUEST_INSTALL_PACKAGES WRITE_EXTERNAL_STORAGE READ_EXTERNAL_STORAGE; do
    o=$(perms "$OLD" | grep -c "$p")
    n=$(perms "$NEW" | grep -c "$p")
    printf '  %-26s 旧=%s 新=%s\n' "$p" "$o" "$n"
done

echo
echo "== 权限差集（只列差异；- 表示新包没有）"
perms "$OLD" > "$TMP/p.old"
perms "$NEW" > "$TMP/p.new"
diff "$TMP/p.old" "$TMP/p.new" | grep -E '^[<>]' | sed 's/^</  旧有  /; s/^>/  新加  /'

echo
echo "== 结论"
if [ "$(signer "$OLD")" = "$(signer "$NEW")" ]; then
    echo "  ⚠ 签名没变——debug 证书仍在，报毒治理的第一条没生效"
else
    echo "  ✅ 签名已换（不是 debug 证书）"
fi
if [ "$(allow_backup "$NEW")" = "false" ]; then
    echo "  ✅ allowBackup=false"
else
    echo "  ⚠ allowBackup 仍是 $(allow_backup "$NEW")"
fi
if perms "$NEW" | grep -q "REQUEST_INSTALL_PACKAGES\|WRITE_EXTERNAL_STORAGE"; then
    echo "  ⚠ 高危权限还在"
else
    echo "  ✅ REQUEST_INSTALL_PACKAGES / WRITE_EXTERNAL_STORAGE 已移除"
fi
