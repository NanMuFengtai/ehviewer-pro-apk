#!/usr/bin/env bash
# 阅读器的确定性验证入口：一条命令跑一串动作，判据只看日志。
#
#   ANDROID_SERIAL=emulator-5560 tools/reader-harness.sh "enter:1,last,wait:3,state"
#   ANDROID_SERIAL=emulator-5560 tools/reader-harness.sh "enter:1,last,wait:0.5,touch,wait:3,state"
#   ANDROID_SERIAL=emulator-5560 tools/reader-harness.sh "enter:1,last,wait:3,state" 0   # 关掉自动衔接
#
# **前置**：阅读器已经打开（点进一本多话本）。之后所有动作都由 harness 控制，
# 不再依赖 input tap 的时序——想在末屏停 3 秒看会不会跳，用这个才判得准。
#
# 为什么不用 am instrument：instrumentation 启动会 `Force stopping ... due to start instr`，
# 把 app 进程杀掉从头起，阅读器状态就没了。这里走常驻广播，进程不动。
#
# 第二个参数是自动衔接开关（1 开 / 0 关），默认 1。
# 步骤：state | last | prev | touch | appbar | enter:N | waitattach | wait:秒
set -euo pipefail

SERIAL="${ANDROID_SERIAL:-}"
ADB="${ADB:-adb}"
PKG="com.nmft.hentaiworld.app.debug"
ACTION="com.nmft.hentaiworld.app.READER_HARNESS"
STEPS="${1:-state}"
AUTO_NEXT="${2:-1}"

ADB_ARGS=()
if [[ -n "$SERIAL" ]]; then ADB_ARGS+=(-s "$SERIAL"); fi

"$ADB" "${ADB_ARGS[@]}" logcat -c
"$ADB" "${ADB_ARGS[@]}" shell am broadcast -a "$ACTION" -p "$PKG" \
    -e steps "$STEPS" -e autoNext "$AUTO_NEXT" >/dev/null

# 等步进脚本自己打 END（wait 的总和不确定，给足 90 秒）
for _ in $(seq 1 180); do
    if "$ADB" "${ADB_ARGS[@]}" logcat -d -s READER-HARNESS:I 2>/dev/null | grep -q " END"; then
        break
    fi
    sleep 0.5
done

"$ADB" "${ADB_ARGS[@]}" logcat -d -s READER-HARNESS:I AUTO-NEXT:I
