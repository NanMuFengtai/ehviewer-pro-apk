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
data class ZoomOwner(screen, pages)                    // 缩放按屏归属（双页两页共用）
fun zoomOwnerOf(pager, page): ZoomOwner
fun isHorizontalPan(panX, panY): Boolean               // 条漫：横向才平移，上下让给滚动
```

`PageZoomTest` 15 条（`core:common` host 测试，本机能跑）：比例上下限、放大后平移夹在边界、
拖到边界继续拖、缩回 1 时平移归零、未缩放时的拖动不产生位移、双击 1 ↔ 2.5 往返、
缩放态抑制翻页（含边界处）、复位、`maxOffset` 在未缩放时为 0；
加上双页归属 4 条（同屏两页同一份、封面独占、单页模式、不 coverAlone 配对）和条漫横竖判定 4 条。

## 3. iOS 侧怎么接

| 手势 | 做法 |
| --- | --- |
| 双击 | 加在**同一个** `detectTapGestures` 里（`onDoubleTap` 和 `onTap` 同一条检测器），避免双击顺带触发一次翻页 |
| 捏合 | `Modifier.pageZoomGestures(pageZoom)`，自己写 `awaitEachGesture`（原因见下） |
| 缩放中拖动 | 同一个手势循环里的 `calculatePan` → 平移；同时把 pager 的 `userScrollEnabled` 关掉 |
| 缩放中单点 | 出/收菜单，**不翻页**（和 Android 手势矩阵同一条：缩放中单点中心 = 出菜单、点边不翻页） |
| 翻页/切话复位 | `remember(zoomKey, pages)`：横向时 `zoomKey` 是屏号（换屏/切话就复位），纵向条漫固定 `-1`（整根一份，不跟着滚动位置重置） |

**为什么不用现成的 `detectTransformGestures`**：那个 API 一旦识别出手势就无条件 `consume()`，
单指拖动也会被吃掉，横向 pager 再也翻不了页。自己写循环后只在两种情况消费事件：

1. 真的在捏合（`zoomChange != 1f`）；
2. 已经处于缩放态（这时单指拖动是平移）。

其余情况一个字都不消费，翻页手势原样交给 pager。拖到边界继续拖**仍然消费**——
「到边不误翻页」和 `suppressesPageTurn` 同口径。

## 4. 双页：按屏，不按页

**规则**：一屏放几张图，缩放态就归那一屏，两页共用一份。理由是各缩各的会出现「撕裂」——
同一屏里两张图边界对不上、拖动时一张动一张不动，看着像坏了。

core 里的落点（`PageZoom.kt`）：

```kotlin
data class ZoomOwner(screen: Int, pages: List<Int>)   // pagesPerScreen = pages.size
fun zoomOwnerOf(pager: TwoPagePager?, page: Int): ZoomOwner
```

- `pager == null`（单页模式）：一页一屏，`screen == page`；
- coverAlone：`0:[0] 1:[1,2] 2:[3,4]`，页 1 和页 2 返回**同一个** `ZoomOwner(screen=1, pages=[1,2])`；
- 不 coverAlone：`0:[0,1]`，页 0 和页 1 同屏。

iOS 侧 `TwoPagePagerView` 把 `graphicsLayer` 和手势都挂在**整屏的 `Row`** 上（不是每页的 `Box`），
所以两页是一起放大、一起平移的。冒烟 `reader-zoom-2page` 落在第 2 屏（两页）双击验证。

`PageZoomTest` 补 4 条：同屏两页归属相同、封面屏只有 1 页、单页模式每页各自、不 coverAlone 时从 0 开始配对。

## 5. 条漫：能缩放，但上下照样能滚

条漫是一根长条（`LazyColumn`），如果照搬「缩放态吃掉所有拖动」，缩放后上下拖就卡住了。

做法：`pageZoomGestures(zoom, vertical = true)` 里**只有横向分量占优的拖动才消费**，
上下拖动一个字节都不消费，直接交给 `LazyColumn` 滚；纵向平移量恒为 0（上下是滚动，不是挪内容）。

判据在 core：`isHorizontalPan(panX, panY) = abs(panX) > abs(panY)`（45° 打平让给滚动），
`PageZoomTest` 4 条。缩放态在纵向模式下是**整根一份**（`zoomKey = -1`），不因为滚到下一页就复位。

冒烟 `reader-zoom-vertical`：双击放大 → 故意 `animateScrollToItem(+2)` → 日志里 `firstVisibleItemIndex` 必须真的变了。

## 6. 冒烟怎么验（双击那条链）

真双指捏合没法注入（Android 那边也是靠 `sendevent`，iOS 模拟器没有对等物），
所以冒烟只验「双击 → 缩放态 → 翻页 → 复位」：

| 路由 | 干什么 |
| --- | --- |
| `reader-zoom` | 单页：第 1 页 → 2s 双击 → 2.5s 后 `turn(1)` |
| `reader-zoom-2page` | 双页：落在第 2 屏（两页那屏）→ 双击 → 2.5s 后翻屏 |
| `reader-zoom-vertical` | 条漫：第 1 页 → 双击 → 1.5s 后 `animateScrollToItem(+2)`（验缩放后还能滚） |

判据是日志两行 + 两张连拍截图（`zoom_seq` 一次 launch 拍两张）。

实测（[run 47852237225](https://github.com/NanMuFengtai/ehviewer-pro-apk/actions/runs/47852237225) SUCCESS，
66 条路由 `ALIVE=66 / GONE=0 / UNKNOWN=0`，产物 `out/zoom2/`；上一轮单页的结果在 `out/zoom/`）：

```
# 单页
[zoom] page=0 scale=1.0 offset=0
[zoom] smoke double-tap page=0 scale=2.5
[zoom] page=1 scale=1.0 offset=0            # 翻页后复位

# 双页（这里的 page= 是**屏号**，两页共一屏）
[smoke] zoom route=reader-zoom-2page pages=6 start=1
[zoom] page=1 scale=1.0 offset=0
[zoom] smoke double-tap page=1 scale=2.5
[zoom] page=2 scale=1.0 offset=0            # 翻屏后复位

# 条漫（缩放后还能滚，且不被复位）
[smoke] zoom route=reader-zoom-vertical pages=6 start=0
[zoom] smoke double-tap page=0 scale=2.5
[zoom] vertical scroll 0 -> 2 scale=2.5
```

| 截图 | 内容 |
| --- | --- |
| `out/zoom/reader-zoom-in.png` | 单页 1/6，同一张图铺满整屏（被放大裁切） |
| `out/zoom/reader-zoom-reset.png` | 单页 2/6，恢复 Fit（上下有黑边） |
| `out/zoom2/reader-zoom-2page-in.png` | 双页 2/6：两页作为一屏一起放大，中间那条分割线仍在正中（没有撕裂） |
| `out/zoom2/reader-zoom-2page-reset.png` | 翻到下一屏后恢复 Fit |
| `out/zoom2/reader-zoom-vertical-in.png` | 条漫双击后放大 |
| `out/zoom2/reader-zoom-vertical-scroll.png` | 同一进程里往下滚两页后的画面：3/6、缩放态仍在（`scale=2.5`） |

两张是同一个进程里隔 5 秒连拍的，所以「放大」和「复位」不是两次启动的偶然差别。

## 7. 已知限制

- **捏合只能手测**：模拟器没有双指注入，代码路径（`calculateZoom` + `apply`）由 core 单测覆盖，
  真机行为要等有人上手试。这条和 Android 那边的结论一致（书虫也没用 adb 造出真捏合）。
- 双页只做「整屏一起缩放」，不做「一页单独缩放」——这是刻意的（见 §4）。
- 条漫的纵向缩放是「每张图各自按自身中心放大」，不是把整根长条当成一张画布；滚动位置不受影响。
- 双击是**居中**放大到 2.5x，不是「往双击的那个点放大」。Android 那边也没按点缩放，先对齐这个。
