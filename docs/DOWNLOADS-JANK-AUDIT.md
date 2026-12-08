# 下载页规模与卡顿：第二轮（定位 + 一处优化 + 筛选矩阵）

分支 `feat/downloads-scale-audit`，第二轮在 `bf2a2b7` 之后。

第一轮交付了「100 本时进入 3.15s、滚动三屏 91.67% janky」的基线，这一轮的任务是定位这个 91.67% 到底卡在哪。

**结论先说：它不是下载页的问题，是测量环境的下限。** 下面全部是实测数据。

## 一、先说测量方法为什么换了

第一轮用 `dumpsys gfxinfo` 取帧统计。这一轮同样的命令在这台机器上恒定返回：

```
Total frames rendered: 0
Janky frames: 0 (0.00%)
Stats since: 173886562572400ns   ← 从 App 启动到现在没变过
```

换了三种替代都不行：

| 方法 | 结果 |
|---|---|
| `simpleperf record -p <pid> -f 1000 --duration 16` | 只收到 193 个样本，全是 `read_hpet` / `__do_softirq` 这类内核时钟开销 |
| `atrace -c --async_dump -t 5 gfx view` | `entries-in-buffer 0/0`，滚动期间也抓不到 slice |
| `dumpsys SurfaceFlinger --latency <layer>` | BLAST 层拿不到有效帧（有效帧只出现在旧进程的层上，且清空后不再累积） |

根因是这台模拟器 `ro.hardware.egl=emulation`（软件渲染），HWUI 的帧 profiler 不工作。

所以改成**在 App 内自己量**：在下载页挂一个 `Choreographer.postFrameCallback` 循环，记录相邻回调的间隔。用 Choreographer 而不是 Compose 的 `withFrameNanos`，因为后者会保持 Compose 的帧请求、静止时也逼着每帧重绘，测出来的不是真实负载（第一版就是这么错的，见 §2 的对照）。

## 二、探针数据：到底是不是重组风暴

探针记四个数（滚动三屏，6 次 swipe，100 本）：

| 计数 | 滚动前三屏 | 滚动三屏后 | 增量 |
|---|---|---|---|
| 卡片组合次数 | 0 | 22–23 | **22–23** |
| 章节读盘（`DownloadChapters.of`） | 6 | 28–29 | **22–23** |
| 读进度 Room flow | 0 | 0 | 0（`showProgress` 默认关，这条根本不走） |
| `collectDownloadState` 调用 | 0 | 22–23 | 22–23 |
| `updatedDownloadInfo` 调用 | 0 | 22–23 | 22–23 |

**滚动三屏只组合了 22 张卡片**（一屏约 6 张，滚三屏本该新进 18 张左右）。如果是「重组风暴」，这个数会是几百到上千。

卡片的组合开销和它进屏幕的次数同阶，没有额外放大。

## 三、帧数据：滚动和不滚动几乎一样

同一个探针，同一台机，先静止 8 秒再滚动 6 次：

| 状态 | 帧数 | janky | p50 | p90 |
|---|---|---|---|---|
| **静止不动** | 502 | **87.0%** | 16ms | 33ms |
| 滚动六次 | 976 | **81.3%** | 16ms | 33ms |

再加一组（另一轮取样）：

| 状态 | janky |
|---|---|
| 静止 | 89.4% |
| 滚动 | 79.1% → 80.2% |

**滚动比静止还低。** 静止不动的时候就已经有 87% 的帧间隔超过 25ms（1.5 个 16.67ms 周期）。

p50 稳定在 16ms、p90 稳定在 33ms，是典型的「每两帧掉一帧」—— 软件渲染一帧要 25~33ms，跟列表里有什么、滚动不滚动无关。

这台宿主机同时开着 5554 / 5556 / 5558 / 5560 四个模拟器，CPU 也是分着的。

### 对第一轮结论的更正

> 第一轮写的「滚动三屏 24 帧里 22 帧 janky（91.67%），50 分位 121ms / 90 分位 350ms」

这个数字**不能用来判断下载页的滚动体验**。它是这台模拟器在软件渲染 + 四开模拟器下的帧节奏；同一套探针在任何页面都会给出 80%~90%。第一轮把它当成「下载页规模问题」是误判，这轮更正。

要在帧率上拿真数字，得换一台有 GPU 加速的模拟器或真机。这轮做不到。

## 四、这轮改了什么

### 1. 章节摘要短 TTL 缓存（`DownloadChapters.of`）

卡片滚出屏幕会被销毁，滚回来重新组合又是一次 `produceState` → 又读一遍 `pages.json`。上面实测滚动三屏 28 次读盘，可见卡片只有 22 张。

加了进程级 3 秒 TTL 缓存（`ConcurrentHashMap<Path, Cached>`）：

- 一次连续滚动（< 3 秒）内，同一目录只读一次；
- 外部改动（删话、补页数）最迟 3 秒后生效 —— 删话要先进详情页操作，回到下载页时早过了 3 秒；
- 另外暴露了 `invalidate(dir)`，需要立刻失效的路径可以主动调。

**这个改动没有设备前后数字。** 我的夹具（`seedDownloads`）只写库不落目录，`read()` 第一步 `io.isDirectory(root)` 就返回 false，读盘成本接近零，所以「28 次 → 几次」在这种夹具上测不出差别。要验它得先给 seed 造几十个「两话 + 每话 pages.json」的真目录，这轮没做。

### 2. `seedDownloads` 支持多标签 / 多站点

```
-e labels 默认,标签A,标签B   按序号轮转
-e sites eh,hitomi           按序号轮转
```

单值写法（`-e label` / `-e site`）保持兼容。

**顺手补了个坑**：下载表的 `LABEL` 列有外键指向 `DownloadLabel`，标签不在表里时整条 insert 被拒，报的是 `FOREIGN KEY constraint failed`，完全看不出跟标签有关。现在 seed 会先把标签补进 `DownloadLabel` 表。

**多站点 seed 这条走不通**：`DownloadEntity` 是 **GID 单列主键**，外键也只引用 GID 一列，而画廊表是 (site, gid)。两个站点共用 `990000..990099` 这段 gid 时 insert 直接失败。要验多站点得给每个站点分配不同的 gid 区间，这轮没做；而且「同一个 gid 在两个站点都有」本身是个值得单独查的设计问题（下载表会不会互相覆盖），留个记录。

### 3. 筛选矩阵单测（`DownloadsFilterMatrixTest`，11 条）

设备上逐项点太慢（这台一白屏就白测），所以把可判定的部分放单测，`take` 和 `SortMode.comparator` 都是纯函数：

| 用例 | 覆盖 |
|---|---|
| `customModeFiltersByLabel` | 三个标签各自只命中自己；空标签 = 全部 |
| `artistModeFiltersByArtist` | 画师命中；null = 「没有画师」桶；空 = 全部 |
| `stateFilter` | -1 全部；指定状态只留同状态 |
| `keywordMatchesTitleJpnAndTags` | 标题 / 日文标题 / 标签三路；大小写不敏感；空关键词不过滤 |
| `allConditionsCombine` | 标签 + 状态 + 关键词同时生效 |
| `sortModesOrder` | 时间、gid、页数 各正倒序（6 种） |
| `pagesSortBreaksTieByTimeDesc` | 页数相同按时间倒序 |
| `sortFlagRoundTrip` | 8 种 SortMode 与 flag 往返一致 |
| `groupByLabelKeepsInnerOrder` | 分组模式保留组内排序 |
| `customAndArtistAreNotInterchangeable` | CUSTOM 比标签、ARTIST 比画师，不能弄反 |

**TITLE 排序没进单测**：`EhUtils.getSuitableTitle` 初始化要 Android 资源，JVM 里直接 `ExceptionInInitializerError`。这两种只能在设备上验。

## 五、设备实测（5560，100 本）

灌数据：

```
adb shell am instrument -w \
  -e class com.hippo.ehviewer.db.DatabaseHarnessTest#seedDownloads \
  -e count 100 -e labels 默认,标签A,标签B moe.tarsin.ehviewer.pro.debug.test/androidx.test.runner.AndroidJUnitRunner
```

播下去以后下载页侧边栏（三个点 → 下载标签）读到：

```
全部     [101]
默认     [0]     ← 库里原有的空标签
默认     [35]    ← seed 的那 34 本 + 1 本真实下载
标签A    [33]
标签B    [33]
```

35 + 33 + 33 = 101，与「全部」一致；「默认」出现两行是我这轮反复 seed 留下的同名标签（id 不同），是夹具脏，不是产品问题。

点「标签A」之后列表里可见：

```
规模测试 92 | 规模测试 89 | 规模测试 86 | 规模测试 83 | 规模测试 80
```

步长 3，和 seed 规则 `i % 3 == 1` 完全对应。

抽屉徽标 `100` 与列表一致（第一轮验过，这轮复现）。

**没验成的**：排序（TITLE 两种）、搜索、画师筛选、多选态。「继续阅读」FAB 挡住排序入口，点右下角直接进了阅读器；搜索栏要下拉露出，这轮没摸到。这些只有单测，设备上没有逐项点。

## 六、第二轮补充：换一台空闲模拟器，结论完全反转

上一节说「软件渲染下静止也 87% janky，不能当判据」。这个说法**只对四开模拟器的宿主机成立**。换一台空闲的模拟器，同一份代码、同样 `ro.hardware.egl=emulation`，数字是：

| 状态 | frames | janky | jankyPct | p50 | p90 | max |
|---|---|---|---|---|---|---|
| 静止 10 秒 | 1756 | 4 | **0.2%** | 16ms | **16ms** | 466ms |
| 滚动三屏 | 2000 | 37 | **1.8%** | 16ms | **16ms** | 99ms |

滚动三屏的卡片组合是 25 次，和上一台测到的 22–23 次同量级。

**所以：下载页滚动本来就没有卡顿问题**。之前那台的 87% 是 5554/5556/5558/5560 四个模拟器同时抢 CPU 的结果，`p90` 从 16ms 涨到 33ms 正是排队等不到下一个 vsync 的表现。

对码匠给的验收目标：**janky < 20% → 实测 1.8%，达标**；**进入 < 1.5s → 实测 0.75s / 1.39s（两次，含 adb 注入），达标**（上一轮四开环境下是 3.15s）。

### 进入耗时

```
tap 1796718713322 → DOWNLOAD-PAGE: first composition 16:31:54.709   = 1387ms
tap 1796718734801 → DOWNLOAD-PAGE: first composition 16:32:15.547   =  746ms
```

含 `adb shell input tap` 的注入开销，取两次的较小值 **0.75s** 当基线。

### GPU 加速这条路走不通（六种都试了）

宿主有两块卡（NVIDIA RTX 2050 / Intel Iris Xe），emulator 自检 `hasSufficientHwGpu: Ok`，但 Guest 侧始终是软件渲染：

| 尝试 | 结果 |
|---|---|
| `-gpu host`（`qa-20261206`） | 同 AVD 已被占用，起不来 |
| `-gpu host -read-only` | 同上，「Another emulator instance is running」 |
| `-gpu host`（`shubook`） | `Unknown AVD name`——那个 AVD 在别的 `ANDROID_AVD_HOME` 下 |
| `-gpu host -feature -Vulkan`（复制出的 `gputest`） | 起来了，但 `ro.hardware.egl` 仍是 `emulation` |
| 去掉 `-no-window` 再试 | 一样是 `emulation` |
| `-gpu angle_indirect` | 版本不支持，回落 `auto` |

`gputest` 是我用 `cp -r m3export.avd gputest.avd` + 改 ini 造出来的独立 AVD，免得和别人的机位抢同一个 AVD。

结论：**这台机器 / 这个 emulator 版本（37.3.10）在这个环境下拿不到宿主 GPU**。要 GPU 数据只能换机器或真机。

但上面那张表说明：**软件渲染本身不是瓶颈**，只要不给它四个模拟器的负载，它就能跑满 60fps。所以 GPU 拿不到也不影响下载页的结论。

### 打点代码留在了产品里

`com.hippo.ehviewer.util.FrameJankProbe`：

- 在 `DownloadsScreen` 挂一次 `LaunchedEffect { FrameJankProbe.enabled = BuildConfig.DEBUG; FrameJankProbe.run() }`，离开页面自动停；
- 用 `Choreographer.postFrameCallback` 记相邻回调间隔，每 2 秒打一行 `FRAME-PROBE: tick cardComp=N chapterRead=N | frames=… jankyPct=… p50=… p90=…`；
- 只在 debug 包跑（`enabled` 默认 false）。

**一个坑**：`enabled` 用普通 `var` 时，主线程写、IO 线程读会看到旧值 false，导致 `chapterRead` 恒为 0——看起来像「章节缓存全部命中」，其实是根本没计数。已加 `@Volatile`。

### 这轮设备验证的边界

验到：

- 搜索：点顶栏标题展开搜索栏 → 输入 `99` → 列表只剩「规模测试 99」1 本，命中正确。
- 标签筛选与计数（上一轮）：全部 101 / 默认 35 / 标签A 33 / 标签B 33；点标签A 后列表步长 3。

没验到（如实记）：

- 搜索清空后恢复 100 本：点清空按钮时列表已收起搜索栏，点到了顶栏「下载标签」菜单。
- 多选态下切筛选的 `retain`：长按没进选择态（这台新 AVD 上中文标题区的长按没触发，`DownloadSelection` 日志也没出来），没继续硬试。
- 四种排序切换：FAB 那个位置是「继续阅读」，直接进了阅读器；排序入口在展开的 FAB 列里，没摸到。

这三条都有单测覆盖逻辑层（`DownloadsFilterMatrixTest`、`DownloadSelectionState`），缺的是「界面操作真的走到那条逻辑」的证据。

## 七、下一步

1. **验章节缓存**：给 `seedDownloads` 造真目录（两话 × pages.json），再量滚动三屏的读盘次数（现在的夹具没有目录，`read()` 秒返回，测不出缓存收益）。
2. **多站点夹具**：按站点分配不同 gid 区间；`DownloadEntity` GID 单列主键在「两个站点同 gid」时会不会互相覆盖，已把证据转给仓库。
3. 搜索清空恢复、多选态 `retain`、四种排序的设备验证（这三条只有单测）。
4. 要 GPU 真数据，换机器或真机；本机软件渲染 + 四开时任何页面静止都 ≥80%，那种数字不能当回归判据。

