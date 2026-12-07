#!/usr/bin/env bash
#
# 双指捏合注入（阅读器手势矩阵用）。
#
# 为什么不用 `adb shell input`：它只能造单指。这里直接往触摸设备的 /dev/input 节点
# 写多点触控事件（Linux input 协议 B），两指按下 → 分开/合拢 → 抬起，一次写完。
#
# 为什么不是一串 `sendevent`：每条 sendevent 都是一个新进程，十几帧跑下来超过 500ms，
# 系统会把这根按住的手指当成「长按」，捏合的同时弹出页面菜单（踩过）。这里把整段
# 事件压成二进制，一次 `cat > /dev/input/eventN` 灌进去，几十毫秒内结束。
#
# 用法：
#   tools/pinch.sh out             # 两指分开（放大）
#   tools/pinch.sh in              # 两指合拢（缩小）
#   ANDROID_SERIAL=emulator-5556 tools/pinch.sh out
#
# 环境变量：
#   ADB            adb 可执行文件，默认 adb
#   ANDROID_SERIAL  设备序列号（多设备时必填）
#   PINCH_DEV       触摸设备节点，默认 /dev/input/event2（模拟器 virtio_input_multi_touch_1）
#   PINCH_W/PINCH_H  屏幕像素尺寸，默认 1080x2400
#   PINCH_STEPS     插值帧数，默认 12
#
# 需要 root（`adb root`）：写 /dev/input 要权限。仅用于模拟器/自备 root 设备。
#
# 找设备节点：adb shell getevent -pl | grep -B2 'ABS_MT_POSITION_X'
# 模拟器上通常就是 virtio_input_multi_touch_1 对应的 /dev/input/event2。

set -euo pipefail

DEV="${PINCH_DEV:-/dev/input/event2}"
SERIAL="${ANDROID_SERIAL:-}"
ADB="${ADB:-adb}"
MODE="${1:-out}"
STEPS="${PINCH_STEPS:-12}"
W="${PINCH_W:-1080}"
H="${PINCH_H:-2400}"

adb_run() {
    if [ -n "$SERIAL" ]; then
        "$ADB" -s "$SERIAL" "$@"
    else
        "$ADB" "$@"
    fi
}

case "$MODE" in
    out) START_A=480; START_B=600; END_A=180; END_B=900 ;;
    in) START_A=180; START_B=900; END_A=480; END_B=600 ;;
    *)
        echo "用法: $0 <out|in>" >&2
        exit 2
        ;;
esac

# Windows 上有的环境只有 python，没有 python3；两个都试一下
PYTHON="${PYTHON:-}"
if [ -z "$PYTHON" ]; then
    # 注意 Windows 商店版 python3.exe 只是占位 stub，能找到但跑不了，必须真跑一下
    for cand in python python3 py; do
        if command -v "$cand" >/dev/null 2>&1 && "$cand" -c "import struct" >/dev/null 2>&1; then
            PYTHON="$cand"
            break
        fi
    done
fi
if [ -z "$PYTHON" ]; then
    echo "pinch.sh: 需要可用的 python（能 import struct）" >&2
    exit 3
fi

TMP_BIN="$(mktemp)"
trap 'rm -f "$TMP_BIN"' EXIT

"$PYTHON" - "$TMP_BIN" "$START_A" "$START_B" "$END_A" "$END_B" "$STEPS" "$W" "$H" <<'PY'
import struct
import sys

path, sa, sb, ea, eb, steps, width, height = sys.argv[1:]
sa, sb, ea, eb, steps = int(sa), int(sb), int(ea), int(eb), int(steps)
width, height = int(width), int(height)

RX = 32767.0 / width
RY = 32767.0 / height
EV_SYN, EV_ABS, EV_KEY = 0, 3, 1
SLOT, TRACKING_ID, POS_X, POS_Y, PRESSURE = 47, 57, 53, 54, 58


def ev(kind, code, value):
    # struct input_event（64 位设备）：timeval + u16 type + u16 code + i32 value
    return struct.pack('<qqHHi', 0, 0, kind, code, value)


def rx(x):
    return int(x * RX)


def ry(y):
    return int(y * RY)


y = ry(height // 2)
out = b''

# 两指按下
out += ev(EV_ABS, SLOT, 0) + ev(EV_ABS, TRACKING_ID, 3001) + ev(EV_ABS, POS_X, rx(sa)) + ev(EV_ABS, POS_Y, y) + ev(EV_ABS, PRESSURE, 700)
out += ev(EV_ABS, SLOT, 1) + ev(EV_ABS, TRACKING_ID, 3002) + ev(EV_ABS, POS_X, rx(sb)) + ev(EV_ABS, POS_Y, y) + ev(EV_ABS, PRESSURE, 700)
out += ev(EV_SYN, 0, 0)

# 两指分开 / 合拢
for i in range(1, steps + 1):
    a = sa + (ea - sa) * i // steps
    b = sb + (eb - sb) * i // steps
    out += ev(EV_ABS, SLOT, 0) + ev(EV_ABS, POS_X, rx(a)) + ev(EV_ABS, POS_Y, y)
    out += ev(EV_ABS, SLOT, 1) + ev(EV_ABS, POS_X, rx(b)) + ev(EV_ABS, POS_Y, y)
    out += ev(EV_SYN, 0, 0)

# 抬起：所有 slot 都发一遍 TRACKING_ID -1（残留一个 pointer 会被当成长按）
for slot in range(11):
    out += ev(EV_ABS, SLOT, slot) + ev(EV_ABS, TRACKING_ID, -1)
out += ev(EV_SYN, 0, 0)

with open(path, 'wb') as f:
    f.write(out)
PY

adb_run root >/dev/null 2>&1 || true
adb_run push "$TMP_BIN" /data/local/tmp/pinch.bin >/dev/null
adb_run shell "cat /data/local/tmp/pinch.bin > $DEV"
adb_run shell "rm -f /data/local/tmp/pinch.bin" >/dev/null
echo "pinch $MODE done ($DEV, $STEPS steps)"
