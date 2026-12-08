#!/usr/bin/env bash
# sync-e2e workflow 里「跑端到端」那一步的全部逻辑。
#
# 为什么单独成文件，而不是写在 workflow 的 `script:` 里：
# reactivecircus/android-emulator-runner 的 `script` 是**逐行**交给 /usr/bin/sh 执行的
# （日志里能看到一行一条 `[command]/usr/bin/sh -c ...`）。多行 `{ ... } >> file` 这种
# 块会被拆成独立的几条命令，`{` 单独一行就报
#
#     /usr/bin/sh: 1: Syntax error: end of file unexpected (expecting "}")
#
# 于是 21 PASS / 0 FAIL 的干净结果也被判成失败（`48024969151` 就是这个）。
# 整段挪进这个文件、workflow 里只留一行调用，行为就正常了。
# 另外这里能用 bash（脚本自己带 shebang），`PIPESTATUS`、`[[ ]]` 之类也不受限。
set -uo pipefail

cd "$(dirname "$0")/.." || exit 2

started=$(date +%s)

# CI 上用 PATH 里的 adb 和 emulator-5554；本地想复跑这一步可以
#   ADB=/d/dev/.../adb.exe CI_DEVICE_A=emulator-5558 bash tools/ci-e2e-step.sh
# 不用 `| tee`：先落文件再 cat，`$?` 取到的才是 e2e 脚本自己的退出码。
ADB="${ADB:-adb}" bash tools/sync-e2e.sh --device-a "${CI_DEVICE_A:-emulator-5554}" > /tmp/e2e.log 2>&1
code=$?
cat /tmp/e2e.log
elapsed=$(( $(date +%s) - started ))

summary="${GITHUB_STEP_SUMMARY:-/dev/null}"
{
    echo "## 同步端到端（观察期）"
    echo ""
    echo "| 项 | 值 |"
    echo "| --- | --- |"
    echo "| 退出码 | $code |"
    echo "| 耗时 | ${elapsed}s |"
    echo ""
    echo '```'
    grep -E '^(== |  PASS|  FAIL|  SKIP|  PASS [0-9])' /tmp/e2e.log || tail -20 /tmp/e2e.log
    echo '```'
} >> "$summary"

exit "$code"
