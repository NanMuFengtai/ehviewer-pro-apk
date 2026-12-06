# 第二批阅读器整批回归（2026-12-06）

对应 main `1aa8964`（合入 IR2 亮度、iOS 阅读器、picacg 契约文档、导出 lint 修复）。

## 环境

| 项 | 值 |
| --- | --- |
| 设备 | `emulator-5554`（AVD `qa-20261206`，android-34 google_apis x86_64，1080x2400） |
| 包 | `moe.tarsin.ehviewer.pro.debug` / **180233** / 1.15.169-SNAPSHOT |
| ABI | arm64-v8a + armeabi-v7a + x86_64（universal） |
| 系统亮度 | 手动 50%（`settings put system screen_brightness 128`，`Display Brightness=0.4999999`） |
| App 语言 | 中文（中国） |

客观判据：`uiautomator dump` 取页码/文本，`dumpsys display | grep Display.Brightness` 取窗口亮度，
`run-as cat files/datastore/*.preferences_pb` 取设置落盘值；截图只作为辅助（不含窗口亮度）。

## 一、CI

`run 47598509529`（1aa8964）**success，17 分钟**。
`DownloadsScreen.kt:171` 的 `LocalContextGetResourceValueCall` lint 已在 `ed22e01` 修掉，
本次整条 workflow 全绿（Rust / verification tools / 架构 / 签名跳过 / Check,test,lint,build / APK 校验 / snapshot）。

## 二、双页（batch2）

**4 项全过。**

| 验证点 | 做法 | 结果 |
| --- | --- | --- |
| 封面单独一屏 | 86 页本子（巨乳な義母、入浴中3 #4382446）打开 | `1/86` 单张 ✅（`97-cover.png`） |
| 每屏两页并排 | 点右缘翻一屏 | `2/86` 两页并排 ✅（`105-twopage-render.png`） |
| RTL 屏内顺序 | 同本子切单页「从右到左」到第 2 页，再切双页对比 | 单页第 2 页 = 标题页（`110-single-p2.png`），双页第 2 屏该页在**右边**（`105`）→ 右页先读 ✅ |
| 末屏单张 | 6 页本子（ロキシーの悪酔いやらかし）coverAlone=true 翻 3 屏 | `6/6` 单张居中 ✅（`132-coveralon-true-last.png`） |
| 末屏单张（另一本子） | 2 页本子（81800 #4382419） | `2/2` 单张居中 ✅（`109-2p-last.png`） |

补充：`screenCount` 与代码一致——86 页 → 44 屏（1+86/2），6 页 coverAlone=true → 4 屏。
切到「双页（从右至左）」时设置面板出现「首页单独一屏」开关，验证过程中一度被误触成关（见 §七），已恢复默认开。

## 三、自动翻页（batch2）

86 页本子（双页 RTL），点底栏 ▶：

| 时刻 | 页码 |
| --- | --- |
| 启动后 +5s | 46 |
| +10s | 50 |
| +15s | 52 |
| +20s | 54 |

**5 秒推进、每屏 +2 页** ✅。点画面中间 → 工具栏出现、`▶` 恢复，页码停在 52，
其后 12 秒两次采样仍为 52 → **手动点击立即暂停、不自动恢复** ✅。

末页停：6 页本子（coverAlone=false 状态）自动翻页 1→3→5 后停在 `5/6`（= 该配置下的末屏），
30 秒内 7 次采样不动，再点右缘也无下一页 → **末页停** ✅。恢复 coverAlone=true 后 6 页是 4 屏、末屏 6/6 单张。

## 四、音量键（batch2）

开关 `reader_volume_keys=1`（开着）。86 页本子双页阅读器：

| 步骤 | 结果 |
| --- | --- |
| 工具栏可见时按音量减 ×3 | 页码 52 不变 ✅（`ReaderScreen.kt` 里 `if (!volumeKeysEnabled || appbarVisible) return false`，设计如此） |
| 点中间隐藏工具栏后按音量减 ×3 | 52 → **58**（双页 +3 屏 = +6 页）✅，**音量面板未出现**（`112-vol-reader.png`） |
| 退出阅读器后再按音量加 | 系统音量面板正常弹出（`113-vol-outside.png`）✅ |

## 五、点按区域（batch2）

| 视图 | 操作 | 结果 |
| --- | --- | --- |
| 预设「默认」（无自定义） | 点左缘 | 2/86 → 4/86（RTL 下一页）✅ |
| 预设「默认」 | 点右缘 | 4/86 → 2/86（上一页）✅ |
| 预设「默认」 | 点中间 | 工具栏出现 ✅ |
| 自定义，左右热区 12%（左=上一页/中=呼出菜单/右=下一页） | 点 x=162（15% 屏宽） | 导航 overlay 出现，左/右区边界在 12%，**页码 2/86 不变**、菜单出来 ✅（`116-15pct.png`） |

说明：自定义模式下 `left=PREV` 是语义动作，RTL 下点**左缘=上一页**（第 1 页无动作）；
这与预设布局「物理左缘=下一页」不同，是 `TapZoneConfig` 的设计（动作语义化、RTL 不翻转），非缺陷。

## 六、亮度（batch2 + 旧亮度迁移）

**旧亮度迁移**（书虫说设备上没验过，本轮补）：

1. 设备先装旧包 180209（cd55664，带旧 `pref_custom_brightness_key` / `custom_brightness_value`）。
2. 旧设置是 `custom_brightness=-30`（负数靠黑蒙层）。模拟器输入不稳，直接用 DataStore 文件写入这两项
   （编码与 App 自身一致：map entry `0a len {0a len name, 12 len value}`，bool=`08 01`，int 负值 10 字节 varint），
   脚本 `qa-evidence/brightness-mig/set_pref.py`，文件 `prefs-legacy-3.pb`。
   *第一次写漏了外层 map-entry 包装，App 启动即 `CorruptionException: Unable to parse preferences proto`，已修正并记录。*
3. 覆盖安装 180233 后打开阅读器（迁移在 `ReaderScreen` 的 `LaunchedEffect` 触发，`reader_brightness_migrated` 只跑一次）。
4. 落盘结果（`prefs-after-migrate.pb`）：

```
custom_brightness_value   = -30        （旧值保留）
reader_brightness         = 1          （负数折成 1%）
reader_custom_brightness  = true
reader_brightness_migrated= true
```

5. 阅读器窗口亮度 `Display Brightness=0.01`，页面内容完整可见、不黑屏（`reader-1pct.png`）；退出后回系统 0.3976。

**亮度交互**（系统 50% 起）：

| 步骤 | Display Brightness |
| --- | --- |
| 系统设置 screen_brightness=128 | 0.4999999 |
| 进阅读器（自定义亮度关=跟随系统） | 0.4999999（不变）✅ |
| 左缘竖滑 288px（+12% 高度） | 0.59 → 精调后 **0.62** ✅ |
| 退出阅读器 | **0.4999999**（恢复系统 50%）✅ |
| 切后台 | 0.4999999（还原）✅ |
| 回前台 | **0.62** ✅ |
| 旋转到横屏（ROTATION_90）/ 转回竖屏 | 0.62 / 0.62 ✅ |
| 滤镜页滑块拖到最左 | 值 0，显示「**跟随系统**」，窗口亮度回 0.5，不黑屏 ✅（`121-follow-system.png`） |

注：竖滑方向正确（上滑变亮、下滑变暗）；「+12% 高度 ≈ +12 个百分点」有偏差（触摸 slop 吃掉几 px），精调两次到 0.62。

## 七、E 站回归

列表里未找到 18 页本子（翻了约 10 屏），改用 **E 站 6 页本子（Fvek, 2026-12-04 22:42）** 验证第二批改动不影响 E 站：

- 打开阅读器 `1/6` → 点右缘 `3/6` → 再点 `5/6` ✅（每屏 +2 页）
- hitomi 224 页本子同样 `1→3→5` ✅

## 八、观察与建议

1. **「首页单独一屏」误触**：切「双页（从右至左）」后，该开关在设置面板中部，验证过程中被点到关闭。
   `coverAlone=false` 时 6 页 = 3 屏、末屏 `[4,5]` 双页、页码 5/6，与代码一致（不是 bug），已恢复默认开。
   **修正**：该开关本来就在「阅读模式」下拉之后、「屏幕方向」之前（`ReaderModeSetting.kt` 的顺序），
   本条第 1 版写成「屏幕方向之后」是记错了；0755a90 上设备复验顺序也确认是「阅读模式 → 首页单独一屏 → 屏幕方向」。
2. **模拟器输入偶发丢失**：同一条 `input tap/swipe` 有时完全不生效（截图 sha 不变）。
   验证时对每一步都用 dump/亮度做客观判据，失败即重试；不能拿「截图没变」直接判定功能失败。
3. **页码解析陷阱**：`uiautomator dump` 里 `86` 会被拆成 `text="8"` + `text="6"`，读页码要按 `/` 两侧的节点组合，不能简单拼接数字。
4. 亮度滑块能拖到 0 并显示「跟随系统」——最初两次拖到最左停在 1% 是输入丢失，不是滑块下限问题。

## 证据

`qa-evidence/`（本轮）：`97`–`132` 系列截图、`brightness-mig/prefs-*.pb`（迁移前后设置落盘）、
`brightness-mig/set_pref.py`（改 DataStore 的脚本），以及 `t9-*` 等此前 dump。
