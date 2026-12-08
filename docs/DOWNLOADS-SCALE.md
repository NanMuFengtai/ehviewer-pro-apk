# 下载页规模与筛选回归（2026-12-08）

下载页是唯一「条目会无限增长」的页面，之前只在 2 本数据下验过。这轮灌 100 本测规模。

## 灌数据工具

`DatabaseHarnessTest` 加了两个入口（只写库、不落真文件）：

```
R=moe.tarsin.ehviewer.pro.debug.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e class com.hippo.ehviewer.db.DatabaseHarnessTest#seedDownloads \
  -e count 100 -e label 默认 -e site eh $R
adb shell am instrument -w -e class com.hippo.ehviewer.db.DatabaseHarnessTest#clearSeeded \
  -e count 100 $R
```

gid 区间 `990000..990099`，标题「规模测试 N」、画师 `画师0..6`、标签 `标签0..4`、页数 20..29，
时间戳递增（方便验排序）。灌完要重启 App：`DownloadManager.allInfoList` 是进程启动时读一次的。

## 基线（100 本）

| 指标 | 数值 |
|---|---|
| 进入下载页（点击抽屉 → 第一次组合） | **3.15 s** |
| 滚动三屏的帧统计 | 24 帧里 **22 帧 janky（91.67%）** |
| 帧耗时 | 50 分位 121 ms / 90 分位 350 ms / 99 分位 700 ms |
| 抽屉计数 | `100` ✅（与列表条数一致） |
| 列表标题 | 「下载 - 全部」✅ |

进入耗时的测法：`DownloadsScreen` 首次组合打一行 `DOWNLOAD-PAGE: first composition`，
用设备时间戳和点击时刻相减（含 adb 注入和导航动画开销，量级参考）。打点保留在代码里。

## 结论

**规模上能用，但滚动明显卡。** 91.67% 的帧是 janky、50 分位 121ms，已经超出「流畅」的范围。
这轮没有定位到根因（没接 Profiler），只排除了两个：

- `DownloadChapters.of(info)` 是 `withContext(Dispatchers.IO)`，不在主线程读 `pages.json`；
- 章节摘要走 `produceState`，按 `(site, gid, dirname, state, pagesNow)` 键控，不随每帧重算。

可疑项（下一轮用 Profiler 验）：100 张卡片的缩略图解码与布局同时进场、每张卡片各起一个
`produceState` + `collectDownloadState` 的组合开销。**没有改动代码**——没数据不动。

## 没做完的

筛选矩阵（全部/标签/画师 × 有无进行中任务 × 多选态）、搜索（命中/清空/删除同步）、
排序（默认/时间/名称/大小）这三块**只有代码审查，没有设备逐项实测**：
100 本全是同一个标签和站点，筛「默认」筛不出差异；要测需要灌多标签多站点的数据，时间不够。

现成的验证思路（下轮直接接着做）：`seedDownloads` 加 `-e labels 默认,标签A,标签B` 参数，
让 100 本分布到不同标签上，再逐项筛。

## 清理

测完已 `clearSeeded`（`CLEAR seeded=100`），设备恢复成原来的两本真实下载。
