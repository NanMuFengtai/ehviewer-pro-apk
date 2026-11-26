#!/usr/bin/env bash
# 走 GitHub API 逐个文件提交。直连 git push 在这台机器上时通时断，ghproxy 不支持写。
# 用法: bash tools/push-ios-files.sh <path> [message] [<path> [message] ...]
set -euo pipefail
cd "$(dirname "$0")/.."

REPO=NanMuFengtai/ehviewer-ios

put() {
  local p="$1"
  local msg="$2"
  local sha
  # 新文件在远端不存在，取不到 sha 就按新建提交
  sha=$(gh api "repos/$REPO/contents/$p" --jq .sha 2>/dev/null || true)
  local b64
  b64=$(base64 -w0 "$p")
  MESSAGE="$msg" B64="$b64" SHA="$sha" python -c '
import json, os
d = {"message": os.environ["MESSAGE"], "content": os.environ["B64"], "branch": "main"}
if os.environ.get("SHA"):
    d["sha"] = os.environ["SHA"]
print(json.dumps(d))' > .gh-api-payload.json
  local new
  new=$(gh api -X PUT "repos/$REPO/contents/$p" --input .gh-api-payload.json --jq '.commit.sha')
  rm -f .gh-api-payload.json
  echo "OK $p -> $new"
}

while [ $# -gt 0 ]; do
  put "$1" "${2:-update $1}"
  shift 2
done
