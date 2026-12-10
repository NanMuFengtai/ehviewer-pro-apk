#!/usr/bin/env bash
# 两台设备并发同步的一致性回归。
#
# 用法：
#   tools/sync-concurrency-check.sh [设备A] [设备B] [WebDAV地址] [画廊ID]
#   tools/sync-concurrency-check.sh emulator-5558 emulator-5554 http://10.0.2.2:18096 900001
#
# 前提：
#   1. 两台设备都装了 app-debug.apk 与 app-debug-androidTest.apk（本脚本会装）；
#   2. 本机 18096 跑着 tools/webdav-test-server/server.py；
#   3. 两台设备的同步配置由脚本调用 SyncHarnessTest#configure 写入（走 DataStore 正常 API，
#      不要直接覆盖 preferences_pb —— 会被 corruptionHandler 判坏重置成空设置）。
#
# 退出码 0 表示两家最终赢家一致；非 0 表示不一致（打印两边的 END/CONFLICT 行）。

set -euo pipefail

A="${1:-emulator-5558}"
B="${2:-emulator-5554}"
URL="${3:-http://10.0.2.2:18096}"
GID="${4:-900001}"

PKG="${PKG:-com.nmft.hentaiworld.app.debug}"
TEST_PKG="$PKG.test"
RUNNER="$TEST_PKG/androidx.test.runner.AndroidJUnitRunner"
CLS="com.hippo.ehviewer.sync.SyncHarnessTest"
ADB="${ADB:-/d/dev/android-toolchain/sdk/platform-tools/adb.exe}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"

say() { printf '\n== %s\n' "$*"; }
adb_a() { "$ADB" -s "$A" "$@"; }
adb_b() { "$ADB" -s "$B" "$@"; }

# 跑一个 harness 方法。$1 设备序列号，$2 方法名，其余是 -e key value
run() {
  local serial="$1" method="$2"; shift 2
  local extra=""
  while [ $# -gt 0 ]; do extra="$extra -e $1 $2"; shift 2; done
  "$ADB" -s "$serial" shell "am instrument -w -e class $CLS#$method $extra $RUNNER" 2>&1 | grep -E "OK \(|FAILURES" | head -1
}

# 抓某个 tag 的最后若干行
logline() {
  "$ADB" -s "$1" logcat -d -s SYNC-HARNESS 2>/dev/null
}

say "1/6 安装包"
cd "$ROOT"
APK="app/build/outputs/apk/debug/app-universal-debug.apk"
TAPK="app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
[ -f "$APK" ] && [ -f "$TAPK" ] || { echo "先跑 ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest"; exit 2; }
for d in "$A" "$B"; do
  "$ADB" -s "$d" install -r "$APK" >/dev/null
  "$ADB" -s "$d" install -r -t "$TAPK" >/dev/null
  echo "  $d 已装"
done

say "2/6 配置同步地址（$URL）"
for d in "$A" "$B"; do
  run "$d" configure url "$URL"
done

say "3/6 串行对齐：两台各同步一次"
for d in "$A" "$B"; do
  "$ADB" -s "$d" logcat -c
  run "$d" syncOnce
  logline "$d" | grep "SYNC-HARNESS: END" | sed 's/^.*SYNC-HARNESS: //' | sed "s/^/  $d /"
done

say "4/6 两台各改同一本（不同标题），然后并行同步"
TAG="$(date +%H%M%S)"
run "$A" setTitle gid "$GID" title "并发A-$TAG"
run "$B" setTitle gid "$GID" title "并发B-$TAG"
adb_a logcat -c; adb_b logcat -c
START=$(date +%s%3N)
( run "$A" syncOnce >/tmp/sync-a.txt 2>&1 ) &
( run "$B" syncOnce >/tmp/sync-b.txt 2>&1 ) &
wait
END=$(date +%s%3N)
echo "  并行耗时 $((END-START)) ms"
for d in "$A" "$B"; do
  echo "  -- $d"
  logline "$d" | grep -E "SYNC-HARNESS: (END|CONFLICT)" | sed 's/^.*SYNC-HARNESS: //' | sed 's/^/     /'
done

say "5/6 再各同步一次，看收敛"
for d in "$A" "$B"; do
  "$ADB" -s "$d" logcat -c
  run "$d" syncOnce
done
WINNER_A=$(logline "$A" | grep "CONFLICT slot=gallery|eh:$GID" | sed -n 's/.*winner=\([^ ]*\).*/\1/p' | tail -1)
WINNER_B=$(logline "$B" | grep "CONFLICT slot=gallery|eh:$GID" | sed -n 's/.*winner=\([^ ]*\).*/\1/p' | tail -1)
LOSER_A=$(logline "$A" | grep "CONFLICT slot=gallery|eh:$GID" | sed -n 's/.*loser=\([^ ]*\).*/\1/p' | tail -1)
LOSER_B=$(logline "$B" | grep "CONFLICT slot=gallery|eh:$GID" | sed -n 's/.*loser=\([^ ]*\).*/\1/p' | tail -1)
echo "  A: winner=$WINNER_A loser=$LOSER_A"
echo "  B: winner=$WINNER_B loser=$LOSER_B"

say "6/6 两台库里的最终值"
VAL_A=""; VAL_B=""
for d in "$A" "$B"; do
  "$ADB" -s "$d" logcat -c
  run "$d" dumpGallery gid "$GID"
  v=$(logline "$d" | grep "GALLERY " | tail -1 | sed 's/^.*value=//')
  echo "  $d: $v"
  if [ "$d" = "$A" ]; then VAL_A="$v"; else VAL_B="$v"; fi
done

echo
if [ -z "$WINNER_A" ] || [ "$WINNER_A" != "$WINNER_B" ]; then
  echo "FAIL: 两台算出来的赢家不一致（$WINNER_A vs $WINNER_B）"
  exit 1
fi
if [ "$VAL_A" != "$VAL_B" ]; then
  echo "FAIL: 收敛后两台库里的值不同"
  exit 1
fi
echo "PASS: 赢家一致（$WINNER_A），落库后的值一致"
