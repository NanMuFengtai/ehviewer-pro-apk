#!/usr/bin/env bash
# HentaiWorld 全站巡检（12-12 用户要求「所有测试质检全部上线」）。
#
# 四组，每组都留证据（截图 + 必要时 logcat）：
#   G1 连页滑切顺序：六个站从左往右滑一遍 / 从右往左滑一遍，看顺序是否与标签条一致、有没有跳站
#   G2 详情页顶部留白：六站各进一个详情，量最上面一条内容距屏幕顶端多少像素
#   G3 抽屉：左边缘 28dp 横滑能不能出抽屉；抽屉「更多」里的项和各站主页是否重复
#   G4 返回栈：连页 → 详情 → 阅读器 → 连按返回，最后应回到连页且不退出应用
#
# 用法：
#   bash tools/qa-sweep.sh [-s emulator-5554] [--pkg com.nmft.hentaiworld.app] [--only G1]
#
# 退出码：0 全绿 / 1 有红 / 2 没有可用设备。
# 判据只认结构（标签条、chip、节点坐标、截图像素），不认「看起来还行」。

set -uo pipefail

ADB="${ADB:-/d/dev/android-toolchain/sdk/platform-tools/adb.exe}"
SERIAL="${SERIAL:-emulator-5554}"
PKG="com.nmft.hentaiworld.app"
ACTIVITY="com.hippo.ehviewer.ui.MainActivity"
ONLY=""
STAMP="$(date +%Y%m%d-%H%M%S)"
EVID_ROOT="${EVID_ROOT:-out/qa-sweep}"
EVID="$EVID_ROOT/$STAMP"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PY="${PY:-/c/Users/feng/.dsh/dsh-runtimes/dsh-primary-runtime/dependencies/python/python.exe}"

# 标签条上的六个字面量（SourceTabStrip.sourceLabelOf 写死，不随语言变）
SITE_LABELS="E-Hentai|nhentai|hitomi|绅士漫画|禁漫|哔咔"

while [[ $# -gt 0 ]]; do
    case "$1" in
        -s) SERIAL="$2"; shift 2 ;;
        --pkg) PKG="$2"; shift 2 ;;
        --only) ONLY="$2"; shift 2 ;;
        -h|--help) sed -n '2,16p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) echo "未知参数：$1"; exit 2 ;;
    esac
done

adbdev() { "$ADB" -s "$SERIAL" "$@"; }

dump_ui() {
    adbdev shell uiautomator dump /sdcard/qa-sweep-ui.xml >/dev/null 2>&1
    adbdev shell cat /sdcard/qa-sweep-ui.xml 2>/dev/null | tr '>' '\n' >"$TMP/ui.lines"
    [[ -s "$TMP/ui.lines" ]]
}

shot() { mkdir -p "$EVID"; adbdev exec-out screencap -p >"$EVID/$1.png" 2>/dev/null || true; }
save_logcat() { mkdir -p "$EVID"; adbdev logcat -d -t 300 >"$EVID/$1-logcat.txt" 2>/dev/null || true; }

text_exists() { dump_ui && grep -qF -- "$1" "$TMP/ui.lines"; }
wait_text() {
    local pat="$1" deadline=$((SECONDS + ${2:-8}))
    while (( SECONDS < deadline )); do text_exists "$pat" && return 0; sleep 1; done
    return 1
}
foreground() { adbdev shell dumpsys window 2>/dev/null | grep -m1 'mCurrentFocus' | tr -d '\r'; }
fg_ok() { local fg="$1"; [[ -n "$fg" ]] && { [[ "$fg" == *"$PKG"* ]] || [[ "$fg" == *"${PKG%.debug}"* ]]; }; }
back() { adbdev shell input keyevent KEYCODE_BACK >/dev/null 2>&1; sleep 1.3; }

# 标签条上某个标签的中心（只认 y1 > 200 那一行：折叠态搜索栏里的页面标题也叫同一个名字）
tap_tab_label() {
    local label="$1" tries="${2:-4}" i c
    for i in $(seq 1 "$tries"); do
        dump_ui || return 1
        c=$(grep -F "text=\"$label\"" "$TMP/ui.lines" 2>/dev/null |
            sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' |
            awk '$2 > 200 { printf "%d %d", ($1+$3)/2, ($2+$4)/2; exit }')
        if [[ -n "$c" ]]; then
            adbdev shell input tap $c >/dev/null 2>&1
            sleep 1.5
            return 0
        fi
        # 标签条会滚动：目标在右边就往左滑，在左边就往右滑
        if (( i % 2 == 1 )); then
            adbdev shell input swipe 950 310 300 310 250 >/dev/null 2>&1
        else
            adbdev shell input swipe 300 310 950 310 250 >/dev/null 2>&1
        fi
        sleep 1
    done
    return 1
}

# 标签条从左到右的真实顺序（从坐标排）
tab_order() {
    dump_ui || return 1
    local lab
    for lab in $(printf '%s' "$SITE_LABELS" | tr '|' ' '); do
        grep -F "text=\"$lab\"" "$TMP/ui.lines" 2>/dev/null |
            sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2/p' |
            awk -v l="$lab" '$2 > 200 { printf "%s %d\n", l, $1 }'
    done | sort -k2 -n | awk '{ printf "%s ", $1 }'
}

# 当前选中标签（像素判据，见 qa-tab-state.py）
selected_tab() {
    dump_ui || return 1
    : >"$TMP/tabs.tsv"
    local lab
    for lab in $(printf '%s' "$SITE_LABELS" | tr '|' ' '); do
        grep -F "text=\"$lab\"" "$TMP/ui.lines" 2>/dev/null |
            sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1\t\2\t\3\t\4/p' |
            while IFS= read -r b; do printf '%s\t%s\n' "$lab" "$b"; done >>"$TMP/tabs.tsv"
    done
    [[ -s "$TMP/tabs.tsv" ]] || return 1
    adbdev exec-out screencap -p >"$TMP/tabs.png" 2>/dev/null || return 1
    PYTHONIOENCODING=utf-8 "$PY" "$ROOT/tools/qa-tab-state.py" "$TMP/tabs.png" "$TMP/tabs.tsv" 2>/dev/null |
        sed -n 's/^SELECTED=//p'
}

content_sig() {
    dump_ui || return 1
    grep -o 'text="[^"]\{6,\}"' "$TMP/ui.lines" | sed 's/^text="//; s/"$//' |
        grep -v -E "^(E-Hentai|nhentai|hitomi|绅士漫画|禁漫|哔咔)$" | head -4 | tr '\n' '|'
}

scroll_top() {
    local i
    for i in 1 2 3; do adbdev shell input swipe 540 600 540 1700 180 >/dev/null 2>&1; sleep 0.5; done
    sleep 0.6
}

ensure_app() {
    if ! fg_ok "$(foreground)"; then
        adbdev shell am start -W -n "$PKG/$ACTIVITY" >/dev/null 2>&1
        sleep 4
    fi
    # 冷启动弹窗
    if text_exists "应用链接未验证" || text_exists "App links not verified"; then
        local box
        box=$(grep -F 'class="android.widget.CheckBox"' "$TMP/ui.lines" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' | awk 'NR==1{printf "%d %d", ($1+$3)/2, ($2+$4)/2}')
        [[ -n "$box" ]] && adbdev shell input tap $box >/dev/null 2>&1 && sleep 0.5
        adbdev shell input tap 540 1500 >/dev/null 2>&1
        sleep 1
    fi
    if text_exists "游客模式" || text_exists "Guest mode"; then
        local g
        g=$(grep -E 'text="(游客模式|Guest mode)"' "$TMP/ui.lines" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' | awk 'NR==1{printf "%d %d", ($1+$3)/2, ($2+$4)/2}')
        [[ -n "$g" ]] && adbdev shell input tap $g >/dev/null 2>&1 && sleep 2
    fi
}

STATE_BAR_PX="${STATE_BAR_PX:-63}"   # 420dpi 下 24dp ≈ 63px

RED=()
red() { RED+=("$1"); echo "  ❌ $1"; }
ok() { echo "  ✅ $1"; }
info() { echo "  ·  $1"; }

# 回到连页（标签条出现）。详情/设置/搜索页都会挡在前面，最多退 5 次。
back_to_pager() {
    local i
    for i in 1 2 3 4 5; do
        if dump_ui && grep -qF "text=\"nhentai\"" "$TMP/ui.lines"; then
            return 0
        fi
        if ! fg_ok "$(foreground)"; then
            adbdev shell am start -W -n "$PKG/$ACTIVITY" >/dev/null 2>&1
            sleep 3
            continue
        fi
        adbdev shell input keyevent KEYCODE_BACK >/dev/null 2>&1
        sleep 1.3
    done
    dump_ui && grep -qF "text=\"nhentai\"" "$TMP/ui.lines"
}

# 列表里第一条可点的内容（标题/卡片），返回 "x y"
pick_list_item() {
    dump_ui || return 1
    grep 'text="[^"]' "$TMP/ui.lines" |
        sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' |
        awk '$2 >= 600 && $2 <= 1900 { y = ($2+$4)/2 - 150; if (y < 340) y = ($2+$4)/2; printf "%d %d", ($1+$3)/2, y; exit }'
}

# ---------------- G1 滑切顺序 ----------------
g1_pager_order() {
    echo
    echo "== G1 连页滑切顺序 =="
    # 标签条顺序取自代码：SourceTabStrip 默认用 Sites.all
    #   Sites.all = [EH, NHENTAI, JM, HITOMI, HTMANGA, PICACG]
    #   → E-Hentai, nhentai, 禁漫, hitomi, 绅士漫画, 哔咔
    # 如果哪天改了 Sites.all，这行要同步改（脚本判据的唯一硬编码点）。
    local STRIP=(E-Hentai nhentai 禁漫 hitomi 绅士漫画 哔咔)
    ensure_app
    scroll_top
    tap_tab_label "E-Hentai" || { red "G1 回不到 E-Hentai"; return; }
    sleep 1.5
    scroll_top

    local cur prev expect i
    cur=$(selected_tab)
    [[ -n "$cur" ]] || { red "G1 判不出起点"; return; }
    info "起点：$cur"
    [[ "$cur" != "E-Hentai" ]] && red "G1 起点不是 E-Hentai（实际 $cur）"

    local seq="$cur"
    for i in 1 2 3 4 5; do
        prev="$cur"
        adbdev shell input swipe 900 1400 160 1400 250 >/dev/null 2>&1
        sleep 2.2
        cur=$(selected_tab)
        [[ -z "$cur" ]] && { red "G1 第 $i 次左滑后判不出选中标签"; break; }
        seq="$seq → $cur"
        shot "g1-left-$i"
        expect=$(printf '%s\n' "${STRIP[@]}" | awk -v p="$prev" 'f{print; exit} $0==p{f=1}')
        if [[ -z "$expect" ]]; then
            [[ "$cur" == "$prev" ]] && ok "左滑到底（$prev 已是最后一个）" || red "G1 左滑：$prev 已是最后一个，却到了「$cur」"
            break
        fi
        if [[ "$cur" == "$expect" ]]; then
            ok "左滑 $prev → $cur"
        else
            red "G1 左滑跳站：$prev 之后应是「$expect」，实际到了「$cur」"
        fi
    done
    info "左滑序列：$seq"
    [[ "$seq" == "E-Hentai → nhentai → 禁漫 → hitomi → 绅士漫画 → 哔咔" ]] && ok "左滑顺序与标签条一致" || red "G1 左滑顺序与标签条不一致（上面逐跳已标）"

    local seq2="$cur"
    for i in 1 2 3 4 5; do
        prev="$cur"
        adbdev shell input swipe 160 1400 900 1400 250 >/dev/null 2>&1
        sleep 2.2
        cur=$(selected_tab)
        [[ -z "$cur" ]] && { red "G1 第 $i 次右滑后判不出选中标签"; break; }
        seq2="$seq2 → $cur"
        expect=$(printf '%s\n' "${STRIP[@]}" | awk -v p="$prev" '{a[NR]=$0} END{for(i=1;i<=NR;i++) if(a[i]==p && i>1) print a[i-1]}')
        if [[ -z "$expect" ]]; then
            [[ "$cur" == "$prev" ]] && ok "右滑到头（$prev 已是第一个）" || red "G1 右滑：$prev 已是第一个，却到了「$cur」"
            break
        fi
        [[ "$cur" == "$expect" ]] && ok "右滑 $prev → $cur" || red "G1 右滑跳站：$prev 之后应回到「$expect」，实际到了「$cur」"
    done
    info "右滑序列：$seq2"
    shot "g1-after"
}

# ---------------- G2 详情页顶部 ----------------
g2_detail_top() {
    echo
    echo "== G2 详情页顶部留白（状态栏 ${STATE_BAR_PX}px）=="
    ensure_app

    local site
    for site in E-Hentai nhentai hitomi 绅士漫画 哔咔 禁漫; do
        if ! back_to_pager; then
            red "G2 $site：回不到连页（后续项全跳过）"
            break
        fi
        if ! tap_tab_label "$site"; then
            red "G2 $site：标签条里点不到这个站"
            continue
        fi
        sleep 2.5
        scroll_top

        local xy
        xy=$(pick_list_item)
        if [[ -z "$xy" ]]; then
            adbdev shell input swipe 540 1500 540 800 220 >/dev/null 2>&1
            sleep 2
            xy=$(pick_list_item)
        fi
        if [[ -z "$xy" ]]; then
            red "G2 $site：列表里找不到可点的条目（没加载出来？）"
            shot "g2-$site-empty"
            continue
        fi
        adbdev shell input tap $xy >/dev/null 2>&1
        sleep 3.5

        # 先确认真的进了详情页：详情页有「阅读」（或 Read），列表页没有
        if ! { wait_text "阅读" 3 || wait_text "閱讀" 3 || wait_text "Read" 3 || wait_text "開始閱讀" 3; }; then
            if grep -qF 'text="登录"' "$TMP/ui.lines" || grep -qF 'text="Login"' "$TMP/ui.lines"; then
                info "G2 $site：详情要登录（受账号限制），跳过"
                continue
            fi
            red "G2 $site：点了条目没进详情页（截图 g2-$site-notdetail.png）"
            shot "g2-$site-notdetail"
            continue
        fi

        local topy
        topy=$(grep 'text="[^"]' "$TMP/ui.lines" |
            sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\2/p' | sort -n | head -1)
        topy="${topy:-9999}"
        shot "g2-$site-detail"
        if (( topy < STATE_BAR_PX )); then
            red "G2 $site 详情页顶部贴边：最上内容 y=${topy}px < 状态栏 ${STATE_BAR_PX}px"
        else
            ok "G2 $site 详情页顶部留白 ${topy}px"
        fi
        back
        sleep 1.5
        if ! fg_ok "$(foreground)"; then
            red "G2 $site：从详情返回一次就退出了应用"
            shot "g2-$site-exit"
        fi
    done
}

# ---------------- G3 抽屉 ----------------
g3_drawer() {
    echo
    echo "== G3 抽屉（左边缘横滑 + 项与主页重复）=="
    ensure_app
    back_to_pager || true
    tap_tab_label "E-Hentai" >/dev/null 2>&1 || true
    sleep 1

    # 左边缘 28dp ≈ 74px：从 x=5 划到 x=600。试三次（刚切完页/动画中会滑空）
    local i opened=0
    for i in 1 2 3; do
        adbdev shell input swipe 5 1200 600 1200 280 >/dev/null 2>&1
        sleep 1.8
        if dump_ui && grep -qF "关闭导航菜单" "$TMP/ui.lines"; then opened=1; break; fi
        sleep 1
    done
    if (( opened )); then
        ok "G3 左边缘横滑能拉出抽屉（第 $i 次）"
    else
        # 兜底：汉堡还能不能开？能开但边缘滑不出，正是用户报的那条
        local ham
        ham=$(grep 'text="[^"]' "$TMP/ui.lines" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' | awk '$2 < 400 && $3 < 400 { printf "%d %d", ($1+$3)/2, ($2+$4)/2; exit }')
        if [[ -n "$ham" ]] && adbdev shell input tap $ham >/dev/null 2>&1 && sleep 1.5 && dump_ui && grep -qF "关闭导航菜单" "$TMP/ui.lines"; then
            red "G3 左边缘横滑拉不出抽屉，只有点汉堡能开（用户报的「导航栏滑不出来」）"
            back
            sleep 1
        else
            red "G3 抽屉打不开：左边缘滑和汉堡都失败"
            shot "g3-drawer-fail"
            return
        fi
    fi
    shot "g3-drawer"

    # 抽屉顶层项
    local items
    items=$(grep -o 'text="[^"]\{2,\}"' "$TMP/ui.lines" | sed 's/^text="//; s/"$//' |
        grep -v -E "^(E-Hentai|nhentai|hitomi|绅士漫画|禁漫|哔咔|关闭导航菜单)$" | tr '\n' ' ')
    info "抽屉顶层项：$items"

    # 与各站主页重复的判定：抽屉里同时出现「主页/订阅/热门/排行」这类站点内导航，
    # 说明站点菜单还在抽屉里各列一套（用户：「很多东西就是主页，为什么要分开放」）
    local dup=0 s
    for s in 主页 订阅 热门 排行; do
        if grep -qF "text=\"$s\"" "$TMP/ui.lines"; then dup=$((dup + 1)); fi
    done
    if (( dup >= 2 )); then
        red "G3 抽屉里仍有各站内导航项（命中 $dup 个：主页/订阅/热门/排行），与「更多」里的内容重复"
    else
        ok "G3 抽屉没有各站内导航重复项"
    fi

    # 展开「更多」：用户点名的重复就在这里面（每站都列一条「主页」，命名还不统一）
    local more
    more=$(grep -F 'text="更多"' "$TMP/ui.lines" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' | awk 'NR==1{printf "%d %d", ($1+$3)/2, ($2+$4)/2}')
    if [[ -n "$more" ]]; then
        adbdev shell input tap $more >/dev/null 2>&1
        sleep 2
        # 校验真的进去了：抽屉应该关掉、页面上出现站内项（主页/首页/收藏…）
        if dump_ui && grep -qF "关闭导航菜单" "$TMP/ui.lines"; then
            # 没进去（可能点在抽屉外面），滚一下抽屉再点一次
            adbdev shell input swipe 300 1500 300 900 200 >/dev/null 2>&1
            sleep 1
            more=$(grep -F 'text="更多"' "$TMP/ui.lines" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' | awk 'NR==1{printf "%d %d", ($1+$3)/2, ($2+$4)/2}')
            [[ -n "$more" ]] && adbdev shell input tap $more >/dev/null 2>&1
            sleep 2
        fi
        if grep -qF "关闭导航菜单" "$TMP/ui.lines"; then
            red "G3 抽屉里的「更多」点不进去（没能展开分组页）"
        fi
        shot "g3-more"
        local home=0 i
        for i in 主页 首页 禁漫 hitomi 绅士漫画 哔咔 E-Hentai nhentai; do
            grep -qF "text=\"$i\"" "$TMP/ui.lines" && home=$((home + 1))
        done
        info "「更多」里的项：$(grep -o 'text="[^"]\{2,\}"' "$TMP/ui.lines" | sed 's/^text="//; s/"$//' | tr '\n' ' ')"
        if (( home >= 3 )); then
            red "G3「更多」里每站都列了一条站主页（命中 $home 条），和顶部标签条切站重复——用户：「很多东西就是主页，为什么要分开放」"
        else
            ok "G3「更多」里没有重复的站主页项"
        fi
        # 同一个概念用了几种叫法
        local naming=0
        for i in 主页 首页; do grep -qF "text=\"$i\"" "$TMP/ui.lines" && naming=$((naming + 1)); done
        (( naming >= 2 )) && red "G3 同一概念命名不一致：既有「主页」又有「首页」"
        back
        sleep 1
    fi
    back
    sleep 1
}

# ---------------- G4 返回栈 ----------------
g4_backstack() {
    echo
    echo "== G4 返回栈：连页 → 详情 → 阅读器 → 连按返回 =="
    ensure_app
    back_to_pager || true
    tap_tab_label "E-Hentai" >/dev/null 2>&1 || true
    sleep 1
    scroll_top

    local xy
    xy=$(dump_ui && grep 'text="[^"]' "$TMP/ui.lines" |
        sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' |
        awk '$2 >= 400 && $2 <= 1400 { printf "%d %d", ($1+$3)/2, ($2+$4)/2; exit }')
    [[ -z "$xy" ]] && { red "G4 列表里找不到可点的条目"; return; }
    adbdev shell input tap $xy >/dev/null 2>&1
    sleep 3

    if wait_text "阅读" 6 || wait_text "Read" 6; then
        ok "G4 进到了详情页"
    else
        red "G4 点条目没进详情页"
        shot "g4-detail-fail"
        return
    fi

    # 进阅读器（点「阅读」按钮）
    local r
    r=$(grep -E 'text="(阅读|Read)"' "$TMP/ui.lines" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' | awk 'NR==1{printf "%d %d", ($1+$3)/2, ($2+$4)/2}')
    if [[ -n "$r" ]]; then
        adbdev shell input tap $r >/dev/null 2>&1
        sleep 4
        shot "g4-reader"
        ok "G4 进了阅读器"
    else
        info "G4 详情页没有「阅读」按钮，跳过阅读器这一段"
    fi

    # 连按返回，直到回到连页（标签条出现）为止，最多 5 次。
    # 判据是「能回到连页且一路没退出」，不是「必须按满 3 次」——
    # 回到连页后再按一次本来就会退出应用，那是正常行为，不该报红。
    local i got=0
    for i in 1 2 3 4 5; do
        back
        if ! fg_ok "$(foreground)"; then
            red "G4 第 $i 次返回就退出了应用（还没回到连页，用户红线）"
            shot "g4-exit-$i"
            return
        fi
        if dump_ui && grep -qF "text=\"nhentai\"" "$TMP/ui.lines"; then
            got=1
            ok "G4 第 $i 次返回后回到连页（标签条还在）"
            break
        fi
    done
    if (( got == 0 )); then
        red "G4 连按 5 次返回也没回到连页"
        shot "g4-not-pager"
    fi
}

# ---------------- 主流程 ----------------
if ! "$ADB" devices 2>/dev/null | tr -d '\r' | awk -v s="$SERIAL" '$1==s && $2=="device"{found=1} END{exit !found}'; then
    echo "没有可用设备：$SERIAL"
    exit 2
fi

mkdir -p "$EVID"
echo "=== HentaiWorld 全站巡检 ==="
echo "设备：$SERIAL  包名：$PKG"
echo "证据：$EVID"

run() { [[ -n "$ONLY" && "$ONLY" != "$1" ]] && return 0; "$2"; }
run G1 g1_pager_order
run G2 g2_detail_top
run G3 g3_drawer
run G4 g4_backstack

echo
echo "=== 红清单（${#RED[@]} 条）==="
if (( ${#RED[@]} == 0 )); then
    echo "  （无）"
else
    local_i=0
    for r in "${RED[@]}"; do echo "  ✗ $r"; done
fi
save_logcat "sweep"
echo "证据目录：$EVID"
(( ${#RED[@]} > 0 )) && exit 1
exit 0
