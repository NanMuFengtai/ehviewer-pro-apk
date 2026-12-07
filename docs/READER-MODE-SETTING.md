# 阅读模式「运行中不生效」——收口：不是产品 bug，是 harness 快照的测量错误

2026-12-07。上一版这份文档写的是「写入正常、只有运行中不重组，两次修复无效」。
再查一轮后改判：**功能一直是对的，错在 `ReaderHarness.snapshot()` 读的是旧值。**

## 一、结论

| 环节 | 结论 | 证据 |
|---|---|---|
| 写入 | ✅ 正常 | prefs 文件 mtime 随写入更新 |
| 落盘 / 重启 | ✅ 正常 | `force-stop` 重启后 `mode=TWO_PAGE` |
| 订阅收到 | ✅ 正常 | `flow=6`（独立 `valueFlow()` 订阅收到新值） |
| 组合重组 | ✅ 正常 | `state=TWO_PAGE`；截图画面真的变成双页 |
| 「不生效」的来源 | ❌ harness 快照 | `snapshot()` 闭包捕获了首次组合的 `effectiveReadingMode` |

## 二、三行探针（码匠要的判据）

`ReaderScreen` 里每 2 秒打一行，四路并排：

```
READER-MODE: state=WEBTOON raw=4 stored=4 flow=4 webtoon=false settings=213885668
# 写 readingMode=6 之后（200ms 内）
READER-MODE: state=TWO_PAGE raw=6 stored=6 flow=6 webtoon=false settings=213885668
```

- `state`：Composable 里 `collectAsState { resolveReadingMode(it, webtoon) }` 的值；
- `raw`：同一个 pref 用**不带 transform** 的 `collectAsState()` 再订阅一次（对照）；
- `stored`：`runBlocking { snapshot() }` 读盘；
- `flow`：另起一个 `valueFlow()` 订阅记下的最后一个值。

四路一起变，所以「写入 / 订阅 / 组合」三段都通。

截图佐证：同一时刻画面从条漫变双页（`out/m1/mode-two-page.png`），底栏点「条漫」后画面回到条漫（`out/m1/mode-webtoon.png`）。

## 三、错在哪

`ReaderHarness.Handle` 是在 `DisposableEffect(pageLoader)` 里创建的，`snapshot()` 里写了：

```kotlin
readingMode = effectiveReadingMode.name   // ← 普通 val，闭包把首次组合的值固化了
```

`effectiveReadingMode` 每次重组都会重算，但 handle 只在 `pageLoader` 变化时重建，
所以它一直返回**第一次进阅读器时**的模式。切模式后画面变了、`state` 变了，快照不变。

同一个坑还有 `screenCount`（`twoPage?.screenCount`，`twoPage` 也是 remember 出来的普通 val）。

修法：

- `readingMode` 改成 `rememberUpdatedState(effectiveReadingMode).value`；
- `screenCount` / `lastScreen` 改用 `pagerState.pageCount`（pager 的页数就是当前的屏数/页数，天然实时）。

修完 `state` 和画面同步：

```
MODE 6 -> 6
STATE ... screen=2/2 mode=TWO_PAGE     ← 双页
MODE 4 -> 4
STATE ... screen=2/3 mode=WEBTOON      ← 条漫，立即
```

底栏真实点击路径（不是 harness 写设置）：点「阅读模式」→「条漫」→ 画面变条漫、`state=WEBTOON`。

## 四、前一轮四条线索的结论（保留，仍有参考价值）

1. **fire-and-forget 写入没落盘？** 不成立：mtime 会更新，重启后读回新值。
2. **多个 DataStore 文件？** 只有一个主文件 + `Remembered.preferences_pb`；`shared_prefs/` 里没有残留迁移。
3. **条漫本选双页本来就不该生效？** 不适用：夹具 `webtoon=false`。
4. **日志取的是 effectiveReadingMode？** 取的是 `readingMode` 本身；问题不在字段，在快照对象。

## 五、教训（写进组内规范前先记这）

「工具报的旧值」和「功能不生效」在日志里长得一模一样。可观测性通道自己也要有对照：

- 快照里凡是**普通 val**（`remember` 出来的、组合时算出来的），闭包捕获的都是旧值；
  要实时就得 `rememberUpdatedState`，或者直接读 State 源（`pagerState.pageCount` 这种）。
- 三路对照（Composable 值 / 读盘值 / 独立订阅值）是判「写入 / 订阅 / 组合」三段哪一段坏了的最快办法，
  比反复装包试快得多。

## 六、现在的状态

- `ReaderModeSetting`（底栏面板）、`ReaderScreen` 都遵循同一套 `collectAsState`，行为一致；
- 探针保留（2 秒一行），以后再遇到「设置没生效」先抓这一行，别先怀疑产品代码；
- 没有产品行为改动：**改模式即时生效，本来就是**。
