package com.ehviewer.core.reader

/**
 * 章节切换浮层贴哪条边。
 *
 * START / END 是逻辑方向（阅读起点一侧 / 阅读终点一侧），不是屏幕左右：
 * 交给各端按自己的布局映射成 `CenterStart` / `CenterEnd`。
 */
enum class ChapterHintSide {
    START,
    END,
}

/**
 * 「上一話 / 下一話」浮层该贴哪条边。
 *
 * 规则只有一条：**只贴「这个方向翻页本来就没页」的那条边**，别把有效的点按翻页区抢走。
 *
 * 2026-12-07 Android 手势矩阵回归发现的冲突：浮层以前固定「上一話在左、下一話在右」，
 * 但 RTL 下左缘是**下一页**的有效点按区，第二话首屏点左缘想翻页，结果被「上一話」吃掉、
 * 直接跳回第一话。所以方向要跟着阅读方向走：
 *
 * | 阅读方向 | 上一話 | 下一話 |
 * | --- | --- | --- |
 * | LTR | START（左） | END（右） |
 * | RTL | END（右） | START（左） |
 *
 * 纯函数，两端共用；iOS 目前的「下一話」在底栏章节行，没有边缘浮层，
 * 但同样用这个函数决定将来浮层的贴边，避免两端各写一套方向判断。
 */
fun chapterHintSide(isPrevious: Boolean, isRtl: Boolean): ChapterHintSide =
    if (isPrevious xor isRtl) ChapterHintSide.START else ChapterHintSide.END
