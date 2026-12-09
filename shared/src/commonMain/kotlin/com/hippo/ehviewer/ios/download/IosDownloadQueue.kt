package com.hippo.ehviewer.ios.download

import androidx.compose.runtime.mutableStateOf
import com.ehviewer.core.download.DownloadQueueState
import com.ehviewer.core.download.DownloadQueues
import com.ehviewer.core.download.QueueItem
import com.hippo.ehviewer.ios.net.IosLog
import com.hippo.ehviewer.ios.source.Site
import com.hippo.ehviewer.ios.source.coreSourceId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * iOS 的下载队列（多选批量下载用）。
 *
 * 为什么要有它：iOS 同一时间只能跑一个下载任务（没有前台服务），多选 4 本如果只是循环发 4 次，
 * 用户看不到「还有几本、当前第几本」，也没法统一暂停/取消。队列把这件事显式化：
 *
 * - **判据在 core**（`com.ehviewer.core.download.DownloadQueues`，纯函数 + 10 条单测）；
 *   这里只负责「按状态机取下一本、调下载引擎、把结果写回状态」；
 * - **状态是一个单例 Compose state**：下载页、详情页的下载区、任何界面读的都是同一份，
 *   所以「跨页面存活」不需要额外的传参或事件总线；
 * - **一次只跑一本**（串行 await），失败只标那一本，队列继续；
 * - 退到后台时由 `IosDownloader.download` 自己拿 `beginBackgroundTask` 的宽限期，回来接着跑
 *   （挂起不算失败，这是 iOS 的现状，UI 里也这么写）。
 */
object IosDownloadQueue {

    /** 全 App 共享的队列状态；UI 直接读 `.value` 参与重组。 */
    val state = mutableStateOf(DownloadQueueState())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    /** 队列在跑或还有排队项（UI 用来决定要不要显示横幅）。 */
    fun isActive(): Boolean = state.value.active

    /** 入队并尽量立刻开跑（去重由 core 管）。 */
    fun enqueue(items: List<QueueItem>) {
        if (items.isEmpty()) return
        val before = state.value.total
        state.value = DownloadQueues.enqueue(state.value, items)
        IosLog.append(
            "[queue] enqueue add=${items.size} total=$before->${state.value.total} " +
                "keys=${items.joinToString(",") { it.key }}",
        )
        startIfIdle()
    }

    /** 全部暂停：正在跑的那本退回排队（断点由引擎扫目录继续）。 */
    fun pause() {
        val before = state.value.running?.key
        state.value = DownloadQueues.pause(state.value)
        IosDownloader.pause()
        job?.cancel()
        job = null
        IosLog.append("[queue] pause running=${before ?: "-"} pending=${state.value.pending} total=${state.value.total}")
    }

    /** 继续：清暂停标记后重新开跑。 */
    fun resume() {
        state.value = DownloadQueues.resume(state.value)
        IosLog.append("[queue] resume pending=${state.value.pending} failed=${state.value.failed}")
        startIfIdle()
    }

    /** 取消队列：清空，不再跑。 */
    fun cancel() {
        val cleared = state.value.total
        job?.cancel()
        job = null
        IosDownloader.pause()
        state.value = DownloadQueues.cancel(state.value)
        IosLog.append("[queue] cancel cleared=$cleared")
    }

    /** 失败的本重新排队。 */
    fun retryFailed() {
        val failed = state.value.failed
        if (failed == 0) return
        state.value = DownloadQueues.retryFailed(state.value)
        IosLog.append("[queue] retry failed=$failed")
        startIfIdle()
    }

    private fun startIfIdle() {
        if (job?.isActive == true) return
        val snapshot = state.value
        if (!snapshot.active || snapshot.paused) return
        job = scope.launch { drain() }
    }

    private suspend fun drain() {
        try {
            while (true) {
                val next = DownloadQueues.startNext(state.value)
                if (next == state.value) break
                state.value = next
                val item = next.running ?: break
                val site = runCatching { Site.valueOf(item.site) }.getOrNull()
                val sourceId = site?.coreSourceId
                IosLog.append(
                    "[queue] start ${item.key} index=${next.displayIndex}/${next.total} " +
                        "pending=${next.pending} attempts=${item.attempts}",
                )
                if (site == null || sourceId == null) {
                    state.value = DownloadQueues.markFailed(state.value, item.key)
                    IosLog.append("[queue] failed ${item.key} reason=这个站不支持下载，继续下一本")
                    continue
                }
                when (val result = IosDownloader.download(site, sourceId, item.galleryId)) {
                    DownloadState.FINISHED -> {
                        state.value = DownloadQueues.markDone(state.value, item.key)
                        IosLog.append(
                            "[queue] done ${item.key} progress=${state.value.done}/${state.value.total} " +
                                "failed=${state.value.failed}",
                        )
                    }

                    DownloadState.PAUSED -> {
                        // 用户点了暂停（IosDownloader.pause 把状态写成 PAUSED 并取消协程），
                        // 这里把队列也冻住，当前这本已经由 core 的 pause() 退回排队
                        state.value = DownloadQueues.pause(state.value)
                        IosLog.append("[queue] paused ${item.key} 当前这本退回排队")
                        break
                    }

                    else -> {
                        state.value = DownloadQueues.markFailed(state.value, item.key)
                        IosLog.append("[queue] failed ${item.key} state=${result.label}，继续下一本")
                    }
                }
            }
        } catch (e: CancellationException) {
            val running = state.value.running
            if (running != null) state.value = DownloadQueues.requeue(state.value, running.key)
            IosLog.append("[queue] stopped running=${running?.key ?: "-"}")
            throw e
        } finally {
            val s = state.value
            IosLog.append(
                "[queue] idle done=${s.done} failed=${s.failed} pending=${s.pending} " +
                    "total=${s.total} paused=${s.paused}",
            )
        }
    }
}
