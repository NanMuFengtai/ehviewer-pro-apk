package com.hippo.ehviewer.ios.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import com.ehviewer.core.reader.PageZoom
import com.ehviewer.core.reader.PageZoomRules
import com.ehviewer.core.reader.isHorizontalPan

/**
 * 阅读页的捏合缩放 + 缩放后平移。
 *
 * 为什么要自己写 `awaitEachGesture`，不用现成的 `detectTransformGestures`：
 * 那个 API 一检测到拖动就无条件 `consume()`，单指拖动也会被吃掉，横向 pager 就再也翻不了页。
 * 这里只在这两种情况下消费事件：
 *
 * 1. 真的在捏合（`zoomChange != 1f`）；
 * 2. 已经处于缩放态（这时单指拖动是**平移**，不是翻页）。
 *
 * 其余情况下一个字都不消费，翻页手势原样交给 pager——「未缩放时滑动 = 翻页」。
 *
 * 纵向条漫（[vertical] = true）多一条：只有横向分量占优的拖动才消费，
 * 上下拖动一律不消费，缩放后照样能滚（`isHorizontalPan` 在 core 里有单测）。
 *
 * 边界（拖到最左/最右还继续拖）时**仍然消费**：`PageZoomRules.suppressesPageTurn` 同口径，
 * 到边不误翻页是 Android 手势矩阵里验过的行为。
 */
fun Modifier.pageZoomGestures(
    zoom: MutableState<PageZoom>,
    /** 纵向连续滚动（条漫）：上下拖动要留给列表滚，不能被这里吃掉。 */
    vertical: Boolean = false,
): Modifier = pointerInput(vertical) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        do {
            val event = awaitPointerEvent()
            val zoomChange = event.calculateZoom()
            val pan = event.calculatePan()
            val zoomed = PageZoomRules.suppressesPageTurn(zoom.value)
            // 纵向模式：只有横向分量占优的拖动才算平移；上下拖动原样交给 LazyColumn
            val claim = zoomChange != 1f || (zoomed && (!vertical || isHorizontalPan(pan.x, pan.y)))
            if (claim) {
                val next = PageZoomRules.apply(
                    current = zoom.value,
                    // 条漫不做纵向平移：上下是滚动，不是挪内容
                    panX = pan.x,
                    panY = if (vertical) 0f else pan.y,
                    zoomChange = zoomChange,
                    viewportWidth = size.width.toFloat(),
                    viewportHeight = size.height.toFloat(),
                )
                if (next != zoom.value) zoom.value = next
                // 消费的是「这一段手势属于缩放/平移」，不是「状态变了」
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }
}
