#!/usr/bin/env bash
# 走 GitHub API 逐个文件提交。直连 git push 在这台机器上时通时断，ghproxy 不支持写。
set -euo pipefail
cd "$(dirname "$0")/.."

REPO=NanMuFengtai/ehviewer-ios

put() {
  local p="$1"
  local msg="$2"
  local sha
  sha=$(gh api "repos/$REPO/contents/$p" --jq .sha)
  local b64
  b64=$(base64 -w0 "$p")
  MESSAGE="$msg" B64="$b64" SHA="$sha" python -c '
import json,os
print(json.dumps({
  "message": os.environ["MESSAGE"],
  "content": os.environ["B64"],
  "sha": os.environ["SHA"],
  "branch": "main",
}, ))' > .gh-api-payload.json
  local new
  new=$(gh api -X PUT "repos/$REPO/contents/$p" --input .gh-api-payload.json --jq '.commit.sha')
  rm -f .gh-api-payload.json
  echo "OK $p -> $new"
}

while [ $# -gt 0 ]; do
  put "$1" "${2:-update $1}"
  shift 2
done
