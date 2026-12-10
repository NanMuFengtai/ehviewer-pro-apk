#!/usr/bin/env bash
# WebDAV 同步的端到端脚本化回归。
#
# 一条命令跑完整套 12 个场景，每个场景打「期望 vs 实际」和 PASS/FAIL，最后汇总；
# 有 FAIL 就非零退出。可以挂 CI，也可以本地手跑。
#
# 用法：
#   tools/sync-e2e.sh                       # 单机（默认 emulator-5558），双机场次标 SKIP
#   tools/sync-e2e.sh --device-a emulator-5558 --device-b emulator-5554
#   tools/sync-e2e.sh --no-install          # 包已经装过了，跳过安装
#   tools/sync-e2e.sh --keep                # 跑完不清远端，方便对着服务端日志查
#
# 前提：
#   - app-debug.apk 与 app-debug-androidTest.apk 已经编好（脚本默认自己装）；
#   - 本机有 curl 与 python；WebDAV 测试服务没起时脚本自己拉一个。
#
# 12 个场景：
#   S01 首同步 / S02 二次无变化 / S03 双设备合并 / S04 并发冲突 / S05 冲突收口
#   S06 远端日志补传 / S07 日志压实 / S08 中断恢复（半份文件）/ S09 设备管理
#   S10 子路径 / S11 重定向 / S12 URL 编码
#
# 加新场景：写一个 `scenario_xxx()` 函数，内部用 expect_eq / expect_true / do_sync
# 断言，然后把它加进 SCENARIOS 数组。函数返回非 0 就是 FAIL，不用自己计数。
#
# 注意 expect_true 的第二个参数会被 eval：里面的变量必须**已经展开成字面值**
# （调用方用双引号），否则 eval 在函数作用域里看不到调用者的 local 变量，
# 会静默通过或静默失败。

set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

ADB="${ADB:-/d/dev/android-toolchain/sdk/platform-tools/adb.exe}"
PKG="${PKG:-com.nmft.hentaiworld.app.debug}"
RUNNER="$PKG.test/androidx.test.runner.AndroidJUnitRunner"
CLS="com.hippo.ehviewer.sync.SyncHarnessTest"
APK="app/build/outputs/apk/debug/app-universal-debug.apk"
TAPK="app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"

DEVICE_A="emulator-5558"
DEVICE_B=""
PORT="18096"
DO_INSTALL=1
KEEP=0
ONLY=""
GID="900001"
# seed 灌的书从这一段开始。S13 要查的就是这里的第一本——它必须是「确定存在且被同步推过」的，
# 所以两者共用一个变量，别再各写一个数字（CI 上就是这么对不上、S13 恒 SKIP 的）。
SEED_GID_BASE="990001"
ROOT_DIR="ehviewer-pro"

PASS_N=0
FAIL_N=0
SKIP_N=0
FAILED=0

while [ $# -gt 0 ]; do
  case "$1" in
    --device-a) DEVICE_A="$2"; shift 2 ;;
    --device-b) DEVICE_B="$2"; shift 2 ;;
    --port) PORT="$2"; shift 2 ;;
    --gid) GID="$2"; shift 2 ;;
    --root) ROOT_DIR="$2"; shift 2 ;;
    --no-install) DO_INSTALL=0; shift ;;
    --keep) KEEP=1; shift ;;
    --only) ONLY="$2"; shift 2 ;;
    -h|--help) sed -n '2,32p' "$0"; exit 0 ;;
    *) echo "未知参数：$1"; exit 2 ;;
  esac
done

URL="http://127.0.0.1:$PORT"
# 模拟器里访问宿主机要走 10.0.2.2
URL_FROM_DEVICE="http://10.0.2.2:$PORT"

say() { printf '\n== %s\n' "$*"; }
pass() { PASS_N=$((PASS_N + 1)); printf '  PASS  %-24s %s\n' "$1" "$2"; }
fail() { FAIL_N=$((FAIL_N + 1)); FAILED=1; printf '  FAIL  %-24s %s\n' "$1" "$2"; }
skip() { SKIP_N=$((SKIP_N + 1)); printf '  SKIP  %-24s %s\n' "$1" "$2"; }

# ------------------------------------------------------------------ harness

# run_harness <serial> <method> [-e key value]...
run_harness() {
  local serial="$1" method="$2"; shift 2
  local cmd="am instrument -w -e class $CLS#$method"
  # 参数是 `-e key value` 三元组。值必须自己加引号再交给 adb shell：
  # 含空格或 `#` 的值（比如文件名「编 码#1.txt」）不加引号会被设备 shell 拆开，
  # `am` 收到的是 `-e path /编`，报一个和测试无关的 Invalid userId。
  while [ $# -gt 0 ]; do
    if [ "$1" = "-e" ] && [ $# -ge 3 ]; then
      cmd="$cmd -e $2 \"$3\""
      shift 3
    else
      shift
    fi
  done
  "$ADB" -s "$serial" shell "$cmd $RUNNER" 2>&1
}

# harness_ok <serial> <method> ...：跑一次并要求 instrument OK
harness_ok() {
  local serial="$1" method="$2"; shift 2
  local out
  out="$(run_harness "$serial" "$method" "$@")"
  if printf '%s' "$out" | grep -q "OK (1 test)"; then
    return 0
  fi
  printf '    instrument %s → %s\n' "$method" "$(printf '%s' "$out" | grep -E 'FAILURES|Exception' | head -1)"
  return 1
}

# log_lines <serial>：这个 tag 的当前全部日志
log_lines() { "$ADB" -s "$1" logcat -d -s SYNC-HARNESS 2>/dev/null; }

# sync_end <serial> <field>：最近一次 syncOnce 的 END 行里取一个字段
sync_end() {
  local serial="$1" field="$2" line
  line="$( log_lines "$serial" | grep "END device=" | tail -1 )"
  printf '%s' "$line" | sed -n "s/.* $field=\([^ ]*\).*/\1/p"
}

# do_sync <serial>：清日志 → 跑一次同步。成功返回 0。
do_sync() {
  local serial="$1"
  "$ADB" -s "$serial" logcat -c
  harness_ok "$serial" syncOnce
}

# 远端某个设备的 ops.jsonl 字节数（不存在给 0）
remote_bytes() {
  local dev="$1" prefix="${2:-}"
  local n
  n="$(curl -s "$URL$prefix/$ROOT_DIR/devices/$dev/ops.jsonl" | wc -c | tr -d ' ')"
  printf '%s' "${n:-0}"
}

remote_status() {
  local dev="$1" prefix="${2:-}"
  curl -s -o /dev/null -w '%{http_code}' "$URL$prefix/$ROOT_DIR/devices/$dev/ops.jsonl"
}

# ------------------------------------------------------------------ assert

expect_eq() { # label expected actual
  if [ "$2" = "$3" ]; then pass "$1" "= $2"; else fail "$1" "期望 $2，实际 $3"; fi
}

# expect_true <label> <已展开的 shell 表达式>
expect_true() {
  if eval "$2"; then pass "$1" "成立"; else fail "$1" "不成立（$2）"; fi
}

# ------------------------------------------------------------------ 服务

SERVER_PID=""
ensure_server() {
  if curl -s -o /dev/null "$URL/__state"; then
    echo "  复用已在跑的 $URL"
    return 0
  fi
  python tools/webdav-test-server/server.py --port "$PORT" >/tmp/sync-e2e-server.log 2>&1 &
  SERVER_PID=$!
  for _ in $(seq 1 30); do
    sleep 0.3
    if curl -s -o /dev/null "$URL/__state"; then echo "  起了 $URL（pid=$SERVER_PID）"; return 0; fi
  done
  echo "  WebDAV 测试服务起不来，见 /tmp/sync-e2e-server.log"
  return 1
}

# 不带 body：服务端读不读都安全（它现在会读掉），少一个残留来源
reset_remote() { curl -s -X POST "$URL/__reset" >/dev/null; }
control() { curl -s -X POST "$URL/__control" -H 'Content-Type: application/json' -d "$1" >/dev/null; }

# ------------------------------------------------------------------ 场景

DEV_A=""
DEV_B=""

scenario_s01_first_sync() {
  if ! do_sync "$DEVICE_A"; then fail "S01 首同步" "syncOnce 失败"; return 1; fi
  local pushed pulled maxseq status size
  pushed="$(sync_end "$DEVICE_A" pushed)"
  pulled="$(sync_end "$DEVICE_A" pulled)"
  maxseq="$(sync_end "$DEVICE_A" maxSeq)"
  expect_true "S01 首同步有推送" "[ ${pushed:-0} -gt 0 ]"
  # 不要断言 pulled=0：先推后拉，拉的那一步会把刚推上去的自己的日志读回来合并，
  # 所以首次同步 pulled 就等于自己 op 的数量（这是设计，不是重复劳动）。
  expect_true "S01 maxSeq>0" "[ ${maxseq:-0} -gt 0 ]"
  status="$(remote_status "$DEV_A")"
  size="$(remote_bytes "$DEV_A")"
  expect_eq "S01 远端日志 HTTP" "200" "$status"
  expect_true "S01 远端日志非空" "[ ${size:-0} -gt 0 ]"
}

scenario_s02_idempotent() {
  if ! do_sync "$DEVICE_A"; then fail "S02 二次同步" "syncOnce 失败"; return 1; fi
  # 二次同步的「幂等」说的是**不产生新 op**（pushed=0）；pulled 每次都会把全量日志
  # 读回来合并一遍，那不等于有变化。
  expect_eq "S02 二次无新推送" "0" "$(sync_end "$DEVICE_A" pushed)"
  expect_eq "S02 二次无冲突" "0" "$(sync_end "$DEVICE_A" conflicts)"
  expect_eq "S03 二次 applied 不新增" "0" "$(sync_end "$DEVICE_A" tombstones)"
}

scenario_s03_two_devices() {
  if [ -z "$DEVICE_B" ]; then skip "S03 双设备合并" "没给 --device-b"; return 0; fi
  if ! harness_ok "$DEVICE_B" configure -e url "$URL_FROM_DEVICE" -e dev "$DEV_B"; then
    fail "S03 双设备合并" "B 配置失败"; return 1
  fi
  if ! do_sync "$DEVICE_B"; then fail "S03 双设备合并" "B syncOnce 失败"; return 1; fi
  local pulled
  pulled="$(sync_end "$DEVICE_B" pulled)"
  expect_true "S03 B 拉到数据" "[ ${pulled:-0} -gt 0 ]"
  # B 可能带着本地没同步过的修改（脚本外面手动改过、或上一次跑残留），那它推上去之后
  # A 得再同步一次才会收敛。这里让 A 再拉一次，"两边同值"才是在比合并结果，
  # 而不是在比"谁的本地改动更新"。
  if ! do_sync "$DEVICE_A"; then fail "S03 双设备合并" "A 二次 syncOnce 失败"; return 1; fi
  harness_ok "$DEVICE_A" dumpGallery -e gid "$GID" >/dev/null
  harness_ok "$DEVICE_B" dumpGallery -e gid "$GID" >/dev/null
  local va vb
  va="$(log_lines "$DEVICE_A" | grep 'GALLERY ' | tail -1 | sed 's/^.*value=//')"
  vb="$(log_lines "$DEVICE_B" | grep 'GALLERY ' | tail -1 | sed 's/^.*value=//')"
  expect_eq "S03 两边同值" "$va" "$vb"
}

scenario_s04_conflict() {
  if [ -z "$DEVICE_B" ]; then skip "S04 并发冲突" "没给 --device-b"; return 0; fi
  local tag
  tag="$(date +%H%M%S)"
  harness_ok "$DEVICE_A" setTitle -e gid "$GID" -e title "并发A-$tag" >/dev/null
  harness_ok "$DEVICE_B" setTitle -e gid "$GID" -e title "并发B-$tag" >/dev/null
  "$ADB" -s "$DEVICE_A" logcat -c
  "$ADB" -s "$DEVICE_B" logcat -c
  ( run_harness "$DEVICE_A" syncOnce >/tmp/e2e-sync-a.txt 2>&1 ) &
  ( run_harness "$DEVICE_B" syncOnce >/tmp/e2e-sync-b.txt 2>&1 ) &
  wait
  local win_a win_b
  win_a="$(log_lines "$DEVICE_A" | grep "CONFLICT slot=gallery|eh:$GID" | sed -n 's/.*winner=\([^ ]*\).*/\1/p' | tail -1)"
  win_b="$(log_lines "$DEVICE_B" | grep "CONFLICT slot=gallery|eh:$GID" | sed -n 's/.*winner=\([^ ]*\).*/\1/p' | tail -1)"
  if [ -z "$win_b" ]; then
    # 模拟器并行跑时偶发 `Process crashed`（这轮在 5554 上碰到一次，单跑又正常）。
    # 串行补一次：设备不稳不能算成「冲突判定失败」。
    printf '    S04 B 并行那次没出结果，串行补一次\n'
    do_sync "$DEVICE_B" >/dev/null
    win_b="$(log_lines "$DEVICE_B" | grep "CONFLICT slot=gallery|eh:$GID" | sed -n 's/.*winner=\([^ ]*\).*/\1/p' | tail -1)"
  fi
  if [ -n "$win_a" ] && [ "$win_a" = "$win_b" ]; then
    pass "S04 并发冲突" "winner 一致 $win_a"
  else
    fail "S04 并发冲突" "winner A=$win_a B=$win_b"
  fi
}

scenario_s05_resolve() {
  if [ -z "$DEVICE_B" ]; then skip "S05 冲突收口" "没给 --device-b"; return 0; fi
  local before after
  harness_ok "$DEVICE_B" listConflicts >/dev/null
  before="$(log_lines "$DEVICE_B" | grep 'CONFLICTS ' | tail -1 | sed -n 's/.*count=\([0-9]*\).*/\1/p')"
  if [ "${before:-0}" -eq 0 ]; then
    skip "S05 冲突收口" "B 上没有待处理冲突（S04 已收敛）"
    return 0
  fi
  harness_ok "$DEVICE_B" resolveConflict -e keep local >/dev/null
  # 收口只是往「已收口」表里记一条，`webDavConflicts` 要等**下一次同步**重算时才会
  # 按这张表过滤掉。少跑这一次同步，就会看到「点了收口、数量没变」，把正常行为误判成 bug。
  if ! do_sync "$DEVICE_B"; then fail "S05 冲突收口" "收口后同步失败"; return 1; fi
  harness_ok "$DEVICE_B" listConflicts >/dev/null
  after="$(log_lines "$DEVICE_B" | grep 'CONFLICTS ' | tail -1 | sed -n 's/.*count=\([0-9]*\).*/\1/p')"
  expect_eq "S05 收口后少一条" "$((before - 1))" "$after"
}

scenario_s06_restore() {
  curl -s -X DELETE "$URL/$ROOT_DIR/devices/$DEV_A/ops.jsonl" >/dev/null
  if ! do_sync "$DEVICE_A"; then fail "S06 远端日志补传" "syncOnce 失败"; return 1; fi
  local restored size
  restored="$(sync_end "$DEVICE_A" restored)"
  expect_eq "S06 restored" "true" "$restored"
  size="$(remote_bytes "$DEV_A")"
  expect_true "S06 远端补回来了" "[ ${size:-0} -gt 0 ]"
}

scenario_s07_compact() {
  # 压实阈值是 2000 条 / 4 MB / 7 天冷却。真机攒不到 2000 条，用 harness 注进去——
  # 写的是同一份 ops.jsonl、同一种格式，所以后面 syncOnce 走的是真实压实路径。
  harness_ok "$DEVICE_A" resetCompactClock >/dev/null
  if ! harness_ok "$DEVICE_A" injectOps -e count 2500 -e slots 30; then
    fail "S07 日志压实" "注入失败"; return 1
  fi
  harness_ok "$DEVICE_A" dumpLog >/dev/null
  local before maxseq_before
  before="$(log_lines "$DEVICE_A" | grep 'LOG device=' | tail -1 | sed -n 's/.* ops=\([0-9]*\).*/\1/p')"
  maxseq_before="$(log_lines "$DEVICE_A" | grep 'LOG device=' | tail -1 | sed -n 's/.* maxSeq=\([0-9]*\).*/\1/p')"
  expect_true "S07 注入到阈值以上" "[ ${before:-0} -gt 2000 ]"

  if ! do_sync "$DEVICE_A"; then fail "S07 日志压实" "压实那轮同步失败"; return 1; fi
  harness_ok "$DEVICE_A" dumpLog >/dev/null
  local after maxseq_after bak
  after="$(log_lines "$DEVICE_A" | grep 'LOG device=' | tail -1 | sed -n 's/.* ops=\([0-9]*\).*/\1/p')"
  maxseq_after="$(log_lines "$DEVICE_A" | grep 'LOG device=' | tail -1 | sed -n 's/.* maxSeq=\([0-9]*\).*/\1/p')"
  expect_true "S07 压实后条数下降" "[ ${after:-0} -lt ${before:-0} ]"
  # 不能直接比「最大 seq 相等」：压实那一轮同步会用 Settings.webDavMaxSeq 重新算新 op 的 seq，
  # 日志里的最大 seq 本来就该变大。真正要保的是「压实没有把最新的丢掉」。
  expect_true "S07 最新 seq 没被压掉" "[ ${maxseq_after:-0} -ge ${maxseq_before:-0} ]"

  # 压实前会把原文件备份成 ops.jsonl.bak（留最近一份，设置页能还原）
  # 布局是 files/sync/<deviceId>.ops.jsonl（不是每台一个子目录），备份是同名 + .bak
  bak="$("$ADB" -s "$DEVICE_A" shell "run-as $PKG ls files/sync/" 2>/dev/null | grep -c "$DEV_A.ops.jsonl.bak")"
  expect_true "S07 .bak 在" "[ ${bak:-0} -ge 1 ]"

  # 压实完还得能继续同步：条数少了，但合并结果没变，所以不该再推新 op
  if ! do_sync "$DEVICE_A"; then fail "S07 日志压实" "压实后同步失败"; return 1; fi
  expect_eq "S07 压实后再同步不推" "0" "$(sync_end "$DEVICE_A" pushed)"
}

scenario_s08_partial() {
  local dev_url="$URL/$ROOT_DIR/devices/$DEV_A/ops.jsonl"
  local full half
  full="$(curl -s "$dev_url")"
  if [ -z "$full" ]; then fail "S08 半份文件" "远端日志是空的，先跑 S01"; return 1; fi
  half="$(printf '%s' "$full" | head -c $(( ${#full} / 2 )))"
  # 不能把内容当参数传：curl 会把它当文件名（File name too long）。走 stdin。
  printf '%s' "$half" | curl -s -X PUT "$dev_url" --data-binary @- >/dev/null
  local half_len
  half_len="${#half}"
  if ! do_sync "$DEVICE_A"; then fail "S08 半份文件" "syncOnce 崩了（半份日志不该让它崩）"; return 1; fi
  pass "S08 半份文件" "syncOnce 没有崩（pushed=$(sync_end "$DEVICE_A" pushed)）"
  local size
  size="$(remote_bytes "$DEV_A")"
  expect_true "S08 远端被修复" "[ ${size:-0} -ge ${half_len} ]"
}

scenario_s09_devices() {
  if [ -z "$DEVICE_B" ]; then skip "S09 设备管理" "没给 --device-b"; return 0; fi
  local before after
  harness_ok "$DEVICE_A" dumpDevices >/dev/null
  before="$(log_lines "$DEVICE_A" | grep 'DEVICES ' | tail -1 | sed -n 's/.*count=\([0-9]*\).*/\1/p')"
  expect_true "S09 能看到两台" "[ ${before:-0} -ge 2 ]"
  harness_ok "$DEVICE_A" deleteDevice -e id "$DEV_B" >/dev/null
  harness_ok "$DEVICE_A" dumpDevices >/dev/null
  after="$(log_lines "$DEVICE_A" | grep 'DEVICES ' | tail -1 | sed -n 's/.*count=\([0-9]*\).*/\1/p')"
  expect_eq "S09 删完少一台" "$((before - 1))" "$after"
}

scenario_s10_subpath() {
  # 真实服务端（Nextcloud 的 /remote.php/dav/files/user、群晖的 /dav）那个前缀本来就在；
  # 测试服务不会自动建，这里先帮它建好，否则 MKCOL /dav-sub/ehviewer-pro 会 409。
  curl -s -o /dev/null -X MKCOL "$URL/dav-sub"
  if ! harness_ok "$DEVICE_A" configure -e url "$URL_FROM_DEVICE/dav-sub" -e dev "$DEV_A"; then
    fail "S10 子路径" "configure 失败"; return 1
  fi
  if ! do_sync "$DEVICE_A"; then
    # 失败也要还原地址：不然后面的 S11/S12 会带着 /dav-sub 继续跑，红成一片查不出真原因。
    harness_ok "$DEVICE_A" configure -e url "$URL_FROM_DEVICE" -e dev "$DEV_A" >/dev/null
    fail "S10 子路径" "syncOnce 失败"; return 1
  fi
  local status
  status="$(remote_status "$DEV_A" "/dav-sub")"
  expect_eq "S10 /dav-sub 下有日志" "200" "$status"
  harness_ok "$DEVICE_A" configure -e url "$URL_FROM_DEVICE" -e dev "$DEV_A" >/dev/null
}

scenario_s11_redirect() {
  # 重定向目标所在目录要先存在，否则跟随后那次 PUT 会 409（看起来像「客户端没跟随」）。
  curl -s -o /dev/null -X MKCOL "$URL/moved"
  control '{"redirect_method":"PUT","redirect_times":1,"redirect_location":"/moved/e2e-redirect.txt"}'
  harness_ok "$DEVICE_A" davPut -e path "/e2e-redirect.txt" >/dev/null
  local line status
  line="$(log_lines "$DEVICE_A" | grep 'DAV-PUT' | tail -1)"
  if printf '%s' "$line" | grep -q "DAV-PUT ok"; then
    pass "S11 重定向跟随" "DAV-PUT ok"
  else
    fail "S11 重定向跟随" "$line"
  fi
  status="$(curl -s -o /dev/null -w '%{http_code}' "$URL/moved/e2e-redirect.txt")"
  expect_eq "S11 文件落在新位置" "200" "$status"
}

scenario_s12_encoding() {
  harness_ok "$DEVICE_A" davPut -e path "/编 码#1.txt" >/dev/null
  # 直接拿「百分号编码后的 URL」去取：取到 200 才说明客户端把空格和 # 都编进了路径。
  # 不要去看 /__state 里有没有 %E7%...：那边存的是解码后的路径，中文是原文。
  # davPut 的路径是相对「用户填的服务器地址」，不含 remoteRoot（ehviewer-pro）——
  # ehviewer-pro 只用于同步日志的路径。这里多拼一层会 404。
  local status
  status="$(curl -s -o /dev/null -w '%{http_code}' --path-as-is \
    "$URL/%E7%BC%96%20%E7%A0%81%231.txt")"
  expect_eq "S12 编码后能取到" "200" "$status"

  # 不编码的 # 会被当 fragment 截掉，服务端根本收不到这个路径。
  local raw
  raw="$(curl -s -o /dev/null -w '%{http_code}' --path-as-is "$URL/编 码#1.txt")"
  expect_true "S12 不编码就取不到" "[ \"$raw\" != \"200\" ]"
}


scenario_s13_local_consistency() {
  # 同步完自洽：库里那本的值，应该等于本机日志里这个 slot 的最后一条 op。
  # 这条能抓到「拉回来合并了、但写库没跟上」这类半截状态——它不报错，只是两边不一样。
  local lib last conflicts
  # 双机时「本机日志末条 op」可能是对方写的（拉回来的），而本机库按合并结果保留自己的值，
  # 两边不同是正常的。这条判据只在单机成立（那时本机是唯一写者）。
  if [ -n "$DEVICE_B" ]; then
    skip "S13 本机自洽" "双机时末条 op 可能是对方的；这条只在单机跑"
    return 0
  fi
  # 有未处理的冲突时，本地就该保留自己的值、等用户选——那时库和远端末条 op 不同是**正确**的。
  harness_ok "$DEVICE_A" listConflicts >/dev/null
  conflicts="$(log_lines "$DEVICE_A" | grep 'CONFLICTS ' | tail -1 | sed -n 's/.*count=\([0-9]*\).*/\1/p')"
  if [ "${conflicts:-0}" -gt 0 ]; then
    skip "S13 本机自洽" "还有 $conflicts 条未收口冲突，本地保留自己的值是预期的"
    return 0
  fi
  harness_ok "$DEVICE_A" dumpGallery -e gid "$SEED_GID_BASE" >/dev/null
  # testReadGallery 给的是「title|rating|pages|slot|favorited」这种复合值，只取第一段。
  lib="$(log_lines "$DEVICE_A" | grep 'GALLERY ' | tail -1 | sed 's/^.*value=//' | cut -d'|' -f1)"
  harness_ok "$DEVICE_A" dumpSlot -e slot "gallery|eh:$SEED_GID_BASE" >/dev/null
  # dumpSlot 打的是 JSON 里的字符串，带双引号。
  last="$(log_lines "$DEVICE_A" | grep 'SLOT-LAST' | tail -1 | sed -n 's/.*title=//p' | tr -d '"')"
  if [ "$lib" = "NOT_FOUND" ] || [ -z "$lib" ]; then
    skip "S13 库与末条 op 一致" "库里没有 eh:$SEED_GID_BASE（$lib）——前置灌数据没生效？"
    return 0
  fi
  expect_eq "S13 库与末条 op 一致" "$lib" "$last"
}

# ------------------------------------------------------------------ 主流程

say "准备：检查设备与包"
for d in "$DEVICE_A" ${DEVICE_B:+"$DEVICE_B"}; do
  "$ADB" -s "$d" get-state >/dev/null 2>&1 || { echo "  设备 $d 不在"; exit 2; }
  echo "  $d 就绪"
done

if [ "$DO_INSTALL" = "1" ]; then
  [ -f "$APK" ] && [ -f "$TAPK" ] || {
    echo "  缺 APK，先跑 ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest"; exit 2;
  }
  for d in "$DEVICE_A" ${DEVICE_B:+"$DEVICE_B"}; do
    "$ADB" -s "$d" install -r -t "$APK" >/dev/null 2>&1
    "$ADB" -s "$d" install -r -t "$TAPK" >/dev/null 2>&1
    echo "  $d 已装包"
  done
fi

ensure_server || exit 2

say "准备：清远端 + 两台各给一个固定 deviceId"
reset_remote
DEV_A="$(python -c 'import uuid;print(uuid.uuid4())')"
DEV_B="$(python -c 'import uuid;print(uuid.uuid4())')"
if ! harness_ok "$DEVICE_A" configure -e url "$URL_FROM_DEVICE" -e dev "$DEV_A"; then
  echo "  A configure 失败"; exit 2
fi
if [ -n "$DEVICE_B" ]; then
  if ! harness_ok "$DEVICE_B" configure -e url "$URL_FROM_DEVICE" -e dev "$DEV_B"; then
    echo "  B configure 失败"; exit 2
  fi
fi
echo "  A=$DEV_A"
if [ -n "$DEVICE_B" ]; then echo "  B=$DEV_B"; fi

# S01 的前提是「本机有东西可推」。CI 的模拟器是全新空库，不灌的话 pushed=0，
# S01 那三条断言连带 S06 一起红（`[ 0 -gt 0 ]`）——那不是断言写错，是前置没做，
# 本地能过只因为那台设备碰巧有历史数据。灌 5 本确定存在的书（各带一条本地收藏）。
if [ -z "$ONLY" ] || [[ "S01 首同步" == *"$ONLY"* ]]; then
  printf '\n== 前置 灌数据\n'
  if harness_ok "$DEVICE_A" seedGalleries -e count 5 -e site eh -e gidBase "$SEED_GID_BASE"; then
    log_lines "$DEVICE_A" | grep -E "SEED " | tail -1 | sed 's/^/  /'
  else
    printf '  灌数据失败，S01／S06 会跟着红\n'
  fi
fi

SCENARIOS=(
  "S01 首同步:scenario_s01_first_sync"
  "S02 二次无变化:scenario_s02_idempotent"
  "S03 双设备合并:scenario_s03_two_devices"
  "S04 并发冲突:scenario_s04_conflict"
  "S05 冲突收口:scenario_s05_resolve"
  "S06 远端日志补传:scenario_s06_restore"
  "S07 日志压实:scenario_s07_compact"
  "S08 中断恢复:scenario_s08_partial"
  "S09 设备管理:scenario_s09_devices"
  "S10 子路径:scenario_s10_subpath"
  "S11 重定向:scenario_s11_redirect"
  "S12 URL 编码:scenario_s12_encoding"
  "S13 本机自洽:scenario_s13_local_consistency"
)

for entry in "${SCENARIOS[@]}"; do
  name="${entry%%:*}"
  fn="${entry##*:}"
  if [ -n "$ONLY" ] && [[ "$name" != *"$ONLY"* ]]; then continue; fi
  say "$name"
  "$fn" || true
done

if [ "$KEEP" = "0" ]; then
  curl -s -X POST "$URL/__reset" >/dev/null
fi
if [ -n "$SERVER_PID" ]; then
  kill "$SERVER_PID" 2>/dev/null
fi

printf '\n== 汇总\n'
printf '  PASS %d / FAIL %d / SKIP %d\n' "$PASS_N" "$FAIL_N" "$SKIP_N"
if [ "$FAILED" = "1" ]; then
  printf '  有失败，退出码 1\n'
  exit 1
fi
printf '  全过\n'
exit 0
