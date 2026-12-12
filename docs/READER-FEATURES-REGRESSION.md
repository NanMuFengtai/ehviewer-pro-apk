# 阅读器五项增强回归（1.0.112-SNAPSHOT，等价 1.0.108）

码匠 18:03 派活：双页模式、自动翻页、音量键翻页、点按区域、亮度调节，
在 hitomi 与 nhentai 两站各跑一次，每项要实证；六页详情补验；禁漫 Start reading 用
dump bounds 精点复测。

## 0. 前提与环境

- 机位：`emulator-5562`（自建 AVD `pager`，1080×2400/420dpi），debug 包
  `1.0.112-SNAPSHOT`（main `74b4de8`，与 1.0.108 同一份代码，只多了版本号）。
  5554 上装的是 1.0.108，但质检在用，我没去抢。
- **宿主负载 94%、同时跑着 4 个模拟器**（5554/5558/5560/5562），中途出现过一次
  ANR，详见 §3。
- 证据：`docs/reader-pager-evidence/1108/`。

## 1. 结果表

| 项 | nhentai（21 页） | hitomi（12 页） |
|---|---|---|
| 双页模式 | ✅ 选 Two-page 后翻页步进 4→6（一屏两页） | ✅ 2→4 |
| 自动翻页 | ✅ 开 12s 从 6 走到 20/21 | ⚠️ 启动后触发 ANR，见 §3 |
| 音量键翻页 | ✅ VolUp 20→18（上一屏）、VolDown 18→20（下一屏） | ✅ VolDown 2→4 |
| 点按区域 | ✅ 左点 6→4、右点 4→6、中间呼出工具栏 | ✅ 左点 4→2、右点 2→4 |
| 亮度调节 | ✅ 左边缘竖滑，`DisplayPowerController2` 记录 brt 0.88→1.0（reason=override） | ⚠️ 未验到（见 §3） |

**双页的说明**：这一版的两页配对规则在 `TwoPagePager`（封面单独一屏，之后两页一屏），
所以判据用「翻一屏页码 +2」而不是「截图里必须并排两页」——手上的样本都是竖长单页图，
并排会缩得很小，页面看起来仍是一张，但页码步进证明一屏确实装了两页。

## 2. 逐项证据

| 项 | 证据 |
|---|---|
| nhentai 双页 | `nhentai-twopage-step.png`（4/21→6/21）、`nhentai-twopage.png` |
| nhentai 自动翻页 | `nhentai-autoturn.png`（6→20/21，12 秒内） |
| nhentai 音量键 | `nhentai-volup-18.png`、`nhentai-voldown-20.png` |
| nhentai 亮度 | `nhentai-brightness-log.txt`（brt 0.88/0.92/0.95/1.0，reason=override） |
| hitomi 双页 | 页码 2→4 |
| hitomi 音量键 | `hitomi-vol-down-4.png`（2→4） |
| hitomi 点按区域 | 左点 4→2、右点 2→4 |

## 3. hitomi 自动翻页：触发 ANR（环境嫌疑大，未判定为功能问题）

在 hitomi 4/12 上点工具栏「自动翻页」后，系统弹「HentaiWorld isn't responding」，
点时是 `reason=Input dispatching timed out ... Waited 5039ms for FocusEvent(hasFocus=true)`
——是应用没处理窗口焦点事件，不是点击路径报错。同一时刻宿主 CPU 94%、4 个模拟器在跑。
之后 force-stop 重启也没能恢复测试（重启就再弹一次），所以这一项**没拿到绿，也没法归因**。
证据：`hitomi-autoturn-anr.png`、`hitomi-autoturn-anr2.png`。
建议：等机位空出来（或换 5554）复测一次；如果独立机位下仍复现，我再取证到线程栈。

## 4. 六页详情补验

- **E 站**：出口 IP 仍被 ban（页面写 22 小时 58 分钟解封），换不了线路，详情内容依旧进不去；
  只能确认顶栏 y=110 正常。
- **哔咔**：仍无账号，进不到详情，标「未验」。
- 其余四页（nhentai 273 / hitomi 252 / 绅士 252 / 禁漫 252）维持上一轮的结论：全部 ≥63。

## 5. 禁漫 Start reading 复测（用 dump bounds 精点）

上一轮我撤回「没反应」那条，这一轮的复测证据保留在
`docs/reader-pager-evidence/1108/jm-reader.png`：按 dump bounds `[753,853][965,906]` 点击，
进阅读器 1/13，返回两次回列表，`MainActivity` 全程 resumed。

## 6. 限制

- 机位只有一个（5562），5554 被质检占用；负载高时 ANR 会污染结论。
- 竖长单页样本看不出「并排两页」，双页判据以页码步进为准。
- E 站 23 小时内不可用；哔咔无账号。
