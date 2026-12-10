#!/usr/bin/env bash
# 设备库快照 / 恢复。解决「反复 force-stop → 拉库 → 推库把库搞乱」的问题。
#
#   用法：
#     tools/qa-db-snapshot.sh snapshot [名字]
#         force-stop → 把 databases/eh.db(-wal/-shm) 拷到 qa-evidence/db-snapshots/<名字>/
#         并打印每张表行数
#
#     tools/qa-db-snapshot.sh restore <名字>
#         force-stop → 从快照推回 → 删 -wal/-shm/-journal/-lck → 打印行数
#
#     tools/qa-db-snapshot.sh rows
#         只打印当前库行数（force-stop 后拷副本查，不改设备）
#
#   规则（码匠 2026-12-07 定）：
#     - 库状态属于「实验前提」，每次验证前从快照恢复，验完对比行数
#     - 永远不要开着 App 读库；推库必须走 /data/local/tmp，不走 /sdcard
set -u

ADB=${ADB:-/d/dev/android-toolchain/sdk/platform-tools/adb.exe}
SERIAL=${SERIAL:-emulator-5554}
PKG=${PKG:-com.nmft.hentaiworld.app.debug}
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SNAPDIR="$ROOT/qa-evidence/db-snapshots"
PY=${PY:-/c/Users/feng/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/python/python.exe}

D() { "$ADB" -s "$SERIAL" "$@"; }

rows_of() { # $1 = 本地 db 文件
  "$PY" - "$1" <<'EOF'
import sqlite3,sys
try:
    c=sqlite3.connect(sys.argv[1])
    g=c.execute('select count(*) from GALLERIES').fetchone()[0]
    d=c.execute('select count(*) from DOWNLOADS').fetchone()[0]
    h=c.execute('select count(*) from HISTORY').fetchone()[0]
    p=c.execute('select count(*) from PROGRESS').fetchone()[0]
    v=c.execute('pragma user_version').fetchone()[0]
    print(f'v{v} GALLERIES={g} DOWNLOADS={d} HISTORY={h} PROGRESS={p}')
except Exception as e:
    print('ERR',e)
EOF
}

cmd_snapshot() {
  local name=${1:-$(date +%H%M%S)}
  local dir="$SNAPDIR/$name"
  mkdir -p "$dir"
  D shell am force-stop "$PKG"; sleep 2
  for f in eh.db eh.db-wal eh.db-shm; do
    D exec-out run-as "$PKG" cat "databases/$f" > "$dir/$f" 2>/dev/null || true
  done
  echo "snapshot -> $dir"
  rows_of "$dir/eh.db"
}

cmd_restore() {
  local name=$1
  local dir="$SNAPDIR/$name"
  [ -f "$dir/eh.db" ] || { echo "no snapshot: $dir"; exit 1; }
  D shell am force-stop "$PKG"; sleep 2
  D push "$dir/eh.db" /data/local/tmp/qa-restore.db >/dev/null
  D shell run-as "$PKG" cp /data/local/tmp/qa-restore.db databases/eh.db
  D shell run-as "$PKG" rm -f databases/eh.db-wal databases/eh.db-shm databases/eh.db-journal databases/eh.db.lck
  echo "restored <- $dir"
  cmd_rows
}

cmd_rows() {
  D shell am force-stop "$PKG"; sleep 2
  local tmp; tmp=$(mktemp)
  D exec-out run-as "$PKG" cat databases/eh.db > "$tmp" 2>/dev/null
  D exec-out run-as "$PKG" cat databases/eh.db-wal > "$tmp-wal" 2>/dev/null || true
  rows_of "$tmp"
  rm -f "$tmp" "$tmp-wal"
}

case "${1:-}" in
  snapshot) shift; cmd_snapshot "${1:-}" ;;
  restore)  shift; [ $# -ge 1 ] || { echo "usage: $0 restore <name>"; exit 1; }; cmd_restore "$1" ;;
  rows)     cmd_rows ;;
  *) sed -n '2,20p' "$0" ;;
esac
