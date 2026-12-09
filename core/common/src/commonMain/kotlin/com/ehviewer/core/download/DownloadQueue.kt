package com.ehviewer.core.download

/** 队列里一本的状态。 */
enum class QueueItemStatus(val label: String) {
    PENDING("排队中"),
    RUNNING("下载中"),
    DONE("已完成"),
    FAILED("失败"),
}

/**
 * 队列里的一本。
 *
 * [site] 用字符串而不是枚举：这个类型要留在 core，而站点枚举在两端各自定义
 * （Android 用 `SiteKey`、iOS 用 `Site`），core 只认「站点的名字」。
 */
data class QueueItem(
    val site: String,
    val galleryId: String,
    val title: String = "",
    val status: QueueItemStatus = QueueItemStatus.PENDING,
    /** 试过几次（失败重试会 +1，用来在 UI 上说「已重试 2 次」）。 */
    val attempts: Int = 0,
) {
    /** 去重键：(站点, gid)。同一本书在两个站是两条不同的队列项。 */
    val key: String get() = "$site:$galleryId"
}

/**
 * 下载队列的状态。
 *
 * 为什么要一个队列：iOS 同一时间只能跑一个下载任务（没有前台服务），
 * 选 4 本如果只是循环发 4 次，用户看不到「还有几本、当前第几本」，也没法统一暂停/取消。
 * 队列把「排队 / 在跑 / 完成 / 失败」这四件事显式记下来，UI 就能说出人话。
 *
 * 纯数据 + 纯函数，不放协程和 IO：真正的执行在平台侧（iOS 的 `IosDownloadQueue`），
 * 这样单测不用起线程，也不会因为哪本下载慢而卡住断言。
 */
data class DownloadQueueState(
    val items: List<QueueItem> = emptyList(),
    /** 用户按了暂停：不再取下一本；正在跑的那本会被平台侧停掉并退回排队。 */
    val paused: Boolean = false,
    /** 取消过（随后清空）：用来区分「清空了」和「本来就空」。 */
    val cancelled: Boolean = false,
) {
    val total: Int get() = items.size
    val done: Int get() = items.count { it.status == QueueItemStatus.DONE }
    val failed: Int get() = items.count { it.status == QueueItemStatus.FAILED }
    val pending: Int get() = items.count { it.status == QueueItemStatus.PENDING }

    /** 正在跑的那本；没有就是 null。 */
    val running: QueueItem? get() = items.firstOrNull { it.status == QueueItemStatus.RUNNING }

    /** 正在跑的是第几本（1 基）；没有正在跑的就是 null。 */
    val runningIndex: Int? get() = items.indexOfFirst { it.status == QueueItemStatus.RUNNING }.takeIf { it >= 0 }?.plus(1)

    /** 已经处理完的（完成 + 失败）本数。 */
    val processed: Int get() = done + failed

    /** 还有没有活干（排队中或有在跑的）。 */
    val active: Boolean get() = items.any { it.status == QueueItemStatus.PENDING || it.status == QueueItemStatus.RUNNING }

    /**
     * 「队列 2/3」里的那个序号：能干活的项按顺序数，正在处理的算它自己那一格。
     * 已完成的先占前面的格子，所以下载到第 2 本时是 2/3，全部跑完是 3/3。
     */
    val displayIndex: Int get() = (processed + if (running != null) 1 else 0).coerceAtMost(total)
}

/**
 * 队列的纯状态转移。
 *
 * 规则（每一条都有单测钉住）：
 * - 入队按 `key` 去重，已在队列里的（无论什么状态）不重复加；
 * - 运行中再入队只追加到队尾，不动正在跑的那本；
 * - 暂停时在跑的那本退回排队（断点由下载引擎自己扫目录继续）；
 * - 一本失败不影响后面的（失败只改它自己的状态，队列继续取下一本）；
 * - 取消清空整队。
 */
object DownloadQueues {

    /** 入队。已存在的项保持原状态与顺序，新的追加到队尾。 */
    fun enqueue(state: DownloadQueueState, additions: List<QueueItem>): DownloadQueueState {
        if (additions.isEmpty()) return state
        val known = state.items.map { it.key }.toMutableSet()
        val appended = ArrayList<QueueItem>(additions.size)
        for (item in additions) {
            if (!known.add(item.key)) continue
            appended += item
        }
        if (appended.isEmpty()) return state
        return state.copy(items = state.items + appended, cancelled = false)
    }

    /**
     * 取下一本开跑：把它标成 RUNNING。
     *
     * 暂停中、已经有一本在跑、没有排队项时原样返回（调用方据此判断「没活干」）。
     */
    fun startNext(state: DownloadQueueState): DownloadQueueState {
        if (state.paused) return state
        if (state.running != null) return state
        val index = state.items.indexOfFirst { it.status == QueueItemStatus.PENDING }
        if (index < 0) return state
        val updated = state.items.toMutableList()
        updated[index] = updated[index].copy(status = QueueItemStatus.RUNNING, attempts = updated[index].attempts + 1)
        return state.copy(items = updated)
    }

    fun markDone(state: DownloadQueueState, key: String): DownloadQueueState = setStatus(state, key, QueueItemStatus.DONE)

    fun markFailed(state: DownloadQueueState, key: String): DownloadQueueState = setStatus(state, key, QueueItemStatus.FAILED)

    /** 把在跑的那本退回排队（暂停、或进程侧被打断时用）。 */
    fun requeue(state: DownloadQueueState, key: String): DownloadQueueState = setStatus(state, key, QueueItemStatus.PENDING)

    /** 暂停：标记暂停，并把在跑的那本退回排队（它会被平台侧停掉，下次从断点继续）。 */
    fun pause(state: DownloadQueueState): DownloadQueueState {
        val running = state.running ?: return state.copy(paused = true)
        return setStatus(state, running.key, QueueItemStatus.PENDING).copy(paused = true)
    }

    /** 继续：清掉暂停标记，等调用方再取下一本。 */
    fun resume(state: DownloadQueueState): DownloadQueueState = state.copy(paused = false, cancelled = false)

    /** 取消：清空整队。 */
    fun cancel(state: DownloadQueueState): DownloadQueueState = DownloadQueueState(items = emptyList(), paused = false, cancelled = true)

    /** 失败的本重新排队（保持原顺序，排到队尾之前不动其它项）。 */
    fun retryFailed(state: DownloadQueueState): DownloadQueueState {
        if (state.items.none { it.status == QueueItemStatus.FAILED }) return state
        return state.copy(
            items = state.items.map {
                if (it.status == QueueItemStatus.FAILED) it.copy(status = QueueItemStatus.PENDING) else it
            },
            cancelled = false,
        )
    }

    private fun setStatus(state: DownloadQueueState, key: String, status: QueueItemStatus): DownloadQueueState {
        val index = state.items.indexOfFirst { it.key == key }
        if (index < 0) return state
        if (state.items[index].status == status) return state
        val updated = state.items.toMutableList()
        updated[index] = updated[index].copy(status = status)
        return state.copy(items = updated)
    }
}
