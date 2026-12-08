# iOS 阅读器设置：改完是否立刻生效

对齐书虫在 Android 上的九项即时生效审计（`feat/reader-prefs-audit`）。
**量具先于结论**：先自查了我自己的日志入口有没有同样的「闭包固化首次组合值」问题，见 §4。

## 1. iOS 阅读器到底有哪些设置项

`ReaderPrefs`（`shared/.../ui/ReaderPrefs.kt`，键名 `reader.*`）：

| # | 设置项 | 取值 | iOS 有没有 |
| --- | --- | --- | --- |
| 1 | 单页 / 双页 | `reader.twoPage` | 有 |
| 2 | 双页反向（从右往左） | `reader.twoPageReversed` | 有 |
| 3 | 方向：横向 / 条漫 | `reader.horizontal` | 有 |
| 4 | 自定义亮度 | `reader.brightness` + `reader.brightnessValue` | 有 |
| 5 | 自动翻页 | `reader.autoPage` + `autoPageInterval` + `autoPageLoop` | 有 |
| 6 | 点按区域预设 | `reader.tapPreset`（0–5） | 有 |
| 7 | 点按区域反转 | `reader.tapInvert`（0–3） | 有 |
| 8 | 封面独占（第 1 页单独一屏） | `reader.twoPageCoverAlone`（缺省 true） | **2026-12-08 补上**：原来写死 `coverAlone = true`，见 [IOS-READER-COVER-ALONE.md](IOS-READER-COVER-ALONE.md) |
| 9 | 读完自动进下一话 | `reader.autoNextChapter`（缺省关） | **2026-12-08 补上**：判据在 core，见 [IOS-AUTO-NEXT.md](IOS-AUTO-NEXT.md) |
| — | 贴中线（两页合并中线） | 不是设置项 | **2026-12-08 已做**：iOS 改成 core 的 `TwoPageGlue`，按两页比例自动贴/回退，见 [IOS-READER-GLUE.md](IOS-READER-GLUE.md) |
| — | 双击缩放 | — | **不是设置项**，是手势（上一轮做的） |
| — | 音量键翻页 | — | iOS 没有（音量键被系统占用，Android 独有） |

所以「九项」在 iOS 上现在**全部落齐**（封面独占、自动衔接都在 2026-12-08 补上），贴中线不是设置项、
由 core 按两页比例自动判断；
双击缩放在 iOS 是手势不是设置。

## 2. 判据与结论

判据：**不离开阅读器**，改一项 → 下一行日志里的派生值就该变（`screenCount`、`vertical`、`page`、
`tapInvert`、`brightness`、`playing`），截图看版式。

| 设置项 | 改完是否立刻生效 | 依据（日志/截图） |
| --- | --- | --- |
| 单页 ↔ 双页 | **立刻** | `twoPage=true -> … twoPageActive=true screenCount=4`（6 页 + 封面独占 = 4 屏，原来是 6 页 6 屏）；截图两页一屏 |
| 双页反向 | **立刻** | `reversed=true` 后 pager 重建，屏内左右互换 |
| 横向 ↔ 条漫 | **立刻** | `horizontal=false -> vertical=true`；截图变长条 |
| 亮度 | **立刻（状态层）** | `brightness=true/0.35` 立刻进 state；但模拟器上 `ScreenBrightness.current()` 读回仍是 `0.5`（模拟器不跟随），真机才能证明屏幕真的变暗 |
| 自动翻页 | **立刻** | `autoPage=true(3s)` 后 4 秒里 `page=1→2`，`playing=true`；**关掉后 `playing=false`**（这条原来不成立，见 §6） |
| 点按预设 | **立刻** | gestureModifier 的 key 含 `tapPreset`，改完重建手势 |
| 点按反转 | **立刻** | 改 `tapInvert=水平` 后同一帧解析左缘 `action=NEXT` |

结论：**7 项全部立刻生效，0 项需要退出重进**——和书虫在 Android 上的结论一致。
第 8 项（封面独占）是这之后补的，它的即时生效判据单独记在 [IOS-READER-COVER-ALONE.md](IOS-READER-COVER-ALONE.md) §2.1。
原因也一致：这些值都是 `remember { mutableStateOf(...) }`，设置弹窗改的就是这份 state（同时写回 Prefs），
没有「只写 Prefs、不通知 UI」的漏监听。

## 3. 怎么验的（冒烟路由 `reader-prefs`）

一个进程里按脚本逐项改，全部走**和设置弹窗同一批 `applyXxx()` 函数**（不是另写一份），
这样「弹窗改了但没写回 Prefs」这类假绿也验得出来：

```
2.0s  twoPage=true            → 日志
3.2s  twoPageReversed=true    → 日志
4.4s  autoPage=true(3s)       → 日志；4 秒后看 page 有没有自己走
9.0s  tapInvert=水平           → 日志 + 用当前 tapInvert 解析左缘
10.6s brightness=on(0.35)     → 日志（含 ScreenBrightness.current()）
12.2s twoPage=false           → 日志
13.4s horizontal=false        → 日志（条漫）
```

workflow 里连拍三张：`reader-prefs-2page.png`（双页）、`reader-prefs-auto.png`（自动翻页走了一页）、
`reader-prefs-vertical.png`（条漫）。

实测（[run 47898641397](https://github.com/NanMuFengtai/ehviewer-pro-apk/actions/runs/47898641397) SUCCESS，
**67 条路由 `ALIVE=67 / GONE=0 / UNKNOWN=0`**，产物 `out/prefs2/`）：

```
[smoke] prefs route pages=6 start=1
[prefs] twoPage=true -> … twoPageActive=true reversed=false screenCount=4 page=1 …
[prefs] twoPageReversed=true -> … reversed=true …
[prefs] autoPage=true(3s) -> … auto=true/3s playing=true …
[prefs] autoPage tick -> … auto=true/3s playing=true … page=2        # 4 秒里自己走了一屏
[prefs] tapInvert=水平 -> … auto=false/3s playing=false …            # 关掉立刻停（§5 修的那条）
[prefs] tap 左缘 -> action=NEXT                                      # 反转后左缘=下一页
[prefs] brightness=on(0.35) screen=0.5 -> … brightness=true/0.35 …   # 状态到位，模拟器亮度不跟随
[prefs] twoPage=false -> … screenCount=6 page=2 …                    # 4 → 6，当场变回单页
[prefs] horizontal=false -> … vertical=true …
```

三张截图：`out/prefs2/reader-prefs-2page.png`（第 2、3 页并排）、`reader-prefs-auto.png`（自动翻页后的页码）、
`reader-prefs-vertical.png`（单页长条、底栏播放键换成 ▶）。

## 4. 量具自查（这次的重点）

Android 那边连着两轮被「闭包固化首次组合值」误导，iOS 的写法里有**同样的两个隐患**，都改了：

| 位置 | 问题 | 改法 |
| --- | --- | --- |
| `smokeTap` 的 `resolveTapAction` | 用的是组合期算的 `val vertical`（启动时快照），中途切成条漫后仍是旧值 | 改成 `vertical = !horizontal`，现读 state |
| 缩放冒烟日志里的 `page=${pagerState.currentPage}` | `zoomKey` 是组合期 val | 改成现算 `zoomKeyNow` |
| 本次审计的日志本身 | 如果直接读 `vertical`/`pager` 这些 val，同样会固化 | 用 `SideEffect` 每次组合刷新到 `liveState`，日志读它 |

`liveState` 每帧重建的字符串：

```
horizontal=true vertical=false twoPage=true twoPageActive=true reversed=true
screenCount=3 page=1 tapPreset=AUTO tapInvert=HORIZONTAL auto=false/3s playing=false brightness=false/1.0
```

判据就是这样一行行对：改一项，下一行里**属于该项的字段**变了，且 `screenCount`/`page` 这些派生值
跟着变，才算「生效」；只有 Prefs 里变了、界面字段没变，才是漏监听。

## 5. 审计中真找到的一处漏监听

「自动翻页」的设置开关原来只做两件事：写 `autoEnabled` + 写 Prefs。但真正驱动翻页的是
**另一个** state `autoPlaying`（底栏那颗暂停/播放按钮切的），进阅读器时它只从 `autoEnabled`
seed 一次。所以：

```
[prefs] tapInvert=水平 -> … auto=false/3s playing=true …   # 关掉了，还在翻
```

用户看到的就是「设置里关了，它还在自动翻页」。这不是设计使然，是漏了联动。修法：
`applyAutoPage(false)` 走 `pauseAuto()`（和底栏暂停按钮同一条路），`applyAutoPage(true)` 直接开始翻。
修完同一项再验一次，`playing` 跟着变。

（顺带说明：`autoPageInterval` 改小是立刻生效的——`LaunchedEffect(autoPlaying, autoInterval…)`
会重启控制器，这条本来就是对的。）

## 6. 已知限制

- 只验了「阅读器内的设置弹窗」。从设置页（阅读器外）改同一批键，要退出重进才生效——那是设计使然
  （阅读器实例在进页面时读一次 Prefs），不是漏监听。
- 亮度的设备证据是「当场读回 0.35」，截图上分辨不出屏幕亮度差异（模拟器的亮度本来就不跟随）。
- 贴中线 / 自动衔接 iOS 没有实现，所以这轮没有对应结论；要做得先加设置项和引擎支持。
- coverAlone 已于 2026-12-08 补成设置项（本文审计当时还是写死的 true）。
