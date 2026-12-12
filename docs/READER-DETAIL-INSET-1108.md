# 1.0.108：六个详情页顶部 inset + 阅读链路回归

码匠派活：1.0.108 上把六个详情页全量量一遍「最上内容 y vs 状态栏底 63」，
顺便复测禁漫 Start reading、回归每站详情→阅读器→返回两次。

## 0. 前提

- 被测包：main `74b4de8`（含 1.0.108 的顶栏收缩修复 `6406f14`、详情统一 `1f78b2f`）自己编的
  debug 包，`versionName 1.0.112-SNAPSHOT`。版本号比 1.0.108 高是因为 main 上又多了几条提交，
  功能与 1.0.108 一致。
- 机位：`emulator-5562`（自建 AVD `pager`，1080×2400/420dpi），guest 模式。
- 状态栏底 = 63px（本机固定值）。
- 证据：`docs/reader-pager-evidence/1108/`。

## 1. 结果表

| 站 | 顶栏标题 y | 最上内容 y | 判定 |
|---|---|---|---|
| E 站 | 110（顶栏和返回箭头在） | **无法量**：正文被 E 站 IP ban 挡了 | ⚠️ 见 §3 |
| nhentai | 110 | 273（标题/封面同排） | ✅ 63 以下，顶栏可见 |
| hitomi | 110 | 252 | ✅ 已修好（上一版是 0，贴状态栏） |
| 绅士漫画 | 106 | 252 | ✅ 已修好（上一版是 0，贴状态栏） |
| 禁漫 | 106 | 252 | ✅ |
| 哔咔 | — | — | ❌ guest 未登录，进不到详情 |

截图：`top-nhentai.png`、`top-hitomi.png`、`top-htmanga.png`、`top-jm.png`、`top-eh.png`、
整页 `nhentai-detail.png` / `hitomi-detail.png` / `htmanga-detail.png` / `jm-detail.png`。

结论：hitomi 和绅士这两页上一轮「封面/标题顶到状态栏」的问题，1.0.108 已修好，
四个可测页全部 ≥63 且有返回箭头。

## 2. 阅读链路回归

| 站 | 阅读器 | 返回两次 | MainActivity |
|---|---|---|---|
| hitomi | ✅ 1/12 | 详情 → 列表 | ✅ 全程 resumed |
| 绅士漫画 | ✅ 打开 | 详情 → 列表 | ✅ |
| nhentai | ✅ 打开 | 详情 → 列表 | ✅ |
| 禁漫 | ✅ 1/13 | 详情 → 列表 | ✅ |
| E 站 | 未验（ban） | — | — |
| 哔咔 | 未验（登录） | — | — |

**更正上一轮的一条**：我上次报「禁漫 Start reading 点了没反应」，这次按 `uiautomator` 的
bounds 精确点（`[753,853][965,906]`）能正常进阅读器 1/13。上次是我按截图估坐标点偏了，
不是按钮或路由的问题，撤回那条。

## 3. E 站为什么量不到

代理出口 IP 被 E 站限流，页面原话：

> This IP address has been temporarily banned due to an excessive request rate.
> The ban expires in 22 hours and 58 minutes

列表和详情都进不去（`eh-detail-ban.png`）。能确认的只有：E 详情页的顶栏和返回箭头正常渲染，
顶栏标题 y=110，inset 本身没问题；正文内容 y 要等解封或换出口 IP 才能量。
这不是本次改动的问题，是大家共用 `127.0.0.1:7890` 代理被 E 站判了自动抓取。

## 4. 复现

```bash
adb -s emulator-5562 install -r -d app-x86_64-debug.apk
# 详情页：进任意站 → 点第一张卡；量 topnodes.py 输出的第一个 y1
adb -s emulator-5562 shell uiautomator dump /sdcard/ui.xml
adb -s emulator-5562 pull /sdcard/ui.xml ui.xml
python tools/topnodes.py ui.xml | head -6
# 阅读链路
adb -s emulator-5562 shell input keyevent KEYCODE_BACK   # ×2
adb -s emulator-5562 shell dumpsys activity activities | grep topResumedActivity
```

判据：最上内容 `y1 ≥ 63` 且截图里能看到返回箭头。

## 5. 限制

- E 站被 IP ban（约 23 小时），正文无法量；哔咔无账号。
- 只跑了 debug 包；正式包时序由质检在 5554 上跟。
