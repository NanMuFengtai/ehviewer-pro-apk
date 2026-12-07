package com.ehviewer.core.export

import kotlinx.serialization.Serializable

/** 一条待导出的书。字段只带导出真正需要的东西，别把整个 GalleryInfo 序列化进去。 */
@Serializable
data class ExportItem(
    val site: String,
    val gid: Long,
    val title: String?,
    /** 下载目录名；null 表示这本还没落到磁盘上 */
    val dirname: String? = null,
    val pages: Int = 0,
)

enum class ExportItemState {
    PENDING,
    RUNNING,
    DONE,
    SKIPPED,
    FAILED,
    CANCELLED,
}

@Serializable
data class ExportItemRecord(
    val item: ExportItem,
    val state: ExportItemState = ExportItemState.PENDING,
    /** 失败/跳过的原因，直接给用户看 */
    val reason: String? = null,
    /** 最终写出去的文件名 */
    val fileName: String? = null,
)

/** 失败原因分类：UI 汇总时按它分组，别只给一句「失败」。 */
object ExportReason {
    const val NO_SOURCE = "散图缺失"
    const val NO_DIRNAME = "没有下载目录记录"
    const val IO_READ = "读取失败"
    const val TARGET_WRITE = "写入目标失败"

    /** 目标目录本身没了（被删/权限丢了）。和「写失败」分开：下一步是重选目录，不是重试。 */
    const val TARGET_UNAVAILABLE = "导出目录不可用，请重新选择位置"
    const val NO_SPACE = "空间不足"
    const val CANCELLED = "已取消"
    const val SKIPPED_EXISTS = "目标已存在，按策略跳过"
    const val UNKNOWN = "未知错误"
}

data class ExportProgress(
    val total: Int,
    val done: Int,
    val skipped: Int,
    val failed: Int,
    val pending: Int,
    val runningTitle: String?,
) {
    val finished: Int get() = done + skipped + failed
    val percent: Int get() = if (total == 0) 0 else finished * 100 / total
}

@Serializable
data class ExportSnapshot(
    val items: List<ExportItemRecord>,
    val policy: ConflictPolicy,
    val cancelled: Boolean = false,
)

/**
 * 批量导出队列，纯状态机。
 *
 * 设计要点：
 * - 一次只推进一条（[nextPending]），进度按「已完成 + 跳过 + 失败」算，取消后剩下的还是 PENDING，
 *   所以「取消再续」就是拿同一份快照继续跑，不需要额外记录从哪开始。
 * - 整个快照可序列化，进程被杀之后从 Room 里读回来接着跑。
 * - 冲突策略在**取下一个名字**时决定，不在计划阶段决定：目标目录可能在跑的途中被别的程序改了。
 */
class ExportQueue private constructor(
    private val records: MutableList<ExportItemRecord>,
    val policy: ConflictPolicy,
    private var cancelled: Boolean,
) {
    constructor(items: List<ExportItem>, policy: ConflictPolicy) : this(
        records = items.map { ExportItemRecord(it) }.toMutableList(),
        policy = policy,
        cancelled = false,
    )

    val size: Int get() = records.size

    val isCancelled: Boolean get() = cancelled

    fun progress(): ExportProgress = ExportProgress(
        total = records.size,
        done = records.count { it.state == ExportItemState.DONE },
        skipped = records.count { it.state == ExportItemState.SKIPPED },
        failed = records.count { it.state == ExportItemState.FAILED },
        pending = records.count { it.state == ExportItemState.PENDING },
        runningTitle = records.firstOrNull { it.state == ExportItemState.RUNNING }?.item?.title,
    )

    /**
     * 取下一条待办并标记成 RUNNING。
     *
     * 取消之后返回 null：剩下的留在 PENDING，续跑时还能拿到。
     */
    fun nextPending(): ExportItem? {
        if (cancelled) return null
        val index = records.indexOfFirst { it.state == ExportItemState.PENDING }
        if (index < 0) return null
        records[index] = records[index].copy(state = ExportItemState.RUNNING)
        return records[index].item
    }

    fun markDone(gid: Long, fileName: String?) = update(gid) {
        it.copy(state = ExportItemState.DONE, fileName = fileName, reason = null)
    }

    fun markSkipped(gid: Long, reason: String = ExportReason.SKIPPED_EXISTS) = update(gid) {
        it.copy(state = ExportItemState.SKIPPED, reason = reason)
    }

    fun markFailed(gid: Long, reason: String) = update(gid) {
        it.copy(state = ExportItemState.FAILED, reason = reason)
    }

    /** 把正在跑的那条退回 PENDING（比如进程被杀、任务被系统打断）。 */
    fun requeueRunning() {
        records.replaceAll { record ->
            if (record.state == ExportItemState.RUNNING) record.copy(state = ExportItemState.PENDING) else record
        }
    }

    fun cancel() {
        cancelled = true
        records.replaceAll { record ->
            if (record.state == ExportItemState.RUNNING) record.copy(state = ExportItemState.PENDING) else record
        }
    }

    fun failures(): List<ExportItemRecord> = records.filter { it.state == ExportItemState.FAILED }

    /** 失败原因汇总，给「失败清单」用。 */
    fun failureSummary(): Map<String, Int> = failures()
        .groupingBy { it.reason ?: ExportReason.UNKNOWN }
        .eachCount()
        .toList()
        .sortedByDescending { it.second }
        .toMap()

    fun snapshot(): ExportSnapshot = ExportSnapshot(
        items = records.toList(),
        policy = policy,
        cancelled = cancelled,
    )

    fun records(): List<ExportItemRecord> = records.toList()

    private fun update(gid: Long, transform: (ExportItemRecord) -> ExportItemRecord) {
        records.replaceAll { record ->
            if (record.item.gid == gid && record.state == ExportItemState.RUNNING) transform(record) else record
        }
    }

    companion object {
        fun restore(snapshot: ExportSnapshot): ExportQueue {
            val queue = ExportQueue(
                records = snapshot.items.toMutableList(),
                policy = snapshot.policy,
                cancelled = snapshot.cancelled,
            )
            // 上次是被打断的（还有 RUNNING），这次续跑要重新排队
            queue.requeueRunning()
            return queue
        }

        fun restore(records: List<ExportItemRecord>, policy: ConflictPolicy, cancelled: Boolean): ExportQueue {
            val queue = ExportQueue(records.toMutableList(), policy, cancelled)
            queue.requeueRunning()
            return queue
        }
    }
}
