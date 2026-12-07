# iOS：阅读器缩放手势

对齐书虫在 5560 上验过的 Android 手势矩阵（`feat/reader-gesture-matrix`，`0aacb7b`）。

## 1. iOS 原来有没有

**一点都没有**。iOS 的阅读器是「一个 `HorizontalPager`，每页一个 `ReaderPageView`」，
`ReaderScreen` 只手势只有一个 `detectTapGestures`（点按区域 / 菜单），没有：
双击缩放、双指捏合、缩放后平移；缩放状态自然也就无所谓「每页一份」。

所以这一轮是从零实现最小可用。

## 2. 判据放在 core（和 Android 同口径）

`core/common/.../reader/PageZoom.kt`：

```kotlin
data class PageZoom(scale, offsetX, offsetY)          // 1x..4x，offset 是相对居中的平移
object PageZoomRules {
    clampScale(v)                                      // 1..4
    maxOffset(scale, viewport)                         // (scale-1)/2 * viewport
    apply(current, panX, panY, zoomChange, w, h)       // 夹比例 + 夹平移 + 缩回 1 时归零
    doubleTap(current)                                 // 1x ↔ 2.5x
    suppressesPageTurn(current)                        // 缩放态一律不翻页（含拖到边界）
    reset()
}
```

`PageZoomTest` 10 条（`core:common` host 测试，本机能跑）：比例上下限、放大后平移夹在边界、
拖到边界继续拖、缩回 1 时平移归零、未缩放时的拖动不产生位移、双击 1 ↔ 2.5 往返、
缩放态抑制翻页（含边界处）、复位、`maxOffset` 在未缩放时为 0。

## 3. iOS 侧怎么接

| 手势 | 做法 |
| --- | --- |
| 双击 | 加在**同一个** `detectTapGestures` 里（`onDoubleTap` 和 `onTap` 同一条检测器），避免双击顺带触发一次翻页；只在「横向 + 单页」时接管，其它模式传 null —— 单击就没有双击等待的延迟 |
| 捏合 | `Modifier.pageZoomGestures(pageZoom)`，自己写 `awaitEachGesture`（原因见下） |
| 缩放中拖动 | 同一个手势循环里的 `calculatePan` → 平移；同时把 pager 的 `userScrollEnabled` 关掉 |
| 缩放中单点 | 出/收菜单，**不翻页**（和 Android 手势矩阵同一条：缩放中单点中心 = 出菜单、点边不翻页） |
| 翻页/切话复位 | `remember(pagerState.currentPage, pages)` 持有缩放态：页号变、或整本 `pages` 变（切话）就重新 remember，新页一定是 1f |

**为什么不用现成的 `detectTransformGestures`**：那个 API 一旦识别出手势就无条件 `consume()`，
单指拖动也会被吃掉，横向 pager 再也翻不了页。自己写循环后只在两种情况消费事件：

1. 真的在捏合（`zoomChange != 1f`）；
2. 已经处于缩放态（这时单指拖动是平移）。

其余情况一个字都不消费，翻页手势原样交给 pager。拖到边界继续拖**仍然消费**——
「到边不误翻页」和 `suppressesPageTurn` 同口径。

## 4. 冒烟怎么验（双击那条链）

真双指捏合没法注入（Android 那边也是靠 `sendevent`，iOS 模拟器没有对等物），
所以冒烟只验「双击 → 缩放态 → 翻页 → 复位」：

| 路由 | 干什么 |
| --- | --- |
| `reader-zoom` | 打开下载目录里那本的第 1 页 → 2s 模拟双击（走 `PageZoomRules.doubleTap`）→ 2.5s 后 `turn(1)` |

判据是日志两行 + 两张连拍截图（`zoom_seq` 一次 launch 拍两张）。

实测（[run 47828325313](https://github.com/NanMuFengtai/ehviewer-pro-apk/actions/runs/47828325313) SUCCESS，
64 条路由 `ALIVE=64 / GONE=0 / UNKNOWN=0`，产物 `out/zoom/`）：

```
[smoke] zoom route pages=6
[zoom] page=0 scale=1.0 offset=0            # 进阅读器：未缩放
[zoom] smoke double-tap page=0 scale=2.5    # 双击 → 2.5x
[zoom] page=1 scale=1.0 offset=0            # 翻页后：新页复位
```

| 截图 | 内容 |
| --- | --- |
| `out/zoom/reader-zoom-in.png` | 1/6，同一张图铺满整屏（无黑边、可见被放大裁切） |
| `out/zoom/reader-zoom-reset.png` | 2/6，同一视角恢复成 Fit（上下有黑边） |

两张是同一个进程里隔 5 秒连拍的，所以「放大」和「复位」不是两次启动的偶然差别。

## 5. 已知限制

- **捏合只能手测**：模拟器没有双指注入，代码路径（`calculateZoom` + `apply`）由 core 单测覆盖，
  真机行为要等有人上手试。这条和 Android 那边的结论一致（书虫也没用 adb 造出真捏合）。
- **只做单页横向**：纵向条漫没有「一页」的概念，双页一屏两页的缩放归属也没定（按屏还是按页），
  这一版明确不接管，行为和老版本一致。
- 双击是**居中**放大到 2.5x，不是「往双击的那个点放大」。Android 那边也没按点缩放，先对齐这个。
