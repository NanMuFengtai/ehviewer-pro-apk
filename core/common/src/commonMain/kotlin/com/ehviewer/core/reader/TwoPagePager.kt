package com.ehviewer.core.reader

/**
 * 双页模式的「逻辑页 ↔ 屏幕」映射。
 *
 * 双页不改页缓存层（Android 的 `PageLoader` / iOS 的按页 Coil 请求）：它永远按逻辑页（0-based）
 * 管理缓存、预取和进度，双页只多一层「一屏放哪几页」的映射，这样所有内容源自动支持双页。
 *
 * 分屏规则（[coverAlone] = true，默认）：
 * - 第 0 页（封面）单独占屏幕 0
 * - 屏幕 k >= 1 放逻辑页 [2k-1, 2k]
 * - 18 页 → 10 屏：0:[0] 1:[1,2] … 9:[17]
 *
 * [coverAlone] = false 时两页一屏、不特殊处理首页：18 页 → 9 屏 0:[0,1] … 8:[16,17]。
 *
 * [reversed] 只影响一屏内两页的左右顺序（从右往左读时先读的页在右边），
 * 翻页方向由调用方（pager 的 reverseLayout）负责，分屏本身不变。
 *
 * 纯逻辑、零依赖：Android 和 iOS 共用这一份，别再各写一遍。
 */
class TwoPagePager(
    val pageCount: Int,
    /** 第一页单独占一屏（封面页）。 */
    val coverAlone: Boolean = true,
    /** 从右往左读：一屏内返回「先读的页在前」，即较后的逻辑页排在前。 */
    val reversed: Boolean = false,
) {
    init {
        require(pageCount >= 0) { "pageCount must be >= 0, was $pageCount" }
    }

    /** 一共多少屏；0 页就是 0 屏。 */
    val screenCount: Int = when {
        pageCount == 0 -> 0
        coverAlone -> 1 + pageCount / 2
        else -> (pageCount + 1) / 2
    }

    /**
     * 逻辑页落在第几屏。
     *
     * 越界的 page 会收敛到最近的屏幕（阅读进度/历史里可能存着旧页数），
     * 正常情况下调用方传 0 until pageCount。
     */
    fun pageToScreen(page: Int): Int {
        if (screenCount == 0) return 0
        val p = page.coerceIn(0, pageCount - 1)
        return if (coverAlone) {
            if (p == 0) 0 else (p + 1) / 2
        } else {
            p / 2
        }
    }

    /**
     * 第 [screen] 屏放哪几页，按阅读顺序排：
     * [reversed] 时先读的页在前（较后的逻辑页排在列表前面）。
     *
     * 越界的屏幕返回空列表；只有一页的屏幕（封面、奇数页末屏）返回单元素列表。
     */
    fun pagesAt(screen: Int): List<Int> {
        if (screen !in 0 until screenCount) return emptyList()
        val pages = if (coverAlone) {
            if (screen == 0) listOf(0) else listOf(screen * 2 - 1, screen * 2)
        } else {
            listOf(screen * 2, screen * 2 + 1)
        }
        val valid = pages.filter { it < pageCount }
        return if (reversed) valid.reversed() else valid
    }

    /**
     * 这一屏里逻辑顺序最靠前的一页，用来落阅读进度。
     *
     * 不能直接用 [pagesAt] 的第一个：反向阅读时它返回的是较后的页。
     *
     * 越界的屏幕**收敛到最近的一屏**，不要返回 0：阅读器里 pager 的索引如果因为
     * 切换阅读模式/章节而暂时超出屏数，返回 0 会让页码瞬间跳回第 1 页，
     * 用户看到的就是「本来在第 8 页，翻开变成第 1/2 页」。
     */
    fun screenToFirstPage(screen: Int): Int {
        if (screenCount == 0) return 0
        val clamped = screen.coerceIn(0, screenCount - 1)
        return pagesAt(clamped).minOrNull() ?: 0
    }
}
