# 设置项「运行中即时生效」审计（2026-12-07）

用修好的 harness 一次扫完：阅读器里改设置，不用退出阅读器，画面和状态是否立刻跟上。

设备：模拟器 5560，哔咔两话本（每话 3 页，本地）。

## 结论表

| 设置项 | harness 操作 | 判据 | 结论 |
|---|---|---|---|
| 双页 / 单页 | `set:mode=6` → `set:mode=2` | `mode=TWO_PAGE` + `screen=2/2`；`mode=WEBTOON/单页` + `screen=2/3` | **立刻** |
| coverAlone | `set:cover=false` → `true`（双页、第 2 页） | `savedPage` 从 3 变 2（屏映射跟着重算） | **立刻** |
| 方向 LTR / RTL | `set:mode=1` → `mode=2` | `mode=LEFT_TO_RIGHT` → `RIGHT_TO_LEFT` | **立刻** |
| 条漫 ↔ 单页 | `set:mode=4` → `mode=2` | `mode=WEBTOON` → 单页 | **立刻** |
| 亮度 | `set:customBrightness=true` + `set:brightness=90` | 快照 `brightness=0.9`；改 30 → `0.3` | **立刻** |
| 音量键翻页 | `set:volume=false` + 音量键 → `true` + 音量键 | 1/3 不动 → 2/3 | **立刻** |
| 点按区域 | `set:nav=6`（自定义左=上一页） | RTL 点左缘：预设是下一页，自定义后 2/3→1/3 | **立刻** |
| 自动衔接 | `set:autoNext=true` | 末屏立刻 `AUTO-NEXT start countdown=2100ms` | **立刻** |
| 贴中线 | — | 不是开关，是 `TwoPageGlue` 的自动排版策略（两页比例合适就贴中线，否则各半屏） | 不适用 |

**「需要退出重进」的：0 项。** 之前那个「改模式要重进」的印象，是 harness 快照读旧值造成的误判（见下）。

## 每项的实测日志

```
# 双页 / coverAlone（第 2 页：cover=false 时在第 1 屏，true 时在第 2 屏）
SET mode=6 ok=true
STATE ... screen=2/2 mode=TWO_PAGE
SET cover=false ok=true
STATE ... screen=2/2 savedPage=3 mode=TWO_PAGE
SET cover=true ok=true
STATE ... screen=2/2 savedPage=2 mode=TWO_PAGE

# 方向 / 条漫
SET mode=1 ok=true → STATE mode=LEFT_TO_RIGHT screen=2/3
SET mode=2 ok=true → STATE mode=RIGHT_TO_LEFT screen=2/3
SET mode=4 ok=true → STATE mode=WEBTOON screen=2/3

# 亮度（窗口亮度覆盖值 = readerBrightnessOverride 的结果）
SET brightness=90 ok=true → STATE brightness=0.9
SET brightness=30 ok=true → STATE brightness=0.3

# 音量键（单页 RTL，1/3 起）
SET volume=false ok=true → keyevent 25 → STATE screen=1/3   （不翻）
SET volume=true  ok=true → keyevent 25 → STATE screen=2/3   （翻页）

# 自定义点按区域（RTL，2/3 起，点左缘）
SET nav=6 ok=true → tap(60,1200) → STATE screen=1/3        （左缘=上一页，和预设相反）

# 自动衔接
SET autoNext=true ok=true
AUTO-NEXT: start ... screen=3/3 atEnd=true countdown=2100ms
```

## 量具（harness）的坑，写死在这

这几轮连着踩了三次「工具报旧值、被当成功能不生效」，规则记下来：

1. **`ReaderHarness.Handle` 在 `DisposableEffect` 里创建，闭包里的普通 val 会被固化。**
   `effectiveReadingMode`、`brightness` 都栽过。要实时就用 `rememberUpdatedState(...)` 包一层再读 `.value`。
2. **双页的「屏数」不要读 `twoPage?.screenCount`**（`twoPage` 也是 remember 出来的普通 val），
   直接用 `pagerState.pageCount`——pager 的页数就是当前的屏数/页数，天然实时。
3. **亮度这类「传给窗口的值」没法用截图判**：`screencap` 抓的是渲染内容，窗口亮度是显示层调节，
   两种亮度截出来平均像素完全一样（实测 144.5 vs 144.5）。判据只能读快照里的覆盖值。
4. 想确认「设置到底有没有写进去」，用 `settings` 步骤打印所有相关设置项，比看 UI 可信。

## 怎么复跑

```
ANDROID_SERIAL=emulator-5560 tools/reader-harness.sh "settings,state"
ANDROID_SERIAL=emulator-5560 tools/reader-harness.sh "set:mode=6,state,set:cover=false,goto:2,state"
```

步骤表：`settings`（打印设置项）、`set:<key>=<value>`（写设置）、`state`（快照）、
`mode:N` / `goto:N` / `last` / `prev` / `touch` / `appbar` / `enter:N` / `wait:N`。

`set:` 支持的 key：`mode` / `cover` / `brightness` / `customBrightness` / `volume` / `nav` / `edge` / `autoNext`。
