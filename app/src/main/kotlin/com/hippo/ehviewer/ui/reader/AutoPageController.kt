package com.hippo.ehviewer.ui.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

/**
 * 自动翻页的决策器：只管「到点了该往哪走」和计时循环，不碰 pager。
 *
 * pager 的单位在双页模式下是「屏」，所以 [onTick] 的 [current]/[last] 用 pager 的页号即可，
 * 单页、双页、双页反向都由 pager 自己保证方向，这里不需要知道阅读模式。
 *
 * [run] 的 [sleep] 参数是给单测注入假时钟的，生产走 [delay]。
 */
class AutoPageController(
    private var intervalMs: Long,
    private var loop: Boolean,
) {
    enum class Advance {
        /** 往下一页 / 下一屏。 */
        NEXT,

        /** 已经到最后一页，循环回第一页。 */
        LOOP,

        /** 已经到最后一页且不循环，停止。 */
        STOP,
    }

    var playing by mutableStateOf(false)
        private set

    fun start() {
        playing = true
    }

    fun pause() {
        playing = false
    }

    fun toggle() {
        playing = !playing
    }

    fun setIntervalMs(value: Long) {
        intervalMs = value.coerceAtLeast(MIN_INTERVAL_MS)
    }

    fun setLoop(value: Boolean) {
        loop = value
    }

    fun intervalMillis(): Long = intervalMs

    /**
     * 一次「到点」的决策。
     *
     * 暂停时返回 [Advance.STOP]——调用方据此退出循环。
     */
    fun onTick(current: Int, last: Int): Advance = when {
        !playing -> Advance.STOP
        current < last -> Advance.NEXT
        loop -> Advance.LOOP
        else -> Advance.STOP
    }

    /**
     * 计时循环：每 [intervalMs] 走一步，直到暂停、到末尾或 [onNext]/[onLoop] 返回 false。
     *
     * @return true 表示因为到末尾（或没有下一页了）停下，false 表示被暂停打断。
     */
    suspend fun run(
        current: () -> Int,
        last: () -> Int,
        sleep: suspend (Long) -> Unit = { delay(intervalMs) },
        onNext: suspend () -> Boolean,
        onLoop: suspend () -> Boolean,
    ): Boolean {
        while (true) {
            sleep(intervalMs)
            if (!playing) return false
            when (onTick(current(), last())) {
                Advance.NEXT -> if (!onNext()) {
                    pause()
                    return true
                }
                Advance.LOOP -> if (!onLoop()) {
                    pause()
                    return true
                }
                Advance.STOP -> {
                    pause()
                    return true
                }
            }
        }
    }

    companion object {
        const val MIN_INTERVAL_MS = 3_000L
        const val MAX_INTERVAL_SECONDS = 60
        const val DEFAULT_INTERVAL_SECONDS = 5
    }
}
