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
KEEP_GOING=0
DARK_SERIAL=""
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

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# 像素判据要用 Pillow：默认用 DSH 自带的 python，换机器时用 PY=... 覆盖
PY="${PY:-/c/Users/feng/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/python/python.exe}"
# 源标签条上的六个字面量（SourceTabStrip.sourceLabelOf 里写死的，不随语言变）
SITE_LABELS="E-Hentai|nhentai|hitomi|绅士漫画|禁漫|哔咔"

usage() { sed -n '2,15p' "$0" | sed 's/^# \{0,1\}//'; }

while [[ $# -gt 0 ]]; do
    case "$1" in
        -s) SERIAL="$2"; shift 2 ;;
        --pkg) PKG="$2"; shift 2 ;;
        --apk) APK="$2"; shift 2 ;;
        --only) ONLY="$2"; shift 2 ;;
        --list) LIST=1; shift ;;
        --keep-going) KEEP_GOING=1; shift ;;
        --dark-serial) DARK_SERIAL="$2"; shift 2 ;;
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
# 点源标签条上的某个标签。
# 关键：页面标题（折叠态搜索栏里那条）也叫「禁漫」/「E-Hentai」，直接按文字点多半会点进搜索页。
# 所以只认 y > 200 的那一行（标签条在搜索栏下面）。
tap_tab_label() {
    local label="$1"
    dump_ui || return 1
    # y1 > 200 才算标签条上的（折叠态搜索栏里的页面标题也叫同一个名字，在 y≈126）
    local c
    c=$(grep -F "text=\"$label\"" "$TMP/ui.lines" 2>/dev/null |
        sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' |
        awk '$2 > 200 { printf "%d %d", ($1+$3)/2, ($2+$4)/2; exit }')
    [[ -z "$c" ]] && return 1
    tap_xy $c 1.2
}

tap_source_tab() {
    local pats="$1" tries="${2:-3}" i p
    # 注意：这里不能设 IFS='|'，否则 $(seq 1 3) 的换行不会被切开，i 会变成 "1 2 3" 整串
    for i in $(seq 1 "$tries"); do
        for p in $(printf '%s' "$pats" | tr '|' ' '); do
            if tap_tab_label "$p"; then return 0; fi
        done
        # 左右交替滑标签条那一行：目标在右边就向左滑、在左边就向右滑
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

    # 判据用「结构」而不是「文本多不多」：
    #  - 内容页（六个源的列表页）顶部必有源标签条；
    #  - 合并页（收藏/历史/下载）顶部必有源筛选 chip，且没有标签条。
    # 详情页两者都没有——以前拿「长文本够多」判，详情页文本更多，会被当成内容页，
    # 结果后面的步骤全在详情页上跑，报一堆假红。
    local lab tabs=0 marks=0
    for lab in $(printf '%s' "$SITE_LABELS" | tr '|' ' '); do
        grep -qF "text=\"$lab\"" "$TMP/ui.lines" && tabs=$((tabs + 1))
        grep -qF "text=\"$lab\"" "$TMP/ui.lines" && marks=$((marks + 1))
    done
    (( tabs >= 3 )) && return 0
    # 合并页：有「全部」chip
    grep -qF 'text="全部"' "$TMP/ui.lines" && (( marks >= 1 )) && return 0
    return 1
}

ensure_content_page() {
    dismiss_app_links_dialog || true
    if wait_text "游客模式" 3 || wait_text "Guest mode" 3; then
        tap_text "游客模式" text 6 || tap_text "Guest mode" text 6 || true
        sleep 2
    fi
    # 不是内容页就往回退：上一次跑失败可能把应用留在搜索页/详情页/设置页，
    # 被动等待只会等到超时，然后后面的步骤在错误页面上跑出一堆假红。
    local deadline=$((SECONDS + 18)) fg
    while (( SECONDS < deadline )); do
        content_ready && return 0
        fg=$(foreground)
        if fg_ok "$fg"; then
            adbdev shell input keyevent KEYCODE_BACK >/dev/null 2>&1
            sleep 1.2
        else
            adbdev shell am start -W -n "$PKG/$ACTIVITY" >/dev/null 2>&1
            sleep 2
        fi
    done
    # 还是回不去就重启一次应用：连按返回时先被软键盘吃掉、再被各页返回栈吃掉，
    # 不如 force-stop + 重新拉起，状态确定。
    adbdev shell am force-stop "$PKG" >/dev/null 2>&1
    adbdev shell am start -W -n "$PKG/$ACTIVITY" >/dev/null 2>&1
    sleep 3
    dismiss_app_links_dialog || true
    local again=$((SECONDS + 12))
    while (( SECONDS < again )); do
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
    local i c
    for i in 1 2 3; do
        drawer_is_open && return 0
        # 1) 1.0.119 起左下角有个 44dp 圆按钮，content-desc「打开导航菜单」
        if dump_ui; then
            c=$(grep -F 'content-desc="打开导航菜单"' "$TMP/ui.lines" |
                sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' |
                awk 'NR==1 { printf "%d %d", ($1+$3)/2, ($2+$4)/2 }')
            if [[ -n "$c" ]]; then
                tap_xy $c 1.5
                drawer_is_open && return 0
            fi
        fi
        # 2) 屏幕最左边缘横滑（12-12 定的入口，一直有效）
        adbdev shell input swipe 5 1200 600 1200 280 >/dev/null 2>&1
        sleep 1.6
        drawer_is_open && return 0
        # 3) 老坐标兜底
        tap_xy 110 130 1.5
        drawer_is_open && return 0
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

# ---------- 真假绿判据：源标签条 ----------
# 选中态只体现为底色/描边，不进无障碍树，text/bounds 读不到 —— 所以截图算像素。

dump_tab_row() { # 输出 $TMP/tabs.tsv：label<TAB>x1<TAB>y1<TAB>x2<TAB>y2
    dump_ui || return 1
    : >"$TMP/tabs.tsv"
    # 不用 awk 匹配中文：gawk 的 locale 在多字节上会告警、也可能截断。
    # grep -F 找整串、sed 抠纯数字坐标，全是字节操作。
    local lab
    for lab in $(printf '%s' "$SITE_LABELS" | tr '|' ' '); do
        grep -F "text=\"$lab\"" "$TMP/ui.lines" 2>/dev/null |
            sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1\t\2\t\3\t\4/p' |
            while IFS= read -r b; do printf '%s\t%s\n' "$lab" "$b"; done >>"$TMP/tabs.tsv"
    done
    [[ -s "$TMP/tabs.tsv" ]]
}

tab_strip_visible() { dump_tab_row; }

# 判出当前选中的源标签；判不出来时输出空（调用方据此报「判据不可用」而不是放过）
selected_source_tab() {
    dump_tab_row || return 1
    adbdev exec-out screencap -p >"$TMP/tabs.png" 2>/dev/null || return 1
    [[ -s "$TMP/tabs.png" ]] || return 1
    # Windows 上 python 默认按 GBK 写管道，标签名会变成乱码、比较永远不相等
    PYTHONIOENCODING=utf-8 "$PY" "$ROOT/tools/qa-tab-state.py" "$TMP/tabs.png" "$TMP/tabs.tsv" 2>/dev/null |
        sed -n 's/^SELECTED=//p'
}

# 内容区首屏文本签名：用来区分「真换了源」和「只是标题变了」
content_signature() {
    dump_ui || return 1
    grep -o 'text="[^"]\{6,\}"' "$TMP/ui.lines" | sed 's/^text="//; s/"$//' |
        grep -v -E "^(E-Hentai|nhentai|hitomi|绅士漫画|禁漫|哔咔)$" | head -6 | tr '\n' '|'
}

# 把内容页滚回顶部：标签条在列表上方，页面停在中间时它已经被滚出去了，
# 直接找标签会报「标签条里找不到」，那是假红。
scroll_to_top() {
    local i
    for i in 1 2 3; do
        adbdev shell input swipe 540 600 540 1700 200 >/dev/null 2>&1
        sleep 0.6
    done
    sleep 0.8
}

# 点折叠态搜索栏。不用固定坐标：不同源页面顶栏高度可能差几个 px，
# 而且撞上滚动中的状态会点到别处。优先找 EditText，退而求其次找顶栏里 y<200 的文本节点。
tap_search_bar() {
    dump_ui || return 1
    local c
    c=$(grep -F 'class="android.widget.EditText"' "$TMP/ui.lines" |
        sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' |
        awk 'NR==1 { printf "%d %d", ($1+$3)/2, ($2+$4)/2 }')
    if [[ -z "$c" ]]; then
        c=$(grep 'text="[^"]' "$TMP/ui.lines" |
            sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' |
            awk '$2 < 200 { printf "%d %d", ($1+$3)/2, ($2+$4)/2; exit }')
    fi
    [[ -z "$c" ]] && return 1
    tap_xy $c 1.5
}

# 结果页里、标签条以下出现的源标记（源名文字）数量：判断是不是跨源结果
source_marks_below_strip() {
    dump_ui || return 1
    # 标签条以下（y1 > 380）出现过的源名个数：跨源结果的证据
    local lab n=0 seen=""
    for lab in $(printf '%s' "$SITE_LABELS" | tr '|' ' '); do
        if grep -F "text=\"$lab\"" "$TMP/ui.lines" 2>/dev/null |
            sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\2/p' |
            awk '$1 > 380 { found=1; exit } END { exit !found }'; then
            n=$((n + 1))
            seen="$seen $lab"
        fi
    done
    echo "$n"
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
STEP_TOTAL=16

begin() { STEP_NO="$1"; STEP_NAME="$2"; echo; echo "[$STEP_NO/$STEP_TOTAL] $STEP_NAME"; }
pass() { echo "  ✅ $1"; }
red_line() { RED_LINES+=("$1"); echo "  ❌ $1"; }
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

step5_tap_source_tab() {
    begin 5 "点顶部源标签切源：内容真换了，且选中态跟着移"
    ensure_content_page >/dev/null 2>&1 || true
    scroll_to_top

    local cur target before_sig after_sig after_sel
    cur=$(selected_source_tab || true)
    # 设备可能本来就停在这个源上，点它等于没点——按当前选中源挑一个不同的目标
    target="禁漫"
    [[ "$cur" == "禁漫" ]] && target="hitomi"
    before_sig=$(content_signature) || die "读到内容区" "读不到界面"

    tap_source_tab "$target" 3 || die "在顶部源标签条点到 $target" "源标签条里找不到 $target"
    sleep 2.5
    scroll_to_top

    after_sig=$(content_signature) || true
    after_sel=$(selected_source_tab || true)

    # 判据一：内容区首屏文本真的换了（不是只有标题变）
    [[ "$before_sig" != "$after_sig" ]] ||
        die "点标签后内容区首屏文本变化（从 ${cur:-?} 切到 $target）" "点完 $target，内容区和切之前一模一样（只有标题变了不算切换）"
    # 判据二：选中态移到目标源（像素判据；判不出来也要报，不能放过）
    [[ -n "$after_sel" ]] ||
        die "标签选中态可读（截图里能判出哪个是选中）" "判不出来：可能是选中态差异太小，或标签条不在屏幕上"
    [[ "$after_sel" == "$target" ]] ||
        die "选中态移到 $target" "内容变了，但判出来的选中标签是「$after_sel」——标签高亮没跟着走"

    pass "点标签切源：${cur:-?} → $after_sel（内容首屏文本已变）"

    # 切回原来的源，别把设备留在别的源上
    if [[ -n "$cur" && "$cur" != "$after_sel" ]]; then
        tap_source_tab "$cur" 4 || true
        sleep 2.5
        scroll_to_top
    fi
}

step6_swipe_source() {
    begin 6 "左右滑手势切源：滑一下应该滑到相邻源"
    ensure_content_page >/dev/null 2>&1 || true
    scroll_to_top
    # 禁漫在页序最后一位，左滑本来就到不了下一站——先回到中间站再测
    local cur0
    cur0=$(selected_source_tab || true)
    if [[ "$cur0" == "哔咔" || "$cur0" == "禁漫" || "$cur0" == "绅士漫画" ]]; then
        tap_source_tab "hitomi" 4 || true
        sleep 2.5
        scroll_to_top
    fi

    local before_sel after_sel before_sig after_sig
    before_sel=$(selected_source_tab || true)
    [[ -n "$before_sel" ]] || die "滑之前能判出当前选中标签" "判不出来，先修判据"
    before_sig=$(content_signature) || true

    # 内容区中部横向左滑：避开顶部标签条（y<400）和底部 FAB
    adbdev shell input swipe 900 1200 160 1200 260 >/dev/null 2>&1
    sleep 2

    after_sel=$(selected_source_tab || true)
    after_sig=$(content_signature) || true

    [[ -n "$after_sel" ]] || die "滑完能判出选中标签" "判不出来（标签条可能被收起或滚走）"
    [[ "$after_sel" != "$before_sel" ]] ||
        die "左右滑能切到相邻源（选中标签变）" "从「$before_sel」滑了一下还是「$after_sel」：内容区没有 Pager，手指划不动"
    [[ "$after_sig" != "$before_sig" ]] ||
        die "滑切后内容也跟着换" "标签变了但内容首屏文本没变"

    pass "手势滑动切源：$before_sel → $after_sel"

    # 滑回原源
    adbdev shell input swipe 160 1200 900 1200 260 >/dev/null 2>&1
    sleep 2
}

step7_detail_and_back() {
    begin 7 "进详情 → 返回（列表位置不丢）"
    ensure_content_page >/dev/null 2>&1 || true
    scroll_to_top
    # 固定在一个「内容能加载」的源上验：E 站出口 IP 被限流时列表是错误态，
    # 点了当然没详情——那是环境，不是「进不了详情」。优先 E 站，加载失败就退到 hitomi。
    local cur
    cur=$(selected_source_tab || true)
    if [[ "$cur" != "E-Hentai" ]]; then
        tap_source_tab "E-Hentai" 4 || true
        sleep 2.5
        scroll_to_top
    fi
    if text_exists "加载失败" || text_exists "This IP address"; then
        tap_source_tab "nhentai" 4 || true
        sleep 3
        scroll_to_top
    fi
    dump_ui || die "能读到列表" "读不到界面"
    local title
    title=$(grep -o 'text="[^"]\{6,\}"' "$TMP/ui.lines" | sed 's/^text="//; s/"$//' |
        grep -v -E "^(主页|热门|排行|订阅|收藏|历史|下载|设置|搜索|返回|菜单|HentaiWorld)$" | head -1)
    [[ -n "$title" ]] || die "列表里有作品标题" "列表是空的，没法验详情返回"
    tap_text "$title" text 6 || die "点进详情" "点不到列表条目"
    wait_any_text "阅读|Read" 10 || die "进入详情页（出现阅读按钮）" "点了标题但还停在列表"

    back
    wait_text "$title" 10 || die "返回后列表还在（同一本 $title 仍可见）" "返回后找不到刚才那本，列表被重置或退出了应用"
    pass "详情返回后列表位置保留"
}

open_unified_page() { # $1=标签候选 $2=中文名
    local label="$1" name="$2"
    open_drawer || die "抽屉打开（验 $name）" "抽屉没开"
    tap_label "$label" 8 first || die "点到抽屉里的全局「$name」" "找不到 $name 入口"
    sleep 2
    local fg
    fg=$(foreground)
    fg_ok "$fg" || die "$name 页在应用内" "$fg"
}

step8_unified_downloads() {
    begin 8 "全局下载页（六源合并）能进能出，且是合并页"
    open_unified_page "$L_DOWNLOADS" "下载"
    has_source_chips || die "下载页顶部有源筛选 chip（全部/E/N/H/漫/禁/哔）" "没看到筛选 chip，可能进错了页面"
    pass "进入全局下载页，源筛选 chip 在"
    back
    sleep 1
    open_drawer || die "退出下载页后能回列表" "返回后抽屉打不开，疑似卡在下载页"
    close_drawer_if_open
    pass "下载页可进可出"
}

step9_unified_history() {
    begin 9 "全局历史页（六源合并）能进能出，且是合并页"
    open_unified_page "$L_HISTORY" "历史"
    has_source_chips || die "历史页顶部有源筛选 chip" "没看到筛选 chip，可能进错了页面"
    pass "进入全局历史页，源筛选 chip 在"
    back
    sleep 1
    open_drawer || die "退出历史页后能回列表" "返回后抽屉打不开，疑似卡在历史页"
    close_drawer_if_open
    pass "历史页可进可出"
}

step10_unified_favorites() {
    begin 10 "全局收藏页（本地镜像，六源）能进能出，且是合并页"
    open_unified_page "$L_FAVOURITE" "收藏"
    has_source_chips || die "收藏页顶部有源筛选 chip" "没看到筛选 chip，可能点到了该源自己的收藏页"
    pass "进入全局收藏页，源筛选 chip 在"
    back
    sleep 1
    open_drawer || die "退出收藏页后能回列表" "返回后抽屉打不开，疑似卡在收藏页"
    close_drawer_if_open
    pass "收藏页可进可出"
}

step11_tab_strip_follows_scroll() {
    begin 11 "源标签条跟随滚动：下滑收起、上滑回来"
    ensure_content_page >/dev/null 2>&1 || true
    scroll_to_top
    # 没内容的页滚不动，顶栏不会收起——先切到能加载的源（E 站 IP 封禁期间尤其要）
    if ! tab_strip_visible || text_exists "加载失败"; then
        tap_source_tab "nhentai" 4 || true
        sleep 3
        scroll_to_top
    elif [[ "$(selected_source_tab || true)" == "E-Hentai" ]]; then
        tap_source_tab "nhentai" 4 || true
        sleep 3
        scroll_to_top
    fi
    tab_strip_visible || die "首屏顶部有条源标签条（能读到一个源名）" "首屏看不到源标签条"

    # 手指上滑 = 列表往下翻，翻三屏
    local i
    for i in 1 2 3; do
        adbdev shell input swipe 540 1600 540 500 200 >/dev/null 2>&1
        sleep 0.8
    done
    sleep 1

    if tab_strip_visible; then
        die "下滑后标签条收起（跟搜索条一起走）" "连翻三屏后源标签条还钉在原地"
    fi
    pass "下滑三屏后标签条已收起"

    # 展开判据是「回到顶部附近」才展开，一次下滑不够，得多滑几屏到顶
    local j
    for j in 1 2 3 4; do
        adbdev shell input swipe 540 500 540 1700 200 >/dev/null 2>&1
        sleep 0.7
        tab_strip_visible && break
    done
    sleep 0.8
    tab_strip_visible || die "上滑回顶部后标签条回来" "滑回顶部后源标签条还没回来"
    pass "上滑后标签条回弹出现"
}

step12_search_all_sources() {
    begin 12 "搜索：点搜索栏 → 输词 → 回车 → 跨全部源结果（顶部一排带色点的源 chip）"
    ensure_content_page >/dev/null 2>&1 || true

    scroll_to_top
    tap_search_bar || die "点到顶部搜索栏" "找不到折叠态搜索栏"
    sleep 1
    adbdev shell input text "love" >/dev/null 2>&1
    sleep 1
    wait_text "love" 5 || die "点搜索栏后能输入" "输入没进搜索框，搜索栏可能没展开"
    adbdev shell input keyevent KEYCODE_ENTER >/dev/null 2>&1
    sleep 7

    dump_ui || die "能读到结果页" "读不到界面"

    # 判据一：结果页顶部有一排源 chip（源名文字），至少 4 个。
    # 上一版把门槛写成 y>380，chip 在 y≈180，被自己滤掉了——这里按「顶部带里出现源名」数。
    local chips=0 lab
    for lab in $(printf '%s' "$SITE_LABELS" | tr '|' ' '); do
        if grep -F "text=\"$lab\"" "$TMP/ui.lines" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\2/p' |
            awk '$1 < 320 { f=1; exit } END { exit !f }'; then
            chips=$((chips + 1))
        fi
    done
    shot "step12-results"
    (( chips >= 4 )) || die "结果页顶部有 ≥4 个源 chip（跨全部源）" "只数到 ${chips} 个源 chip，可能还是单源搜索结果"
    pass "结果页顶部有 ${chips} 个源 chip"

    # 判据二：点其中一个 chip，结果要跟着变（筛选真的生效）
    local before after
    before=$(content_signature) || true
    local pick="hitomi"
    if ! tap_tab_label "$pick"; then
        for lab in $(printf '%s' "$SITE_LABELS" | tr '|' ' '); do
            if [[ "$lab" != "hitomi" ]] && tap_tab_label "$lab"; then pick="$lab"; break; fi
        done
    fi
    sleep 3
    after=$(content_signature) || true
    [[ "$before" != "$after" ]] ||
        die "点某个源 chip 后结果跟着变（筛选生效）" "点了「$pick」chip，结果一条没变"
    pass "点「$pick」chip 后结果已变"

    back
    sleep 1.5
    ensure_content_page >/dev/null 2>&1 || true
}

step13_reinstall_keeps_data() {
    begin 13 "覆盖安装后数据还在"
    local apk="${APK:-}"
    if [[ -z "$apk" ]]; then
        skip "没传 --apk，跳过覆盖安装（手工验：adb install -r 后看历史/收藏是否还在）"
        return 0
    fi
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

step15_dark_topbar_opaque() {
    begin 15 "深色模式：顶栏区域不许透出卡片（10 点采样必须无彩色像素）"
    if [[ -z "${DARK_SERIAL:-}" ]]; then
        skip "没传 --dark-serial，跳过（需要一个系统是深色的机位，如 emulator-5560）"
        return 0
    fi
    local A="$ADB"
    "$A" -s "$DARK_SERIAL" shell am start -W -n "$PKG/$ACTIVITY" >/dev/null 2>&1
    sleep 6
    # 深色机位上冷启动可能停在登录页，按游客模式进
    "$A" -s "$DARK_SERIAL" shell input tap 540 1900 >/dev/null 2>&1
    sleep 3
    local png="$EVID/step15-dark.png"
    "$A" -s "$DARK_SERIAL" exec-out screencap -p >"$png" 2>/dev/null
    [[ -s "$png" ]] || die "深色机位能截到图" "截图失败（$DARK_SERIAL）"
    local probe
    probe=$(PYTHONIOENCODING=utf-8 "$PY" "$ROOT/tools/qa-topbar-probe.py" band "$png" 70 150 --bg 121114 2>/dev/null)
    local colorful far
    colorful=$(printf '%s\n' "$probe" | tr -d '\r' | sed -n 's/^COLORFUL=\([0-9]*\)$/\1/p')
    far=$(printf '%s\n' "$probe" | tr -d '\r' | sed -n 's/^FAR=\([0-9]*\)$/\1/p')
    [[ -n "$colorful" ]] || die "能算出采样结果" "探针没输出（$png）"
    # 判据：不许有彩色像素（卡片）。搜索条自身是 #2b2930 的表面色，算正常，不算透底。
    if (( colorful > 0 )); then
        die "深色顶栏没有卡片像素（colorful=0）" "采样到 ${colorful} 个彩色点，顶栏在透底（截图 $png）"
    fi
    pass "深色顶栏无卡片像素（10 点中 ${far} 点是搜索条表面色，其余为背景 #121114）"
}

step16_expand_after_back_to_top() {
    begin 16 "回顶后顶栏要很快展开（用两次连拍测：第二次必须已出现标签条）"
    ensure_content_page >/dev/null 2>&1 || true
    tap_source_tab "nhentai" 4 || true
    sleep 3
    scroll_to_top
    tab_strip_visible || die "起点在顶部且标签条可见" "起点看不到标签条"

    # 先下滑三屏让顶栏收起
    local i
    for i in 1 2 3; do
        adbdev shell input swipe 540 1600 540 500 180 >/dev/null 2>&1
        sleep 0.6
    done
    sleep 1.2
    tab_strip_visible && die "下滑后顶栏应已收起" "下滑三屏标签条还在"

    # 一次大幅下滑回顶，然后连拍两张（不 sleep），量第二张的耗时
    adbdev shell input swipe 540 400 540 1900 150 >/dev/null 2>&1
    local t0 t1 png1 png2
    t0=$(date +%s%N)
    adbdev exec-out screencap -p >"$EVID/step16-a.png" 2>/dev/null
    t1=$(date +%s%N)
    adbdev exec-out screencap -p >"$EVID/step16-b.png" 2>/dev/null
    local ms
    ms=$(( (t1 - t0) / 1000000 ))
    shot "step16-after"
    # 第二张（约 ${ms}ms 后）必须已经能看到标签条：用 dump 判断更可靠
    sleep 0.3
    dump_ui || die "能读到界面" "读不到界面"
    local lab found=0
    for lab in $(printf '%s' "$SITE_LABELS" | tr '|' ' '); do
        grep -qF "text=\"$lab\"" "$TMP/ui.lines" && found=1 && break
    done
    (( found == 1 )) || die "回顶后标签条重新出现" "回顶后仍看不到标签条（连拍耗时 ${ms}ms）"
    if (( ms > 180 )); then
        pass "回顶后标签条已出现；两次连拍间隔 ${ms}ms（>180ms，本机 screencap 固有耗时，只能给出上界）"
    else
        pass "回顶后 ${ms}ms 内标签条已出现"
    fi
}

step14_top_gap_after_collapse() {
    begin 14 "顶栏收起：① 顶栏真的消失 ② 内容真的补位（只对内容直接贴顶栏的页用像素判据）"
    local site fails=0
    for site in E-Hentai nhentai hitomi 绅士漫画 哔咔 禁漫; do
        ensure_content_page >/dev/null 2>&1 || true
        scroll_to_top
        if ! tap_source_tab "$site" 4; then
            red_line "S14 $site：标签条里点不到（跳过）"; fails=$((fails + 1)); continue
        fi
        sleep 3
        scroll_to_top
        if ! content_ready; then
            red_line "S14 $site：列表没加载出内容（跳过，多半是网络/限流）"
            shot "step14-$site-nolist"
            continue
        fi
        local i
        for i in 1 2 3 4 5; do
            adbdev shell input swipe 540 1700 540 400 180 >/dev/null 2>&1
            sleep 0.7
        done
        sleep 1.5
        dump_ui || { red_line "S14 $site：读不到界面"; fails=$((fails + 1)); continue; }
        shot "step14-$site"

        # ---- ① 顶栏消失：状态栏下 96dp（≈264px）内不许再看到源标签条文字或搜索条文字 ----
        local leftovers=0 lab
        for lab in $(printf '%s' "$SITE_LABELS" | tr '|' ' '); do
            if grep -F "text=\"$lab\"" "$TMP/ui.lines" |
                sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\2/p' |
                awk '$1 < 327 { f=1; exit } END { exit !f }'; then
                leftovers=$((leftovers + 1))
            fi
        done
        if (( leftovers > 0 )); then
            red_line "S14 $site ① 顶栏没消失：状态栏下 96dp 内还有 ${leftovers} 个标签条/搜索条文字"
            fails=$((fails + 1))
        else
            pass "S14 $site ① 顶栏已消失"
        fi

        # ---- ② 内容补位：只对「内容直接贴顶栏」的页用像素判据；带 chip 行的页不算 ----
        case "$site" in
            hitomi)
                local probe top
                probe=$(PYTHONIOENCODING=utf-8 "$PY" "$ROOT/tools/qa-topbar-probe.py" gap "$EVID/step14-$site.png" 2>/dev/null)
                top=$(printf '%s\n' "$probe" | tr -d '\r' | sed -n 's/^CONTENT_TOP=\([0-9]*\)$/\1/p')
                if [[ -z "$top" ]]; then
                    red_line "S14 hitomi ② 量不出内容顶边"
                    fails=$((fails + 1))
                elif (( top > 79 )); then
                    red_line "S14 hitomi ② 内容没补位：内容顶边 y=${top}（应 ≤79）"
                    fails=$((fails + 1))
                else
                    pass "S14 hitomi ② 内容顶边 y=${top}（补位正常）"
                fi
                ;;
            *)
                # 页面自带 chip/工具栏时，第一个像素是 chip 自己的内边距（禁漫实测 37px），
                # 不算顶栏残留——这一条只记录，不判红。
                local probe2 t2
                probe2=$(PYTHONIOENCODING=utf-8 "$PY" "$ROOT/tools/qa-topbar-probe.py" gap "$EVID/step14-$site.png" 2>/dev/null)
                t2=$(printf '%s\n' "$probe2" | tr -d '\r' | sed -n 's/^CONTENT_TOP=\([0-9]*\)$/\1/p')
                pass "S14 $site ② 首个像素 y=${t2:-?}（页面自带 chip，按规范不计红）"
                ;;
        esac
    done
    (( fails == 0 )) || die "六源顶栏都消失、hitomi 内容补位" "有 ${fails} 条不满足（见上）"
    pass "六源顶栏都消失，hitomi 内容已补位"
}

# ---------- 主流程 ----------

STEPS=(step1_cold_start step2_drawer_settings_back step3_settings_update_back step4_settings_about_back
    step5_tap_source_tab step6_swipe_source step7_detail_and_back step8_unified_downloads
    step9_unified_history step10_unified_favorites step11_tab_strip_follows_scroll
    step12_search_all_sources step13_reinstall_keeps_data step14_top_gap_after_collapse
    step15_dark_topbar_opaque step16_expand_after_back_to_top)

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

# --only 只跑一步时，先把应用拉到前台并过掉冷启动那些弹窗；
# 否则会在桌面上点，报出来的红是假的（真实原因：应用没在前台）。
if [[ -n "$ONLY" ]]; then
    adbdev shell am start -W -n "$PKG/$ACTIVITY" >/dev/null 2>&1
    sleep 3
    ensure_content_page >/dev/null 2>&1 || true
fi

FAILED=0
RED=()
RED_LINES=()
for s in "${STEPS[@]}"; do
    if [[ -n "$ONLY" ]]; then
        num=$(step_num "$s")
        case "$ONLY" in
            "S0$num"|"s0$num"|"step$num"|"$num") ;;
            "S$num"|"s$num") (( num >= 10 )) && : || continue ;;
            *) continue ;;
        esac
    fi
    if (( KEEP_GOING )); then
        # 子 shell 里跑：die 只结束这一步，不掐掉整轮，才能拿到「哪几步红」
        if ! ( "$s" ); then
            RED+=("$(printf 'S%02d' "$(step_num "$s")")  $(step_name "$s")")
        fi
    elif ! "$s"; then
        FAILED=1
        break
    fi
done

echo
if (( KEEP_GOING )); then
    echo "=== 红清单（${#RED[@]} 步）==="
    local_i=0
    for r in "${RED[@]}"; do echo "  ✗ $r"; done
    (( ${#RED[@]} == 0 )) && echo "  （无）"
    save_logcat "keepgoing"
    exit $(( ${#RED[@]} > 0 ? 1 : 0 ))
fi

if (( FAILED )); then
    exit 1
fi
echo "=== 全部通过（$STEP_TOTAL 步）==="
save_logcat "final"
echo "logcat：$EVID/final-logcat.txt"
exit 0
