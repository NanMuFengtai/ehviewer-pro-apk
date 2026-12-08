package com.hippo.ehviewer.util

import android.util.Log
import android.view.Choreographer
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * 卡顿打点：在 App 内用系统 `Choreographer` 量每帧回调的间隔。
 *
 * **为什么不读系统的帧统计**：5556/5560 这几台模拟器 `ro.hardware.egl=emulation`（软件渲染），
 * `dumpsys gfxinfo` 恒返回 `Total frames rendered: 0`、`atrace` 抓不到 slice、
 * `SurfaceFlinger --latency` 对 BLAST 层也没有有效数据。换成 App 自己量才拿得到数字。
 *
 * **为什么不用 Compose 的 `withFrameNanos`**：它会保持 Compose 的帧请求，静止时也逼着每帧重绘，
 * 测出来的不是真实负载（第一版这么写，静止 76% 是假的）。Choreographer 只观察 vsync，不触发重绘。
 *
 * 用法（页面里挂一次就行，离开页面自动停）：
 * ```
 * LaunchedEffect(Unit) { FrameJankProbe.run() }
 * ```
 * 判读：`p50` 16ms 正常、33ms 是「每两帧掉一帧」；`jankyPct` 超过 20% 才算真卡，
 * 但**先确认环境**——软件渲染的模拟器静止不动就有 80%+，那种数字不能当回归判据。
 */
object FrameJankProbe {
    private const val TAG = "FRAME-PROBE"
    private const val FRAME_NS = 16_666_666L
    private const val FRAME_CAP = 2000
    private const val DUMP_INTERVAL_MS = 2_000L

    /**
     * 只有 debug 包才打，正式包不跑这个循环。
     *
     * `@Volatile` 不能省：`enabled` 在主线程写、在 IO 线程（章节读盘）读，
     * 不加会读到旧值 false——第一版就因此把「读盘次数」恒记成 0，看起来像缓存全命中了。
     */
    @Volatile
    var enabled: Boolean = false

    private val frameGaps = ConcurrentLinkedQueue<Long>()
    private val cardCompositions = AtomicInteger()
    private val chapterReads = AtomicInteger()

    fun cardComposed() {
        if (enabled) cardCompositions.incrementAndGet()
    }

    fun chapterRead() {
        if (enabled) chapterReads.incrementAndGet()
    }

    fun reset() {
        frameGaps.clear()
        cardCompositions.set(0)
        chapterReads.set(0)
    }

    private fun stats(): String {
        val gaps = frameGaps.toLongArray()
        if (gaps.isEmpty()) return "frames=0"
        gaps.sort()
        val janky = gaps.count { it > FRAME_NS * 3 / 2 }
        fun p(q: Int) = gaps[minOf(gaps.size - 1, gaps.size * q / 100)] / 1_000_000
        return "frames=${gaps.size} janky=$janky/${gaps.size} " +
            "jankyPct=${(1000L * janky / gaps.size) / 10.0}% " +
            "p50=${p(50)}ms p90=${p(90)}ms max=${gaps.last() / 1_000_000}ms"
    }

    /** 挂一次就每 vsync 记账，直到协程被取消（离开页面）。 */
    suspend fun run() {
        if (!enabled) return
        reset()
        coroutineScope {
            launch {
                while (true) {
                    delay(DUMP_INTERVAL_MS)
                    Log.d(
                        TAG,
                        "tick cardComp=${cardCompositions.get()} chapterRead=${chapterReads.get()} | ${stats()}",
                    )
                }
            }
            suspendCancellableCoroutine<Unit> { cont ->
                val choreographer = Choreographer.getInstance()
                var lastNs = 0L
                val callback = object : Choreographer.FrameCallback {
                    override fun doFrame(frameTimeNanos: Long) {
                        if (lastNs != 0L) {
                            frameGaps.add(frameTimeNanos - lastNs)
                            while (frameGaps.size > FRAME_CAP) frameGaps.poll()
                        }
                        lastNs = frameTimeNanos
                        choreographer.postFrameCallback(this)
                    }
                }
                choreographer.postFrameCallback(callback)
                cont.invokeOnCancellation { choreographer.removeFrameCallback(callback) }
            }
        }
    }
}
