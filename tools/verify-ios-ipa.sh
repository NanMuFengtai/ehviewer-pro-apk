#!/usr/bin/env bash
# 校验 iOS 安装包结构，拦住「能装上但点开就退」这一类问题。
# 用法: bash tools/verify-ios-ipa.sh out/很太之家-ios.ipa
set -euo pipefail

IPA="${1:?用法: bash tools/verify-ios-ipa.sh <ipa 路径>}"
[ -f "$IPA" ] || { echo "找不到 $IPA"; exit 1; }

echo "== 文件 =="
ls -lh "$IPA"
sha256sum "$IPA"

python - "$IPA" <<'PY'
import sys, zipfile, struct, plistlib

ipa = sys.argv[1]
z = zipfile.ZipFile(ipa)
names = z.namelist()

fail = []
warn = []

apps = [n for n in names if n.startswith('Payload/') and n.count('/') == 2 and n.endswith('.app/')]
if len(apps) != 1:
    fail.append(f'Payload 下应当恰好一个 .app，实际 {apps}')
    print('\n'.join(fail)); sys.exit(1)
app = apps[0]
print(f'\n== 包体 {app} ==')
for n in names:
    if n.startswith(app):
        i = z.getinfo(n)
        print(f'{i.file_size:>12}  {n[len(app):]}')

# 1. 不许有 debug / preview 产物
for n in names:
    if n.endswith('.debug.dylib') or n.endswith('__preview.dylib'):
        fail.append(f'残留调试产物: {n}')

# 2. 主二进制必须是完整可执行文件
info = plistlib.loads(z.read(app + 'Info.plist'))
exe = info['CFBundleExecutable']
exe_path = app + exe
if exe_path not in names:
    fail.append(f'Info.plist 写的 CFBundleExecutable={exe} 在包里不存在')
    print('\n'.join(fail)); sys.exit(1)

data = z.read(exe_path)
print(f'\n== 主二进制 {exe}: {len(data)} 字节 ==')
if len(data) < 5_000_000:
    fail.append(f'主二进制只有 {len(data)} 字节，是 ENABLE_DEBUG_DYLIB 的 stub')

# 3. 解析 Mach-O 加载项
if data[:4] != b'\xcf\xfa\xed\xfe':
    fail.append('主二进制不是 64 位小端 Mach-O')
else:
    ncmds = struct.unpack('<I', data[16:20])[0]
    off = 32
    dylibs = []
    rpaths = []
    for _ in range(ncmds):
        cmd, size = struct.unpack('<II', data[off:off+8])
        if cmd in (0xc, 0x8000001f):          # LC_LOAD_DYLIB / LC_REEXPORT
            so = struct.unpack('<I', data[off+8:off+12])[0]
            dylibs.append(data[off+so:off+size].split(b'\x00')[0].decode())
        elif cmd == 0x8000001c:                # LC_RPATH
            so = struct.unpack('<I', data[off+8:off+12])[0]
            rpaths.append(data[off+so:off+size].split(b'\x00')[0].decode())
        off += size
    print('依赖动态库:')
    for d in dylibs:
        print('  ' + d)
    print('rpath:')
    for r in rpaths:
        print('  ' + r)
    for d in dylibs:
        if 'debug.dylib' in d:
            fail.append(f'主二进制还挂着调试 dylib: {d}')
        if d.startswith('@rpath/'):
            # @rpath 指向的库必须真的在包里
            libname = d.split('/', 1)[1]
            if not any(n.endswith('/' + libname) for n in names):
                fail.append(f'@rpath 依赖 {d} 在包里找不到，真机启动必然 dyld 失败')

# 4. 版本与最低系统
print(f"\nCFBundleIdentifier = {info.get('CFBundleIdentifier')}")
print(f"CFBundleShortVersionString = {info.get('CFBundleShortVersionString')}")
print(f"MinimumOSVersion = {info.get('MinimumOSVersion')}")
print(f"UIDeviceFamily = {info.get('UIDeviceFamily')}")
if not info.get('MinimumOSVersion'):
    fail.append('缺 MinimumOSVersion，iOS 会拒绝安装或启动')
if not info.get('UILaunchScreen') and 'UILaunchStoryboardName' not in info:
    warn.append('缺启动屏声明，可能被判为不兼容全屏布局')

print('\n== 结论 ==')
for w in warn:
    print('警告: ' + w)
if fail:
    for f in fail:
        print('不合格: ' + f)
    sys.exit(1)
print('结构检查通过')
PY
