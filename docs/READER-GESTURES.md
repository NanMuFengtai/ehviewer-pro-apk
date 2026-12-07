# 阅读器手势矩阵（回归口径）

功能都堆在阅读器上之后，验一次「手势之间会不会互相抢」。这份表是 2026-12-07 在 5560 上跑出来的
结论，以后改动阅读器手势时按它回归。

## 矩阵

| 模式 | 点按区域 | 双击缩放 | 双指捏合 | 长按 | 左缘滑 | 右缘滑 | 音量键 |
|---|---|---|---|---|---|---|---|
| 单页 RTL（从右到左） | 生效：左缘下一页、右缘上一页，一次一页 | 生效，页码不动 | 生效（见下） | 生效：页面菜单 | 生效：下一页 | 生效：上一页 | 生效：一步一页 |
| 双页 coverAlone | 生效：按屏翻 | 生效，页码不动 | 生效 | 生效：按左右半屏选页 | 生效：按屏 | 生效：按屏 | 生效：按屏 |
| 多话本 | 生效；切话一律落在新话 `1/3` | 生效 | 生效 | 生效 | 生效 | 生效 | 生效 |

补充边界：

- 缩放中滑动 = 平移，不翻页（页面停在同一屏/页）；
- 缩放中翻页（音量键 / 点到边缘走完平移后）→ 新页**不复用**上一页的缩放；
- 切话后缩放同样复位（切话会重建阅读器）；
- 单话源（hitomi/绅漫）没有章节竖条，其余行为同上。

## 已知冲突（已修）

**RTL 下章节竖条压住有效翻页方向。** 竖条原来写死「上一話在左、下一話在右」，而 RTL 里
左缘是下一页、右缘是上一页：多话本首屏点左缘想翻下一页，被「上一話」吃掉、直接跳回上一话。
现在用 `chapterHintSide(isPrevious, isRtl)` 只贴「这个方向翻页本来就没页」的那条边
（LTR 上一話左 / 下一話右，RTL 反过来）。对照实拍见 commit `0aacb7b` 的说明。

## 双指捏合怎么注进去

`adb shell input` 只能造单指，捏合用 `tools/pinch.sh`：把两指的 input 事件压成二进制，
一次 `cat > /dev/input/eventN` 灌进去。

```bash
# 需要 adb root；设备节点先用 getevent -pl 找（模拟器通常是 /dev/input/event2）
adb -s emulator-5560 root
ANDROID_SERIAL=emulator-5560 tools/pinch.sh out   # 两指分开 = 放大
ANDROID_SERIAL=emulator-5560 tools/pinch.sh in    # 两指合拢 = 缩小
```

**为什么不用一串 `sendevent`**：每条 `sendevent` 都是一个新进程，十几帧跑下来超过 500ms，
系统会把按住的那根手指当「长按」，捏合的同时弹出页面菜单（踩过、有截图）。压成二进制后
几十毫秒内结束，捏合干净。

## 怎么判「缩放生效」

截图按 40px 网格采样统计颜色数：1 色 = 放大后铺满、2 色左右 = 原图 + 留白、5 色以上 = 有浮层/菜单。
再配合 `uiautomator dump` 的页码确认「缩放没有带动翻页」。

验「缩放中滑动是平移」要用带网格/四角标记的测试图（`tools/pinch.sh` 同目录说明里那份网格图思路），
纯色测试页放大后平移看起来和没动一样，会误判成「滑动无响应」。

## 自动衔接的确定性验证（日志判据 + 广播 harness）

「读完自动进下一话」有个天生难测的地方：它自己会在 2 秒后把画面翻走。
用 `input tap` 连点三次想在 3/3 停住，根本分不清「点了三下」还是「跳了两次又回来」。
现在判据全部走日志，动作走一个常驻广播通道。

### 为什么不是 `am instrument`

instrumentation 一启动就会把 app 进程杀掉从头起：

```
I ActivityManager: Force stopping moe.tarsin.ehviewer.pro.debug ...: start instr
I ActivityManager: Killing 7679:moe.tarsin.../u0a195 (adj 0): stop ... due to start instr
```

阅读器状态跟着没了，正好测不到「在阅读器里等 3 秒」。
所以换成 debug 包里动态注册的广播（`EhApplication.onCreate`，`BuildConfig.DEBUG` 才注册）：

```bash
adb shell am broadcast -a moe.tarsin.ehviewer.pro.READER_HARNESS \
  -p moe.tarsin.ehviewer.pro.debug \
  -e steps "enter:1,last,wait:3,state" -e autoNext 1
```

**前置**：阅读器得先打开（点进一本多话本，这一步不涉及 2 秒竞态）。之后所有动作都由 harness 控制。

### 一条命令跑完一串动作

`tools/reader-harness.sh` 把广播和日志捞取包起来：

```bash
ANDROID_SERIAL=emulator-5560 tools/reader-harness.sh "enter:1,last,wait:3,state"
ANDROID_SERIAL=emulator-5560 tools/reader-harness.sh "enter:1,last,wait:0.5,touch,wait:3,state"
```

| 步骤 | 作用 |
|---|---|
| `enter:N` | 切到第 N 话（1 基），等新阅读器挂上 |
| `last` | 翻到最后一屏（走 `pagerState.scrollToPage`） |
| `prev` | 翻回上一屏 |
| `touch` | 碰一下屏幕（走与真实触摸同一个函数） |
| `appbar` | 开/关顶栏 |
| `wait:3` / `wait:0.5` | 等待 |
| `state` | 打印一行状态 |
| `waitattach` | 等阅读器挂上 |

第二个参数是自动衔接开关（`1` 开 / `0` 关）。

### 日志长什么样

`AUTO-NEXT` 每次状态变化打一行：

```
AUTO-NEXT: start chapter=1/2 title=测试多话本 第一话 screen=3/3 atEnd=true countdown=2100ms reason=- fired=false
AUTO-NEXT: tick  ... countdown=1400ms
AUTO-NEXT: tick  ... countdown=700ms
AUTO-NEXT: fire  ... countdown=0ms fired=true
AUTO-NEXT: switch chapter=1 -> 2
```

字段：话号/话数、话名、屏号/屏数（双页时是屏）、是否末屏、剩余毫秒、取消原因、是否已触发。
`skip` 表示条件不成立，`reason=` 就是原因（`离开末屏` / `已是最后一话` / `设置已关` / `条漫不参与` / `打开顶栏`）；
`cancel` 是倒计时中途被取消（`碰屏` / `退出阅读器`）。判定「跳了没、为什么没跳」只看这一行。

### 五条判据（5560 实测）

| 判据 | 命令 | 结果 |
|---|---|---|
| 末屏停 3 秒自动跳 | `enter:1,last,wait:3,state` | 第 1 话 3/3 → `fire` → `switch 1 -> 2` → **第 2 话 1/3** |
| 倒计时中碰屏取消 | `enter:1,last,wait:0.5,touch,wait:3,state` | 3 秒后仍 **第 1 话 3/3**，`reason=碰屏` |
| 倒计时中翻走取消 | `enter:1,last,wait:0.5,prev,wait:2,state` | 停在 **第 1 话 2/3**，`reason=离开末屏` |
| 最后一话不跳 | `enter:2,last,wait:3,state` | 停在 **第 2 话 3/3**，`reason=已是最后一话` |
| 开关关不跳 | 同上命令，第二个参数 `0` | 停在 **第 1 话 3/3**，`reason=设置已关` |

![末屏倒计时：顶部「下一話 · 2」](../out/m1/autonext-countdown.png)
![跳话后：第二话 1/3，顶部提示话名](../out/m1/autonext-switched.png)

（截图在 `out/`，仓库忽略；重跑 harness 就能再出一份。）

### 状态机与单测

判据抽在 `AutoNextChapter.kt` 的纯函数里（`autoNextChapterEvaluate` / `autoNextChapterTick` /
`autoNextChapterCancel`），`AutoNextChapterTest` 11 条钉住触发、碰屏、翻走、末话、开关关、条漫、
顶栏、重组不重新起跑、触发后不重复，外加一条「与旧 `shouldAutoAdvanceChapter` 结论一致」的对照——
以后改一个忘了另一个，单测会报。
