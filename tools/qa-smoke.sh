#!/usr/bin/env bash
# HentaiWorld 出包前冒烟走查（adb 驱动，无人值守）。
#
# 用法：
#   bash tools/qa-smoke.sh [-s 序列号] [--pkg 包名] [--apk 新包.apk] [--only S05] [--list]
#
# 判据：全部通过退出码 0；任何一步失败打印「第 N 步失败：期望 X，实际 Y」、
#       把截图与 logcat 存到 out/qa-smoke/<时间戳>/、退出码 1；
#       没有可用设备直接退出码 2，绝不假装通过。
#
# 为什么要这个：返回键失效、设置页退不出来、点了没反应这类问题，靠「改完点一遍」
# 漏到用户手机上已经不是一次两次。这里把每条关键路径写成可复跑的步骤。

set -uo pipefail

ADB="${ADB:-/d/dev/android-toolchain/sdk/platform-tools/adb.exe}"
SERIAL="${SERIAL:-emulator-5554}"
PKG="com.nmft.hentaiworld.app.debug"
ACTIVITY="com.hippo.ehviewer.ui.MainActivity"
# mCurrentFocus 里报的是 manifest 包名（不带 .debug 后缀），所以前景判断按它比。
# 两个名字都允许，避免以后改包名时这里先崩。
FG_MATCH=""
APK=""
ONLY=""
LIST=0
STAMP="$(date +%Y%m%d-%H%M%S)"
EVID_ROOT="${EVID_ROOT:-out/qa-smoke}"
EVID="$EVID_ROOT/$STAMP"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

usage() { sed -n '2,12p' "$0" | sed 's/^# \{0,1\}//'; }

while [[ $# -gt 0 ]]; do
    case "$1" in
        -s) SERIAL="$2"; shift 2 ;;
        --pkg) PKG="$2"; shift 2 ;;
        --apk) APK="$2"; shift 2 ;;
        --only) ONLY="$2"; shift 2 ;;
        --list) LIST=1; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "未知参数：$1"; usage; exit 2 ;;
    esac
done

# ---------- 基础工具 ----------

adbdev() { "$ADB" -s "$SERIAL" "$@"; }

# 每步都可能用到的界面快照：一次 dump 拆成一行一个节点
dump_ui() {
    adbdev shell uiautomator dump /sdcard/qa-smoke-ui.xml >/dev/null 2>&1
    adbdev shell cat /sdcard/qa-smoke-ui.xml 2>/dev/null | tr '>' '\n' >"$TMP/ui.lines"
    [[ -s "$TMP/ui.lines" ]]
}

text_exists() { dump_ui && grep -qF -- "$1" "$TMP/ui.lines"; }

# 文本/描述节点 → "x y"（取最后一个匹配，通常是真正的可点节点）
find_center() {
    local pat="$1" sel="${2:-}"
    local line
    line=$(grep -F -- "$pat" "$TMP/ui.lines" | { [[ "$sel" == desc ]] && grep -F 'content-desc=' || cat; } | tail -1)
    [[ -z "$line" ]] && return 1
    echo "$line" | grep -o 'bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' | tail -1 |
        sed -n 's/bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]"/\1 \2 \3 \4/p' |
        awk '{printf "%d %d", ($1+$3)/2, ($2+$4)/2}'
}

tap_xy() { adbdev shell input tap "$1" "$2" >/dev/null 2>&1; sleep "${3:-1.2}"; }

# tap_text "设置" [--desc] [超时秒]
tap_text() {
    local pat="$1" mode="${2:-text}" deadline=$((SECONDS + ${3:-8}))
    while (( SECONDS < deadline )); do
        if dump_ui; then
            local c
            c=$(find_center "$pat" "$mode" || true)
            if [[ -n "$c" ]]; then
                tap_xy $c 1.2
                return 0
            fi
        fi
        sleep 1
    done
    return 1
}

wait_text() { # wait_text "文本" [超时秒]
    local pat="$1" deadline=$((SECONDS + ${2:-8}))
    while (( SECONDS < deadline )); do
        text_exists "$pat" && return 0
        sleep 1
    done
    return 1
}

back() { adbdev shell input keyevent KEYCODE_BACK >/dev/null 2>&1; sleep 1.4; }

# 「应用链接未验证」是 Android 12+ 对未验证 App Links 的系统级提醒，
# 每次冷启动都会弹、且盖在列表上，不处理会让后面每一步都点到弹窗上。
# 处理方式：勾「不再显示」再取消——只点文字不会切到复选框。
find_center_class() {
    local cls="$1" line
    line=$(grep -F "class=\"$cls\"" "$TMP/ui.lines" | tail -1)
    [[ -z "$line" ]] && return 1
    echo "$line" | grep -o 'bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' | tail -1 |
        sed -n 's/bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]"/\1 \2 \3 \4/p' |
        awk '{printf "%d %d", ($1+$3)/2, ($2+$4)/2}'
}

dismiss_app_links_dialog() {
    dump_ui || return 1
    grep -qF "应用链接未验证" "$TMP/ui.lines" || grep -qF "App links not verified" "$TMP/ui.lines" || return 1
    local box
    box=$(find_center_class "android.widget.CheckBox" || true)
    [[ -n "$box" ]] && tap_xy $box 0.6
    tap_text "取消" text 4 || tap_text "Cancel" text 4 || adbdev shell input keyevent KEYCODE_BACK
    sleep 1
    return 0
}

foreground() {
    adbdev shell dumpsys window 2>/dev/null | grep -m1 'mCurrentFocus' | tr -d '\r'
}

# 前台是不是这个应用：比 applicationId 和 manifest 包名两种写法
fg_ok() {
    local fg="$1"
    [[ -n "$fg" ]] || return 1
    [[ "$fg" == *"$PKG"* ]] && return 0
    [[ "$fg" == *"${PKG%.debug}"* ]] && return 0
    return 1
}

# 首页汉堡：抽屉打开时无障碍描述是「关闭导航菜单」，关着时汉堡没有描述，
# 所以不能用「点描述」来找它。判据是状态：抽屉已经开着就直接算通过，
# 否则按左上角点一次再看结果，最多试三次（切换动画期间点空很常见）。
open_drawer() {
    local i
    for i in 1 2 3; do
        if dump_ui && grep -qF "关闭导航菜单" "$TMP/ui.lines"; then
            return 0
        fi
        if tap_text "打开导航菜单" desc 2; then
            sleep 1
        fi
        tap_xy 110 130 1.6
        if wait_text "设置" 5; then return 0; fi
    done
    return 1
}

drawer_is_open() { dump_ui && grep -qF "关闭导航菜单" "$TMP/ui.lines"; }

close_drawer_if_open() {
    local i
    for i in 1 2 3; do
        drawer_is_open || return 0
        back
    done
    return 0
}

# 内容页就绪 = 没有盖在列表上的弹窗/登录页，且列表真的渲染出了条目。
# 不拿「主页」这类抽屉文字当判据：那是抽屉里的项，内容页上看不到。
content_ready() {
    dump_ui || return 1
    grep -qF "应用链接未验证" "$TMP/ui.lines" && return 1
    grep -qF "App links not verified" "$TMP/ui.lines" && return 1
    grep -qF "游客模式" "$TMP/ui.lines" && return 1
    local n
    n=$(grep -o 'text="[^"]\{8,\}"' "$TMP/ui.lines" | wc -l)
    (( n >= 3 ))
}

ensure_content_page() {
    # 冷启动可能撞上「应用链接未验证」的系统提醒
    dismiss_app_links_dialog || true
    # 首次启动可能停在免责声明或登录页，按游客模式进
    if wait_text "游客模式" 3; then
        tap_text "游客模式" text 6 || true
        sleep 2
    fi
    local deadline=$((SECONDS + 15))
    while (( SECONDS < deadline )); do
        content_ready && return 0
        sleep 1
    done
    return 1
}

shot() {
    mkdir -p "$EVID"
    adbdev exec-out screencap -p >"$EVID/$1.png" 2>/dev/null || true
}

save_logcat() {
    mkdir -p "$EVID"
    adbdev logcat -d -t 400 >"$EVID/$1-logcat.txt" 2>/dev/null || true
}

# ---------- 失败口径 ----------
STEP_NO=0
STEP_NAME=""
STEP_TOTAL=9

begin() { STEP_NO="$1"; STEP_NAME="$2"; echo; echo "[$STEP_NO/$STEP_TOTAL] $STEP_NAME"; }
pass() { echo "  ✅ $1"; }

die() { # 期望 实际
    echo "  第 $STEP_NO 步失败（$STEP_NAME）：期望 $1，实际 $2"
    shot "step$STEP_NO-fail"
    save_logcat "step$STEP_NO"
    echo "  证据：$EVID/step$STEP_NO-fail.png  $EVID/step$STEP_NO-logcat.txt"
    exit 1
}

skip() {
    echo "  ⏭  $1"
}

# ---------- 各步骤 ----------

step1_cold_start() {
    begin 1 "冷启动到首屏"
    adbdev shell am force-stop "$PKG" >/dev/null 2>&1
    sleep 1
    local out
    out=$(adbdev shell am start -W -n "$PKG/$ACTIVITY" 2>&1)
    echo "$out" | grep -q "Complete" || die "启动命令返回 Complete" "$(echo "$out" | tr '\n' ' ' | cut -c1-160)"
    sleep 2
    ensure_content_page || die "首屏出现列表内容（主页/热门）" "首屏没有可读内容，见截图"

    local pid
    pid=$(adbdev shell pidof "$PKG" 2>/dev/null | tr -d '\r')
    [[ -n "$pid" ]] || die "进程存活" "pidof 为空，启动后就死了"
    local fg
    fg=$(foreground)
    fg_ok "$fg" || die "前台是 $PKG" "$fg"
    local total
    total=$(echo "$out" | sed -n 's/.*TotalTime: \([0-9]*\).*/\1/p' | head -1)
    pass "启动完成 ${total:-?}ms，进程 $pid，前台 $PKG"
}

step2_drawer_settings_back() {
    begin 2 "抽屉 → 设置 → 返回（不许退出应用）"
    open_drawer || die "抽屉打开（能看到设置项）" "抽屉没开或没有设置项"
    pass "抽屉已打开"

    tap_text "设置" text 8 || tap_text "设置" desc 4 || die "点到抽屉里的设置" "找不到设置入口"
    wait_text "检查更新" 8 || die "进入设置页（有「检查更新」）" "点设置后没进设置页"
    pass "进入设置页"

    back
    local fg
    fg=$(foreground)
    fg_ok "$fg" || die "返回后还在应用内" "返回后前台变成：$fg（疑似直接退出）"
    text_exists "检查更新" && die "返回后离开设置页" "还在设置页，返回键没生效"
    pass "返回后回到内容页，应用没有退出"
}

step3_settings_update_back() {
    begin 3 "设置 → 检查更新 → 返回（回设置，不跳首屏）"
    open_drawer || die "抽屉打开" "抽屉没开"
    tap_text "设置" text 8 || tap_text "设置" desc 4 || die "进设置" "找不到设置入口"
    wait_text "检查更新" 8 || die "设置页打开" "没进设置页"

    tap_text "检查更新" text 8 || die "点到检查更新" "找不到「检查更新」"
    wait_text "当前版本" 10 || die "进入检查更新页" "没有「当前版本」，更新页没打开"
    pass "检查更新页已打开"

    back
    text_exists "检查更新" || die "返回后回到设置页" "返回后没有设置页内容"
    pass "返回落回设置页"
    back
    wait_text "主页" 6 || wait_text "热门" 6 || true
}

step4_settings_about_back() {
    begin 4 "设置 → 关于 → 返回"
    open_drawer || die "抽屉打开" "抽屉没开"
    tap_text "设置" text 8 || tap_text "设置" desc 4 || die "进设置" "找不到设置入口"
    wait_text "关于" 8 || die "设置页有「关于」" "设置页没有关于入口"
    tap_text "关于" text 8 || die "点到关于" "点不到关于"
    sleep 1
    back
    text_exists "检查更新" || die "返回后回到设置页" "返回后不是设置页"
    pass "关于 → 返回落回设置页"
    back
    sleep 1
}

step5_switch_site() {
    begin 5 "切源：抽屉切到禁漫，抽屉自动收起、条目结构跟着换"
    open_drawer || die "抽屉打开" "抽屉没开"
    tap_text "禁" text 8 || die "点到禁漫胶囊" "找不到禁漫胶囊"
    # 切换有 420ms 胶囊 + 240ms 收起，给足时间
    sleep 3
    if text_exists "关闭导航菜单"; then die "切源后抽屉自动收起" "抽屉还开着"; fi
    ensure_content_page >/dev/null 2>&1 || true
    open_drawer || die "切源后还能打开抽屉" "抽屉打不开了"

    local fg
    fg=$(foreground)
    fg_ok "$fg" || die "切源后还在应用内" "$fg"
    text_exists "订阅" && die "抽屉条目换成禁漫的结构（没有 E 站的「订阅」）" "还显示 E 站的订阅项，切源没生效"
    pass "抽屉已切成禁漫结构（无订阅项）"

    # 切回 E 站，别把设备留在别的源上
    tap_text "E" text 8 || true
    sleep 3
}

step6_detail_and_back() {
    begin 6 "进详情 → 返回（列表位置不丢）"
    ensure_content_page >/dev/null 2>&1 || true
    dump_ui || die "能读到列表" "读不到界面"
    # 取列表里第一个可点的作品标题（列表项文本一般较长）
    local title
    title=$(grep -o 'text="[^"]\{6,\}"' "$TMP/ui.lines" | sed 's/^text="//; s/"$//' |
        grep -v -E '^(主页|热门|排行|订阅|收藏|历史|下载|设置|搜索|返回|菜单)$' | head -1)
    [[ -n "$title" ]] || die "列表里有作品标题" "列表是空的，没法验详情返回"
    tap_text "$title" text 6 || die "点进详情" "点不到列表条目"
    sleep 2
    text_exists "主页" && die "进入详情页" "点了标题但还停在列表"

    back
    wait_text "$title" 8 || die "返回后列表还在（同一本 $title 仍可见）" "返回后找不到刚才那本，列表被重置或退出了应用"
    pass "详情返回后列表位置保留"
}

step7_downloads_page() {
    begin 7 "下载页能进能出"
    open_drawer || die "抽屉打开" "抽屉没开"
    tap_text "下载" text 8 || die "点到下载" "找不到下载入口"
    sleep 2
    local fg
    fg=$(foreground)
    fg_ok "$fg" || die "下载页在应用内" "$fg"
    pass "进入下载页"
    back
    text_exists "下载" || true
    sleep 1
    open_drawer || die "退出下载页后能回列表" "返回后抽屉打不开，疑似卡在下载页"
    pass "下载页可进可出"
    close_drawer_if_open
}

step8_favorites_history() {
    begin 8 "收藏页、历史页能进能出"
    local page
    for page in 收藏 历史; do
        open_drawer || die "抽屉打开（验 $page）" "抽屉没开"
        tap_text "$page" text 8 || die "点到$page" "找不到$page入口"
        sleep 2
        local fg
        fg=$(foreground)
        fg_ok "$fg" || die "$page 页在应用内" "$fg"
        back
        sleep 1
        open_drawer || die "$page 返回后能回列表" "返回后抽屉打不开，疑似卡在$page 页"
        close_drawer_if_open
        pass "$page 页可进可出"
    done
}

step9_reinstall_keeps_data() {
    begin 9 "覆盖安装后数据还在"
    local apk="${APK:-}"
    if [[ -z "$apk" ]]; then
        skip "没传 --apk，跳过覆盖安装（手工验：adb install -r 后看历史/收藏是否还在）"
        return 0
    fi
    [[ -f "$apk" ]] || die "APK 文件存在：$apk" "文件不存在"

    adbdev shell am force-stop "$PKG" >/dev/null 2>&1
    local before after
    before=$(adbdev shell run-as "$PKG" ls -l databases/eh.db 2>/dev/null | awk '{print $5}' | tr -d '\r')
    [[ -n "$before" ]] || die "能读到应用数据库（debug 包可 run-as）" "run-as 读不到 databases/eh.db"

    adbdev install -r "$apk" >"$TMP/install.log" 2>&1
    grep -q "Success" "$TMP/install.log" || die "覆盖安装成功" "$(tail -3 "$TMP/install.log" | tr '\n' ' ')"

    after=$(adbdev shell run-as "$PKG" ls -l databases/eh.db 2>/dev/null | awk '{print $5}' | tr -d '\r')
    [[ -n "$after" ]] || die "覆盖安装后数据库还在" "eh.db 不见了，数据被清"
    # 只比大小会漏「结构变了、数据还在」的情况，但清库一定掉到 0 或消失
    [[ "$after" -ge $((before > 0 ? before * 8 / 10 : 0)) ]] ||
        die "覆盖安装后数据库大小不缩水（before=${before}）" "after=${after}，数据疑似被清"

    adbdev shell am start -W -n "$PKG/$ACTIVITY" >/dev/null 2>&1
    sleep 2
    ensure_content_page >/dev/null 2>&1 || true
    pass "覆盖安装成功，eh.db 保留（${before} → ${after} 字节）"
}

# ---------- 主流程 ----------

STEPS=(step1_cold_start step2_drawer_settings_back step3_settings_update_back step4_settings_about_back
    step5_switch_site step6_detail_and_back step7_downloads_page step8_favorites_history
    step9_reinstall_keeps_data)

if (( LIST )); then
    STEP_TOTAL=${#STEPS[@]}
    echo "共 $STEP_TOTAL 步："
    for s in "${STEPS[@]}"; do printf '  %-28s %s\n' "$s" "$(declare -f "$s" | sed -n 's/^ *begin [0-9]* "\([^"]*\)".*/\1/p' | head -1)"; done
    exit 0
fi

# 设备检查：没有设备就明确报错，不许假装跑过
if ! "$ADB" devices 2>/dev/null | tr -d '\r' | awk -v s="$SERIAL" '$1==s && $2=="device"{found=1} END{exit !found}'; then
    echo "没有可用设备：$SERIAL（adb devices 里没有它）"
    echo "先起机位，例如：emulator -avd qa-20261206 -port 5554 &"
    exit 2
fi

mkdir -p "$EVID"
echo "=== HentaiWorld 冒烟走查 ==="
echo "设备：$SERIAL"
echo "包名：$PKG"
echo "证据：$EVID"

if [[ -n "$APK" ]]; then
    echo "先装包：$APK"
    adbdev install -r "$APK" >"$TMP/install0.log" 2>&1 || {
        echo "装包失败："; tail -5 "$TMP/install0.log"; exit 1; }
fi

STEP_TOTAL=${#STEPS[@]}
FAILED=0
for s in "${STEPS[@]}"; do
    if [[ -n "$ONLY" ]]; then
        # --only S05 只跑对应编号
        num=$(declare -f "$s" | sed -n 's/^ *begin \([0-9]*\) .*/\1/p' | head -1)
        [[ "$ONLY" == "S0$num" || "$ONLY" == "s0$num" || "$ONLY" == "step${num}" ]] || continue
    fi
    if ! "$s"; then
        FAILED=1
        break
    fi
done

echo
if (( FAILED )); then
    exit 1
fi
echo "=== 全部通过（$STEP_TOTAL 步）==="
save_logcat "final"
echo "logcat：$EVID/final-logcat.txt"
exit 0
