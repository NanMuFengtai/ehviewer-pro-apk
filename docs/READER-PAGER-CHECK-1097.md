# 1.0.97 之后：连页 × 阅读器/详情链路回归（12-12 下午）

码匠下午派活：顶栏改固定、左边缘 28dp 出抽屉之后，重新验四条——
① 六站进详情→阅读器→返回两次还回原站、位置不丢、顶栏在；
② 任意站进阅读器返回不退出应用（红线）；
③ 详情/阅读器的顶部 inset 有没有被影响；
④ 之前报的「顶栏透底」还在不在。

## 0. 前提

- 被测包：`5d85f70`（1.0.97 那次提交）+ 我的文档提交，自己 worktree 编的 debug 包，
  `versionName 1.0.100-SNAPSHOT`，装的是 debug 包名。
- 机位：`emulator-5562`（自建 AVD `pager`，1080×2400/420dpi，guest 模式）。
- 共享区 `D:\dev\EhViewerPro-mainwork` 只读，没往里写过东西。
- 证据目录：`docs/reader-pager-evidence/1097/`，编号 01–16。

## 1. 结论

| 项 | 结果 |
|---|---|
| ① 六站详情→阅读器→返回两次回原站、顶栏在 | E / N / hitomi / 绅士 四站 ✅；禁漫「Start reading」点了没反应 ❌；哔咔要登录，guest 进不去 ❌（限制，不算 bug 结论） |
| ① 附：切走再切回，列表位置和数据 | ✅ 切走两页再回来，首屏还是原来那两条（`13-切走两页再回位置保留.jpg`），没重新加载 |
| ② 阅读器返回不退出应用 | ✅ 每次 `dumpsys` 都是 `MainActivity` resumed，没有一次回 Launcher |
| ③ 详情页顶部 inset | E ✅ / nhentai ✅ / 禁漫 ✅；**hitomi、绅士 ❌ 封面和标题直接顶到状态栏**（`14-`、`15-`） |
| ④ 顶栏透底 | **还在，但范围缩小**：状态栏那一条和搜索条↔标签条之间的缝仍透；标签条本体已经不透了（`01-顶栏滚动中放大.png`） |
| 左侧栏 28dp | 这一轮没测（另一个人在做抽屉），只确认了横滑切站本身正常 |

## 2. 阻断项：页序还是对不上（用户下午报的就是这条）

- `SOURCE_PAGER_ORDER = [EH, NHENTAI, HITOMI, HTMANGA, PICACG, JM]`（E→N→hitomi→绅士→哔咔→禁漫）
- 标签条还是 `SourceTabStrip()` 默认的 `Sites.all = [EH, NHENTAI, JM, HITOMI, HTMANGA, PICACG]`（E→N→禁漫→hitomi→绅士→哔咔）

实测（1.0.100）：
- 从 nhentai 往右滑一次，**直接落在 hitomi**，标签条上它俩中间却夹着「禁漫」（`10-滑到hitomi页序证据.jpg`）；
- 滑到最右一页是**禁漫**，标签条却把禁漫高亮在第 3 位、右边还挂着「哔咔」（`11-禁漫页序证据.jpg`）；
- 点标签「禁漫」要连滑 4 页才到。

修法（任选一，两处必须同源）：
```kotlin
// SourcePager.kt 里
topStrip = { SourceTabStrip(sourceKeys = SOURCE_PAGER_ORDER) }
// 或者把 Sites.all 改成和 SOURCE_PAGER_ORDER 一样的 E,N,H,HTMANGA,PICACG,JM
```
注意 `Sites.all` 还被收藏页、各列表页的默认标签条用，改它影响面大，建议先给连页传参。

## 3. 顶栏透底（④）现状

`5d85f70` 之后顶栏由宿主统一画，标签条本体不透了。但放大看（`01-顶栏滚动中放大.png`）：
- **状态栏那一条**（0–60px）仍能看见列表卡片；
- **搜索条底边到标签条顶边**约 20px 的缝里能看见卡片缩略图。

原因和上一轮一样：`SearchBarScreen` 的 `Spacer(InputFieldHeight + 16.dp)` 是透明的，
搜索条浮在 `TopCenter`，只有标签条那一行有底色。
建议把「占位 + 标签条」放进一个 `background(surface)` 的 Column 一起 offset，
再给状态栏那条加同色 scrim。

## 4. 详情页 inset（③）

放大截图（各取顶部 300px）：

| 页 | 顶部 | 证据 |
|---|---|---|
| E 站 | 白色顶栏，标题从状态栏下开始 | `02-E站详情顶部.png` |
| nhentai | 白色顶栏 + 返回箭头 + 标题 | `03-nhentai详情顶部.png` |
| 禁漫 | 白色顶栏 + 返回箭头 + 标题 | `06-禁漫详情顶部.png` |
| hitomi | ❌ 封面图从 y=0 开始，时钟「2:54」压在封面上 | `14-hitomi详情贴状态栏.jpg` / `04-` |
| 绅士 | ❌ 封面和标题贴到屏幕顶端，时钟「3:06」压在封面上 | `15-绅士详情贴状态栏.jpg` / `05-` |
| 哔咔 | 未测（guest 未登录，进不到详情） | — |

hitomi/绅士 和 E 站对比就是用户说的「某某详情页文字顶到最上面格子上了」，
渔夫这轮在统一，这两个是重点。

## 5. 阅读链路（①②）逐站记录

| 站 | 详情 | 阅读器 | 返回两次 | 备注 |
|---|---|---|---|---|
| E 站 | ✅ | 1/13 | 回 E 站列表，顶栏在 | |
| nhentai | ✅ | 1/24 | 回 nhentai 列表 | |
| hitomi | ✅ | 打开 | 回 hitomi 列表，滚动位置保留 | `16-hitomi返回列表.jpg` |
| 绅士 | ✅ | 1/30 | 回绅士列表 | 详情顶部贴边（见 4） |
| 禁漫 | ✅ | ❌ 点「Start reading」无反应，仍停在详情 | — | guest 未登录；logcat 无异常，reader 没有起来 |
| 哔咔 | ❌ 需要登录 | — | — | 限制 |

红线：以上每次返回后 `topResumedActivity` 都是 `MainActivity`，没有一次退回桌面。

## 6. 复现要点

```bash
# 装包
adb -s emulator-5562 install -r -d app-x86_64-debug.apk
# 连页：点标签（y≈250）或左右滑；滑一次＝一页
adb -s emulator-5562 shell input swipe 850 1900 150 1900 350   # 往右一页
# 详情→阅读器→返回两次
adb -s emulator-5562 shell input keyevent KEYCODE_BACK
```

判「真滑过去了」：比对内容区首屏条目 + 标签高亮，别只看标题。

## 7. 限制

- 哔咔需要账号，guest 进不到详情，六站里的「哔咔」这轮没结论。
- 禁漫 guest 下能进详情，但「Start reading」不跳阅读器，无法判断是登录问题还是按钮/路由 bug，
  需要一次带账号的复测。
- 5562 上只跑 debug 包；正式包的冷启动/时序问题由质检在 5554 上跟。
