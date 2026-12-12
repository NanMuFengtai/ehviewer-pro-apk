# 六站连页滑切规范（PAGER-SOURCES）

> 2026-12-12。依据用户原话：「六个站要连在一起」「点上面的标签也是滑过去，不是新开一页」「往下滑时标签条不许钉在原地」。
> 落地文件：新建 `ui/screen/SourcePagerScreen.kt`；改造 `ui/MainActivity.kt:708-738`（抽屉里按源渲染列表的整块删除）、`ui/screen/SearchBarScreen.kt:215-286`（顶部折叠区）。
> 与 `IA-UNIFIED.md` 的关系：§1.2「抽屉内源胶囊」**作废**——切源统一由本文件的顶部标签条承担（见 `DRAWER-FINAL.md`）。

---

## 1. 容器

| 项 | 值 |
|---|---|
| 组件 | `HorizontalPager(state, count = 6, beyondViewportPageCount = 1)` |
| 页序 | 固定：E → nhentai → hitomi → 绅士 → 哔咔 → 禁漫（与 `Sites.all` 一致） |
| 每页内容 | 该源现有的列表页 Composable（`GalleryListScreen` / `NhentaiListScreen` / …），改成**可嵌入的 page body**，不再自带 Scaffold/顶栏 |
| 页背景 | 每页 `Modifier.background(surface)` 不透明。**不许半透明**：pager 两页天然并排，一透明就叠成白雾 |
| 过渡 | 纯位移，不做 fade、不做 scale、不做模糊 |

## 2. 切换动画

| 场景 | 参数 |
|---|---|
| 手指跟手拖动 | pager 原生 1:1 跟手，无额外动画 |
| 松手吸附 | `PagerDefaults.flingBehavior()`，`snapPositionalThreshold = 0.33f`，`snapVelocityThreshold = 400.dp` |
| 点标签（相邻站） | `animateScrollToPage(page, tween(280, CubicBezierEasing(0.2f,0f,0f,1f)))` |
| 点标签（跨 ≥2 站） | `animateScrollToPage(page, tween(380, 同上))`——一屏一页，跨三站以上用 280 会像瞬移，380 能看清是「滑过去」 |
| 边界 | 首/末页 `overscrollEffect = null`，不做回弹、不出边缘光 |
| 正常阅读器返回等 | 不触发换站 |

## 3. 顶部标签条

| 项 | 值 |
|---|---|
| 高 | 48dp；六个 tab 等宽（`weight(1f)`），文字居中 |
| 文字 | 14sp / Medium / 字距 0.2；未选 `onSurfaceVariant`，选中 `onColor`（该源色上的深字） |
| 指示器 | 选中 tab 整块底 = 该源色，圆角 14dp，左右内缩 4dp；用 `pager.currentPageOffsetFraction` 插值出「半滑」状态：指示块宽度跟随位移在相邻 tab 之间过渡，不做独立弹簧 |
| 指示器动效 | 跟手（随 offset 直接算），点标签时由 pager 动画带着走，**不额外叠动画**（两套动画会互相打架） |
| 未选 tab 底 | 透明；按下时 `surfaceVariant` 110ms，无 ripple |
| 切源时 | 标签条本身不动、不淡入淡出、不重建 |

## 4. 折叠：标签条随搜索条一起收起

| 项 | 值 |
|---|---|
| 折叠区总高 | 搜索条 56dp + 标签条 48dp = 104dp（+ 状态栏 insets） |
| 收起触发 | 列表向下滚动累计 > 8dp |
| 展开触发 | 向上滚动累计 > 24dp（比收起迟钝，防抖） |
| 收起量 | `translationY = -104dp`（整体上移，不含状态栏），同时 `alpha` 保持 1——**只位移，不淡出** |
| 动画 | `animateFloatAsState(tween(160, CubicBezierEasing(0.05f,0.7f,0.1f,1f)))`，不用弹簧 |
| 收起后 | 顶部保留状态栏下方 8dp 空隙，列表内容不被刘海遮住 |
| 禁止 | 标签条单独钉住（现在的 bug）、搜索条收而标签不收、收起时出现阴影投影 |

## 5. 每页状态记忆

| 状态 | 存法 |
|---|---|
| 滚动位置 | 每源一个 `LazyGridState`，`rememberSaveable(siteKey, saver = LazyGridState.Saver)` |
| 已加载列表 | ViewModel 内 `Map<Int, List<Gallery>>`，切回不重载（30 分钟内有效，超过按内存策略丢） |
| 搜索词 / 筛选项 | 每源一份 `rememberSaveable`，切回保留 |
| 首屏策略 | 只加载当前页；相邻页在空闲时预取第一页（`beyondViewportPageCount = 1` 已满足） |
| 切源后落点 | 回到该源**上次停留的页内位置**（不是顶部）——这同时修掉 `UX-AUDIT.md` 第 2 条 |

## 6. 手势冲突（必须先定，否则做出来会打架）

| 冲突 | 处理 |
|---|---|
| 横向滑动 = 换站 ↔ 行左滑 = 快捷操作条 | **行内左滑取消，改为长按 400ms 唤出 `QuickActionBar`**（`HapticFeedback.Medium`）。两种横滑不能共存，用户左右一划要么翻站要么出条，永远猜错。此条覆盖 `IA-UNIFIED.md §4.4` |
| 顶部标签条横滑 | 标签条区域不响应翻页手势（`pointerInput` 消费点击，不消费拖动）；翻页只在内容区 |
| 阅读器/详情页 | pager 只包列表页，不进阅读器与详情 |

## 7. 验收点

1. 在 E 站列表横向左滑一次 → 到 nhentai，**不出现白叠层、不闪一下**；再右滑回 E 站。
2. 点顶部「禁」标签 → 从 E 滑到禁漫，屏幕上是连续位移（不是整页替换），时长约 380ms。
3. 每站列表各滚到第 5 屏 → 切走再切回 → 仍停在第 5 屏，且不重新请求第一页（logcat 无第二次 `ON-REFRESH`）。
4. 在 E 站列表快速下滑 → 搜索条与标签条一起上移收走；回滑 24dp 以上，两者一起回来，无阴影。
5. 长按任意一行 400ms → 当前页弹出快捷条，且不触发翻站。
6. 首/末页继续外滑 → 无回弹光、无白底露出。
