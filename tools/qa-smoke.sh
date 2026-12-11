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
#
# 跟 IA 的约定：抽屉结构变了，这里必须跟着改判据，否则就是假绿。
# 当前 IA（12-11 重构后）：源胶囊 + 全局「收藏 / 历史 / 下载」+ 当前源内容页 + 左下角齿轮设置。

set -uo pipefail

ADB="${ADB:-/d/dev/android-toolchain/sdk/platform-tools/adb.exe}"
SERIAL="${SERIAL:-emulator-5554}"
PKG="com.nmft.hentaiworld.app.debug"
ACTIVITY="com.hippo.ehviewer.ui.MainActivity"
APK=""
ONLY=""
LIST=0
STAMP="$(date +%Y%m%d-%H%M%S)"
EVID_ROOT="${EVID_ROOT:-out/qa-smoke}"
EVID="$EVID_ROOT/$STAMP"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# 文案会随系统语言变：抽屉里的「收藏」是写死的简体，其余走资源（中/英两套都要认）。
L_SETTINGS="设置|Settings"
# 全局那条叫「全部收藏 / All favourites」，跟各源自己的「收藏 / Favourite」是两个入口：
# 只写 "收藏|Favourite" 会先匹配到各源那条，进的就是站内收藏页（假绿）。
L_FAVOURITE="全部收藏|All favourites"
L_HISTORY="历史|History"
L_DOWNLOADS="下载|Downloads"
L_APPEARANCE="外观|Appearance"

usage() { sed -n '2,15p' "$0" | sed 's/^# \{0,1\}//'; }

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

_bounds_to_xy() {
    sed -n 's/bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]"/\1 \2 \3 \4/p' |
        awk '{printf "%d %d", ($1+$3)/2, ($2+$4)/2}'
}

# 文本/描述节点 → "x y"；$3=first 取第一个匹配（抽屉里「收藏」有全局和该源两个）
find_center() {
    local pat="$1" sel="${2:-}" order="${3:-last}" lines
    lines=$(grep -F -- "$pat" "$TMP/ui.lines")
    [[ -z "$lines" ]] && return 1
    if [[ "$sel" == desc ]]; then
        lines=$(echo "$lines" | grep -F 'content-desc=')
        [[ -z "$lines" ]] && return 1
    fi
    if [[ "$order" == first ]]; then
        echo "$lines" | head -1 | grep -o 'bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' | head -1 | _bounds_to_xy
    else
        echo "$lines" | tail -1 | grep -o 'bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' | tail -1 | _bounds_to_xy
    fi
}

find_center_class() {
    local cls="$1" line
    line=$(grep -F "class=\"$cls\"" "$TMP/ui.lines" | tail -1)
    [[ -z "$line" ]] && return 1
    echo "$line" | grep -o 'bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' | tail -1 | _bounds_to_xy
}

tap_xy() { adbdev shell input tap "$1" "$2" >/dev/null 2>&1; sleep "${3:-1.2}"; }

# tap_text "文本" [text|desc] [超时] [first|last]
tap_text() {
    local pat="$1" mode="${2:-text}" deadline=$((SECONDS + ${3:-8})) order="${4:-last}"
    while (( SECONDS < deadline )); do
        if dump_ui; then
            local c
            c=$(find_center "$pat" "$mode" "$order" || true)
            if [[ -n "$c" ]]; then
                tap_xy $c 1.2
                return 0
            fi
        fi
        sleep 1
    done
    return 1
}

# tap_label "中文|English" [超时] [first|last] —— 逐个候选试，谁先点到算谁
tap_label() {
    local pats="$1" secs="${2:-6}" order="${3:-last}" p
    local IFS='|'
    for p in $pats; do
        tap_text "$p" text "$secs" "$order" && return 0
    done
    return 1
}

# tap_source_tab "禁漫|JM" [轮数] —— 点内容页顶部源标签条上的某个源。
#
# 标签条只把「当前源附近」滚进可见区，别的源可能在屏幕外（比如在禁漫上想点 E-Hentai，
# E 已经被滚出去了）。所以找不到就横滑标签条再试，别拿坐标硬猜。
tap_source_tab() {
    local pats="$1" tries="${2:-3}" i
    for i in $(seq 1 "$tries"); do
        if tap_label "$pats" 4; then return 0; fi
        # 左右交替滑：目标在右边就向左滑、在左边就向右滑，别只往一个方向找
        if (( i % 2 == 1 )); then
            adbdev shell input swipe 950 295 300 295 300
        else
            adbdev shell input swipe 300 295 950 295 300
        fi
        sleep 1
    done
    return 1
}

tap_label_desc() {
    local pats="$1" secs="${2:-6}" p
    local IFS='|'
    for p in $pats; do
        tap_text "$p" desc "$secs" && return 0
    done
    return 1
}

wait_text() {
    local pat="$1" deadline=$((SECONDS + ${2:-8}))
    while (( SECONDS < deadline )); do
        text_exists "$pat" && return 0
        sleep 1
    done
    return 1
}

wait_any_text() { # "中文|English" [超时]
    local pats="$1" secs="${2:-8}" p
    local IFS='|'
    for p in $pats; do
        wait_text "$p" "$secs" && return 0
    done
    return 1
}

back() { adbdev shell input keyevent KEYCODE_BACK >/dev/null 2>&1; sleep 1.4; }

foreground() {
    adbdev shell dumpsys window 2>/dev/null | grep -m1 'mCurrentFocus' | tr -d '\r'
}

# 前台是不是这个应用。mCurrentFocus 里报的是 manifest 包名（不带 .debug），两种写法都认。
fg_ok() {
    local fg="$1"
    [[ -n "$fg" ]] || return 1
    [[ "$fg" == *"$PKG"* ]] && return 0
    [[ "$fg" == *"${PKG%.debug}"* ]] && return 0
    return 1
}

# 「应用链接未验证」是 Android 12+ 对未验证 App Links 的系统提醒，
# 每次冷启动都会弹、且盖在列表上，不处理后面每一步都会点在弹窗上。
# 处理方式：勾「不再显示」再取消——只点文字不会切到复选框。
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

# 内容页就绪 = 没有盖在列表上的弹窗/登录页，且列表真的渲染出了条目。
content_ready() {
    dump_ui || return 1
    grep -qF "应用链接未验证" "$TMP/ui.lines" && return 1
    grep -qF "App links not verified" "$TMP/ui.lines" && return 1
    grep -qF "游客模式" "$TMP/ui.lines" && return 1
    grep -qF "Guest mode" "$TMP/ui.lines" && return 1
    local n
    n=$(grep -o 'text="[^"]\{8,\}"' "$TMP/ui.lines" | wc -l)
    (( n >= 3 ))
}

ensure_content_page() {
    dismiss_app_links_dialog || true
    if wait_text "游客模式" 3 || wait_text "Guest mode" 3; then
        tap_text "游客模式" text 6 || tap_text "Guest mode" text 6 || true
        sleep 2
    fi
    local deadline=$((SECONDS + 15))
    while (( SECONDS < deadline )); do
        content_ready && return 0
        sleep 1
    done
    # 网络断/超时不是「启动失败」：只要界面渲染出了错误态与重试入口，说明 App 活着。
    # 首屏这条判的是「冷启动不崩」，不是「网络一定通」——绑到网络上就是假红（夜里代理断过一次）。
    if wait_text "重试" 2 || wait_text "Retry" 2; then
        NET_DEGRADED=1
        return 0
    fi
    return 1
}

# 抽屉打开时无障碍描述是「关闭导航菜单」/「Close navigation menu」；关着时汉堡没有描述，只能按坐标点。
# 注意：判据不能绑死中文——英文机上描述是 "Close navigation menu"，写死中文会假红（5560 上就踩过）。
drawer_is_open() { dump_ui && { grep -qF "关闭导航菜单" "$TMP/ui.lines" || grep -qi "close navigation menu" "$TMP/ui.lines"; }; }

open_drawer() {
    local i
    for i in 1 2 3; do
        drawer_is_open && return 0
        tap_xy 110 130 1.8
        if drawer_is_open; then
            sleep 0.8   # 等抽屉动画落定：半途 dump 拿到的还是内容页的节点
            return 0
        fi
    done
    return 1
}

close_drawer_if_open() {
    local i
    for i in 1 2 3; do
        drawer_is_open || return 0
        back
    done
    return 0
}

# 抽屉顶部的源胶囊是折叠的（显示当前源 + 一个箭头），点开才列出六源。
# 它的文案是当前源的名字，会随语言变，所以不按名字找——取抽屉里第一个文本节点点。
tap_drawer_capsule() {
    local i line c
    for i in 1 2 3; do
        dump_ui || return 1
        # 取抽屉左侧区域（x 起点 < 820）里最靠上的文本节点，那就是胶囊上的当前源名
        line=$(awk -F'bounds="' '/text="[^"]/ {split($2,a,"["); split(a[2],b,","); if (b[1]+0 < 820) {print; exit}}' "$TMP/ui.lines")
        [[ -z "$line" ]] && return 1
        c=$(echo "$line" | grep -o 'bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' | head -1 | _bounds_to_xy)
        [[ -z "$c" ]] && return 1
        tap_xy $c 1.5
        if wait_text "禁漫" 4 || wait_text "JM" 4; then
            return 0
        fi
    done
    return 1
}

# 合并页顶部必须能看到源筛选 chip：全部 + 至少 3 个源首字（E/N/H/漫/禁/哔）。
# 「全部」是写死的简体，其它是源首字，所以不随系统语言变。
has_source_chips() {
    dump_ui || return 1
    grep -qF 'text="全部"' "$TMP/ui.lines" || return 1
    local n
    n=$(grep -oE 'text="(E|N|H|漫|禁|哔)"' "$TMP/ui.lines" | wc -l)
    (( n >= 3 ))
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
STEP_TOTAL=10

begin() { STEP_NO="$1"; STEP_NAME="$2"; echo; echo "[$STEP_NO/$STEP_TOTAL] $STEP_NAME"; }
pass() { echo "  ✅ $1"; }
skip() { echo "  ⏭  $1"; }

die() { # 期望 实际
    echo "  第 $STEP_NO 步失败（$STEP_NAME）：期望 $1，实际 $2"
    shot "step$STEP_NO-fail"
    save_logcat "step$STEP_NO"
    echo "  证据：$EVID/step$STEP_NO-fail.png  $EVID/step$STEP_NO-logcat.txt"
    exit 1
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
    ensure_content_page || die "首屏出现列表内容（或网络错误态）" "首屏没有可读内容，见截图"

    local pid
    pid=$(adbdev shell pidof "$PKG" 2>/dev/null | tr -d '\r')
    [[ -n "$pid" ]] || die "进程存活" "pidof 为空，启动后就死了"
    local fg
    fg=$(foreground)
    fg_ok "$fg" || die "前台是 $PKG" "$fg"
    local total
    total=$(echo "$out" | sed -n 's/.*TotalTime: \([0-9]*\).*/\1/p' | head -1)
    if [[ "${NET_DEGRADED:-0}" == "1" ]]; then
        pass "启动完成 ${total:-?}ms，进程 $pid（网络不可用，界面是错误态+重试，按设计不算失败）"
    else
        pass "启动完成 ${total:-?}ms，进程 $pid，前台 $PKG"
    fi
}

step2_drawer_settings_back() {
    begin 2 "抽屉 → 齿轮设置 → 返回（不许退出应用）"
    open_drawer || die "抽屉打开" "抽屉没开"
    pass "抽屉已打开"

    # 设置不再占导航行，是左下角只有图标的按钮：按 content-desc 点，失败再按左下角坐标兜底
    tap_label_desc "$L_SETTINGS" 6 || tap_xy 60 2300 2 ||
        die "点到左下角齿轮（content-desc=设置）" "找不到齿轮，也没在左下角点开"
    wait_any_text "$L_APPEARANCE" 8 || die "进入设置页（有外观/账号这些分组）" "点齿轮后没进设置页"
    pass "进入设置页"

    back
    local fg
    fg=$(foreground)
    fg_ok "$fg" || die "返回后还在应用内" "返回后前台变成：$fg（疑似直接退出）"
    if text_exists "外观" || text_exists "Appearance"; then
        die "返回后离开设置页" "还在设置页，返回键没生效"
    fi
    pass "返回后回到内容页，应用没有退出"
}

step3_settings_update_back() {
    begin 3 "设置 → 检查更新 → 返回（回设置，不跳首屏）"
    open_drawer || die "抽屉打开" "抽屉没开"
    tap_label_desc "$L_SETTINGS" 6 || tap_xy 60 2300 2 || die "进设置" "找不到齿轮"
    wait_any_text "$L_APPEARANCE" 8 || die "设置页打开" "没进设置页"

    tap_label "检查更新|Check for updates" 8 || die "点到检查更新" "找不到「检查更新」"
    wait_text "版本" 10 || die "进入检查更新页（有版本信息）" "没有版本信息，更新页没打开"
    pass "检查更新页已打开"

    back
    wait_any_text "$L_APPEARANCE" 6 || die "返回后回到设置页" "返回后没有设置页内容（返回栈被重建？）"
    pass "返回落回设置页"
    back
    sleep 1
}

step4_settings_about_back() {
    begin 4 "设置 → 关于 → 返回"
    open_drawer || die "抽屉打开" "抽屉没开"
    tap_label_desc "$L_SETTINGS" 6 || tap_xy 60 2300 2 || die "进设置" "找不到齿轮"
    wait_any_text "$L_APPEARANCE" 8 || die "设置页打开" "没进设置页"
    tap_label "关于|About" 8 || die "点到关于" "点不到关于"
    sleep 1
    back
    wait_any_text "$L_APPEARANCE" 6 || die "返回后回到设置页" "返回后不是设置页"
    pass "关于 → 返回落回设置页"
    back
    sleep 1
}

step5_switch_site() {
    begin 5 "切源：内容页顶部源标签条，点禁漫，内容页与抽屉条目结构跟着换"
    ensure_content_page >/dev/null 2>&1 || true
    # 源切换已从抽屉折叠胶囊移到内容页顶部的常驻标签条（12-11 夜）：一步点到，不再开抽屉
    tap_source_tab "禁漫|JM" 3 || die "在顶部源标签条点到禁漫" "源标签条里找不到禁漫"
    sleep 3
    local fg
    fg=$(foreground)
    fg_ok "$fg" || die "切源后还在应用内" "$fg"
    open_drawer || die "切源后抽屉还能打开" "抽屉打不开了"
    if text_exists "订阅" || text_exists "Subscription"; then
        die "抽屉条目换成禁漫的结构（没有 E 站的订阅项）" "还显示 E 站的订阅项，切源没生效"
    fi
    close_drawer_if_open || true
    pass "切到禁漫：抽屉结构换成禁漫（无订阅项）"

    # 切回 E 站，别把设备留在别的源上（切到禁漫后 E 会被滚出屏幕，要横滑回来）
    tap_source_tab "E-Hentai" 4 || true
    sleep 3
}

step6_detail_and_back() {
    begin 6 "进详情 → 返回（列表位置不丢）"
    ensure_content_page >/dev/null 2>&1 || true
    dump_ui || die "能读到列表" "读不到界面"
    local title
    title=$(grep -o 'text="[^"]\{6,\}"' "$TMP/ui.lines" | sed 's/^text="//; s/"$//' |
        grep -v -E '^(主页|热门|排行|订阅|收藏|历史|下载|设置|搜索|返回|菜单|HentaiWorld)$' | head -1)
    [[ -n "$title" ]] || die "列表里有作品标题" "列表是空的，没法验详情返回"
    tap_text "$title" text 6 || die "点进详情" "点不到列表条目"
    # 详情的判据用「阅读」按钮：列表页上没有它，详情页必有（中/英都认）。
    # 不能拿「有没有长文本」判——列表和详情都有一堆长文本，那样永远为真。
    wait_any_text "阅读|Read" 10 || die "进入详情页（出现阅读按钮）" "点了标题但还停在列表"

    back
    wait_text "$title" 10 || die "返回后列表还在（同一本 $title 仍可见）" "返回后找不到刚才那本，列表被重置或退出了应用"
    pass "详情返回后列表位置保留"
}

# 全局三页：收藏 / 历史 / 下载。共同特征是顶部有源筛选 chip，
# 所以判据不只是「进去了」，还要「进的是合并页」——否则点到该源自己的页面也会假绿。
open_unified_page() { # $1=标签候选 $2=中文名
    local label="$1" name="$2"
    open_drawer || die "抽屉打开（验 $name）" "抽屉没开"
    # 抽屉里「收藏」既有全局的一条、也有当前源的一条，全局在前，所以取第一个
    tap_label "$label" 8 first || die "点到抽屉里的全局「$name」" "找不到 $name 入口"
    sleep 2
    local fg
    fg=$(foreground)
    fg_ok "$fg" || die "$name 页在应用内" "$fg"
}

step7_unified_downloads() {
    begin 7 "全局下载页（六源合并）能进能出，且是合并页"
    open_unified_page "$L_DOWNLOADS" "下载"
    has_source_chips || die "下载页顶部有源筛选 chip（全部/E/N/H/漫/禁/哔）" "没看到筛选 chip，可能进错了页面"
    pass "进入全局下载页，源筛选 chip 在"
    back
    sleep 1
    open_drawer || die "退出下载页后能回列表" "返回后抽屉打不开，疑似卡在下载页"
    close_drawer_if_open
    pass "下载页可进可出"
}

step8_unified_history() {
    begin 8 "全局历史页（六源合并）能进能出，且是合并页"
    open_unified_page "$L_HISTORY" "历史"
    has_source_chips || die "历史页顶部有源筛选 chip" "没看到筛选 chip，可能进错了页面"
    pass "进入全局历史页，源筛选 chip 在"
    back
    sleep 1
    open_drawer || die "退出历史页后能回列表" "返回后抽屉打不开，疑似卡在历史页"
    close_drawer_if_open
    pass "历史页可进可出"
}

step9_unified_favorites() {
    begin 9 "全局收藏页（本地镜像，六源）能进能出，且是合并页"
    open_unified_page "$L_FAVOURITE" "收藏"
    has_source_chips || die "收藏页顶部有源筛选 chip" "没看到筛选 chip，可能点到了该源自己的收藏页"
    pass "进入全局收藏页，源筛选 chip 在"
    back
    sleep 1
    open_drawer || die "退出收藏页后能回列表" "返回后抽屉打不开，疑似卡在收藏页"
    close_drawer_if_open
    pass "收藏页可进可出"
}

step10_reinstall_keeps_data() {
    begin 10 "覆盖安装后数据还在"
    local apk="${APK:-}"
    if [[ -z "$apk" ]]; then
        skip "没传 --apk，跳过覆盖安装（手工验：adb install -r 后看历史/收藏是否还在）"
        return 0
    fi
    # run-as 只有 debuggable 包能用；release 包这一步没法读库，直接跳过并说明，
    # 别报成「覆盖安装把数据弄丢了」。
    if [[ "$PKG" != *.debug ]]; then
        skip "release 包不支持 run-as，覆盖安装校验请在 debug 包上跑（正式包靠手工：装完看历史还在不在）"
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
    [[ "$after" -ge $((before > 0 ? before * 8 / 10 : 0)) ]] ||
        die "覆盖安装后数据库大小不缩水（before=${before}）" "after=${after}，数据疑似被清"

    adbdev shell am start -W -n "$PKG/$ACTIVITY" >/dev/null 2>&1
    sleep 2
    ensure_content_page >/dev/null 2>&1 || true
    pass "覆盖安装成功，eh.db 保留（${before} → ${after} 字节）"
}

# ---------- 主流程 ----------

STEPS=(step1_cold_start step2_drawer_settings_back step3_settings_update_back step4_settings_about_back
    step5_switch_site step6_detail_and_back step7_unified_downloads step8_unified_history
    step9_unified_favorites step10_reinstall_keeps_data)

step_name() { declare -f "$1" | sed -n 's/^ *begin [0-9]* "\([^"]*\)".*/\1/p' | head -1; }
step_num() { declare -f "$1" | sed -n 's/^ *begin \([0-9]*\) .*/\1/p' | head -1; }

if (( LIST )); then
    echo "共 ${#STEPS[@]} 步："
    for s in "${STEPS[@]}"; do printf '  %-30s %s\n' "$s" "$(step_name "$s")"; done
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
        num=$(step_num "$s")
        case "$ONLY" in
            "S0$num"|"s0$num"|"step$num"|"$num") ;;
            "S$num"|"s$num") (( num >= 10 )) && : || continue ;;
            *) continue ;;
        esac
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
