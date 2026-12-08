#!/usr/bin/env bash
# CI 里跑同步端到端（tools/sync-e2e.sh），并把退出码 / 耗时 / 场景表写进 job summary。
#
# 为什么单独成文件、而不是直接写在 workflow 的 `script:` 里：
# reactivecircus/android-emulator-runner 对 `script:` 是**逐行** `sh -c` 执行，
#   - 行与行之间变量不传递（`code=$?` 到下一行就是空，`exit "$code"` 报
#     `Illegal number:`）；
#   - 多行 `{ … }` 块会被拆散，报 `Syntax error: end of file unexpected`。
# 整段逻辑必须在一个进程里跑，所以收进这个脚本，workflow 只留一行 `bash tools/sync-e2e-ci.sh`。
#
# 环境：runner 上 adb 走 PATH，不能用手册里的 Windows 路径。

set -uo pipefail

cd "$(dirname "$0")/.." || exit 1

DEVICE="${1:-emulator-5554}"
LOG=/tmp/e2e.log

chmod +x tools/sync-e2e.sh || exit 1

started=$(date +%s)
code=0
ADB=adb bash tools/sync-e2e.sh --device-a "$DEVICE" > "$LOG" 2>&1 || code=$?
elapsed=$(( $(date +%s) - started ))

# 先把完整日志打出来，artifact 之外在网页上也能直接看
cat "$LOG"

# 观察期要看的是「哪些场景在红、跑多久」，两样都写进 summary，
# 两三周后拿这张表决定能不能改成阻断。
{
    echo "## 同步端到端（观察期）"
    echo ""
    echo "| 项 | 值 |"
    echo "| --- | --- |"
    echo "| 退出码 | ${code} |"
    echo "| 耗时 | ${elapsed}s |"
    echo ""
    echo '```'
    grep -E '^(== |  PASS|  FAIL|  SKIP|  PASS [0-9])' "$LOG" || tail -20 "$LOG"
    echo '```'
} >> "${GITHUB_STEP_SUMMARY:-/dev/null}"

exit "$code"
