#!/usr/bin/env bash
# 走 GitHub API 逐个文件提交。直连 git push 在这台机器上时通时断，ghproxy 不支持写。
# 用法: bash tools/push-ios-files.sh <path> <message> [<path> <message> ...]
set -euo pipefail
cd "$(dirname "$0")/.."

REPO=NanMuFengtai/ehviewer-ios

put() {
  local p="$1"
  local msg="$2"
  local sha
  sha=$(gh api "repos/$REPO/contents/$p" --jq .sha 2>/dev/null || true)
  local b64
  b64=$(base64 -w0 "$p")
  MESSAGE="$msg" B64="$b64" SHA="$sha" python -c '
import json, os
d = {"message": os.environ["MESSAGE"],
     "content": os.environ["B64"],
     "branch": "main"}
sha = os.environ.get("SHA", "").strip()
if sha:
    d["sha"] = sha
print(json.dumps(d))' > .gh-api-payload.json
  local out
  if out=$(gh api -X PUT "repos/$REPO/contents/$p" --input .gh-api-payload.json --jq '.commit.sha' 2>&1); then
    echo "OK $p -> $out"
  else
    echo "FAIL $p: $out"
    rm -f .gh-api-payload.json
    return 1
  fi
  rm -f .gh-api-payload.json
}

while [ $# -gt 0 ]; do
  put "$1" "${2:-update $1}"
  shift 2 || break
done
