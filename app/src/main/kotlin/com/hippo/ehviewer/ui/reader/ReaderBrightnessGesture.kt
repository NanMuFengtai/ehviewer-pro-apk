package com.hippo.ehviewer.ui.reader

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import kotlin.math.abs

/**
 * 左边缘竖滑调亮度。
 *
 * 只有「从左侧 [stripFraction] 宽度起手 + 方向确实竖向」的那一次手势会被吃掉，
 * 判定放在 [PointerEventPass.Initial] 里，比 pager / 缩放 / 滚动先跑，所以不会打架：
 *
 * - 点一下不动：从不 consume，导航区域照旧；
 * - 横向滑：在超过 touchSlop 且横向占优时直接退出，翻页/平移照旧；
 * - 双指：直接退出，缩放照旧；
 * - 明显竖向：consume，交给 [onDrag] 调亮度。
 *
 * [onDrag] 给的是自手势开始累计的位移（px）和当时的可触区域高度（px）。
 */
fun Modifier.readerBrightnessGesture(
    stripFraction: Float = 0.2f,
    onStart: () -> Unit,
    onDrag: (totalDy: Float, heightPx: Float) -> Unit,
    onEnd: () -> Unit,
): Modifier = pointerInput(stripFraction) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.position.x > size.width * stripFraction) return@awaitEachGesture
        val height = size.height.toFloat()
        var active = false
        var totalDy = 0f
        var totalDx = 0f
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            // 多指（缩放）或换了一根手指：立刻退出，别跟 zoomable 抢
            if (event.changes.size != 1) break
            val change = event.changes.firstOrNull() ?: break
            if (change.id != down.id) break
            if (change.changedToUpIgnoreConsumed()) break
            if (change.isConsumed) break
            val delta = change.positionChange()
            if (!active) {
                totalDy += delta.y
                totalDx += delta.x
                val slop = viewConfiguration.touchSlop
                if (abs(totalDx) > slop && abs(totalDx) > abs(totalDy)) break
                if (abs(totalDy) > slop) {
                    active = true
                    onStart()
                }
            } else {
                totalDy += delta.y
                change.consume()
                onDrag(totalDy, height)
            }
        }
        if (active) onEnd()
    }
}
