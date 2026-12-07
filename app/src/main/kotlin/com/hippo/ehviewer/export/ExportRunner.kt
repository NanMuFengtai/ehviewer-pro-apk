package com.hippo.ehviewer.export

import android.content.Context
import android.net.Uri
import android.os.StatFs
import com.ehviewer.core.database.model.ExportJobEntity
import com.ehviewer.core.database.model.ExportJobState
import com.ehviewer.core.export.ConflictPolicy
import com.ehviewer.core.export.ExportItem
import com.ehviewer.core.export.ExportItemState
import com.ehviewer.core.export.ExportNaming
import com.ehviewer.core.export.ExportQueue
import com.ehviewer.core.export.ExportReason
import com.ehviewer.core.export.ExportSnapshot
import com.ehviewer.core.files.toOkioPath
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.spider.SpiderDen
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import splitties.init.appCtx

/**
 * 批量导出的执行体。
 *
 * 复用现成的 `SpiderDen.exportAsCbz`：它内部已经有 staging 文件、写后 SHA-256 校验、
 * 半成品 `.pending` 标记，重写一遍只会把那些坑重踩一遍。
 */
object ExportRunner {
    private val json = Json { ignoreUnknownKeys = true }

    /** 建任务并落库，返回 job id。 */
    suspend fun createJob(
        items: List<ExportItem>,
        targetUri: Uri,
        policy: ConflictPolicy,
    ): Long = withContext(Dispatchers.IO) {
        val now = Clock.System.now().toEpochMilliseconds()
        val snapshot = ExportQueue(items, policy).snapshot()
        EhDB.insertExportJob(
            ExportJobEntity(
                targetUri = targetUri.toString(),
                policy = policy.ordinal,
                state = ExportJobState.RUNNING,
                itemsJson = json.encodeToString(snapshot),
                createdAt = now,
                updatedAt = now,
            ),
        )
    }

    /**
     * 跑（或续跑）一个任务。被打断/取消时把队列原样存回去，下次接着跑。
     */
    suspend fun run(context: Context, jobId: Long): ExportResult = withContext(Dispatchers.IO) {
        val job = EhDB.loadExportJob(jobId) ?: run {
            com.hippo.ehviewer.util.AppLog.e("EXPORT", "job $jobId 不存在")
            return@withContext ExportResult.missing()
        }
        if (job.state != ExportJobState.RUNNING) {
            // 已完成/已取消的任务不重复跑，除非 UI 显式重试（重试会先重置状态）
            return@withContext ExportResult.finished(job)
        }
        val snapshot = runCatching { json.decodeFromString<ExportSnapshot>(job.itemsJson) }
            .getOrElse {
                com.hippo.ehviewer.util.AppLog.e("EXPORT", "快照解析失败 job=$jobId: ${it.message}")
                return@withContext ExportResult.missing()
            }
        val queue = ExportQueue.restore(snapshot)
        val directory = openExportTarget(context, Uri.parse(job.targetUri))
        // 目标目录不可用（被删、权限丢了、选中的不是目录）。这**不是取消**：
        // 以前直接返回 missing()，界面上显示成「已取消」，用户以为是自己点的。
        // 现在把没做的条目逐条标成写失败，导出记录里能看到原因。
        if (!directory.exists()) {
            com.hippo.ehviewer.util.AppLog.e("EXPORT", "目标目录不存在 job=$jobId uri=${job.targetUri}")
            failAllPending(queue, ExportReason.TARGET_UNAVAILABLE)
            persist(job, queue, ExportJobState.FINISHED)
            return@withContext ExportResult.done(queue)
        }
        val existing = runCatching { directory.names().toMutableSet() }.getOrElse {
            com.hippo.ehviewer.util.AppLog.e("EXPORT", "目标目录读不出来 job=$jobId: ${it.javaClass.simpleName} ${it.message}")
            failAllPending(queue, ExportReason.TARGET_UNAVAILABLE)
            persist(job, queue, ExportJobState.FINISHED)
            return@withContext ExportResult.done(queue)
        }

        try {
            while (true) {
                val item = queue.nextPending() ?: break
                exportOne(directory, existing, queue, item)
                persist(job, queue, ExportJobState.RUNNING)
            }
        } catch (e: CancellationException) {
            queue.cancel()
            // 必须放在 NonCancellable 里：协程已经被取消，suspend 的 persist 一进来就抛，
            // 任务会永远停在 RUNNING，界面上显示「进行中」、其实是取消了。
            withContext(NonCancellable) { persist(job, queue, ExportJobState.CANCELLED) }
            throw e
        } catch (t: Throwable) {
            // 走到这里说明有条目级的失败没被 exportOne 吃掉。标成可续跑的取消，但留日志——
            // 界面上「已取消」不能是唯一线索。
            com.hippo.ehviewer.util.AppLog.e("EXPORT", "导出中断 job=$jobId ${t.javaClass.name}: ${t.message}", t)
            queue.cancel()
            persist(job, queue, ExportJobState.CANCELLED)
        }
        persist(job, queue, ExportJobState.FINISHED)
        ExportResult.done(queue)
    }

    /**
     * 目标目录不可用时，把还没做的条目逐条标成写失败。
     *
     * 必须先 `nextPending()` 把状态推成 RUNNING：`ExportQueue.markFailed` 只认 RUNNING 的记录，
     * 直接标 PENDING 的会静默丢掉。
     */
    private fun failAllPending(queue: ExportQueue, reason: String = ExportReason.TARGET_UNAVAILABLE) {
        while (true) {
            val item = queue.nextPending() ?: break
            queue.markFailed(item.gid, reason)
        }
    }

    private suspend fun exportOne(
        directory: ExportTarget,
        existing: MutableSet<String>,
        queue: ExportQueue,
        item: ExportItem,
    ) {
        val gid = item.gid
        val dirname = item.dirname
        if (dirname == null) {
            queue.markFailed(gid, ExportReason.NO_DIRNAME)
            return
        }
        val info = DownloadManager.getDownloadInfo(item.site, gid)
        if (info == null) {
            queue.markFailed(gid, ExportReason.NO_SOURCE)
            return
        }
        if (freeSpace() < MIN_FREE_BYTES) {
            queue.markFailed(gid, ExportReason.NO_SPACE)
            return
        }
        val desired = ExportNaming.fileName(item.title, gid)
        val target = ExportNaming.resolve(existing, desired, queue.policy)
        if (target == null) {
            queue.markSkipped(gid)
            return
        }
        if (queue.policy == ConflictPolicy.OVERWRITE && target in existing) {
            directory.delete(target)
            existing.remove(target)
        }
        try {
            // create 必须在 try 里：目录在跑的中途被删掉时它会抛，漏到外层会被当成取消。
            val uri = directory.create(target, ExportTarget.MIME_CBZ) ?: run {
                queue.markFailed(gid, ExportReason.TARGET_WRITE)
                return
            }
            SpiderDen(info.galleryInfo, dirname).exportAsCbz(uri.toOkioPath())
            existing += target
            queue.markDone(gid, target)
            // 打包成功且已过校验，才按开关删源图。
            // 顺序很重要：先 markDone 再删——删除失败不能让一条已经成功的导出变成失败。
            if (com.hippo.ehviewer.Settings.exportDeleteSource.value) {
                runCatching { DownloadManager.deleteDownload(item.site, gid, deleteFiles = true) }
                    .onFailure {
                        com.hippo.ehviewer.util.AppLog.e(
                            "EXPORT",
                            "delete source failed site=${item.site} gid=$gid: ${it.message}",
                        )
                    }
            }
        } catch (e: CancellationException) {
            // 同样要 NonCancellable：delete 是 suspend，在已取消的协程里一进去就抛，
            // 半截 CBZ 会留在目标目录里——「取消再续」验的就是这个。
            withContext(NonCancellable) { runCatching { directory.delete(target) } }
            throw e
        } catch (t: Throwable) {
            // 失败不留在目标目录里留半截文件
            runCatching { directory.delete(target) }
            queue.markFailed(gid, classify(t))
        }
    }

    private fun classify(error: Throwable): String {
        com.hippo.ehviewer.util.AppLog.e(
            "EXPORT_DIAG",
            "export failed ${error.javaClass.name}: ${error.message}",
            error,
        )
        return reasonFor(error)
    }

    private fun freeSpace(): Long = runCatching { StatFs(File(appCtx.filesDir.parentFile ?: appCtx.filesDir, "").path).availableBytes }.getOrDefault(Long.MAX_VALUE)

    private suspend fun persist(job: ExportJobEntity, queue: ExportQueue, state: Int) {
        val snapshot = queue.snapshot()
        EhDB.updateExportJob(
            job.copy(
                state = state,
                itemsJson = json.encodeToString(snapshot),
                updatedAt = Clock.System.now().toEpochMilliseconds(),
            ),
        )
    }

    /** 重试：把没成功的条目重新排队，状态改回运行中。 */
    suspend fun prepareRetry(job: ExportJobEntity): ExportJobEntity = withContext(Dispatchers.IO) {
        val snapshot = runCatching { json.decodeFromString<ExportSnapshot>(job.itemsJson) }.getOrNull() ?: return@withContext job
        val retriable = snapshot.items.map { record ->
            if (record.state == ExportItemState.DONE) record else record.copy(state = ExportItemState.PENDING, reason = null)
        }
        val updated = job.copy(
            state = ExportJobState.RUNNING,
            itemsJson = json.encodeToString(snapshot.copy(items = retriable, cancelled = false)),
            updatedAt = Clock.System.now().toEpochMilliseconds(),
        )
        EhDB.updateExportJob(updated)
        updated
    }

    private const val MIN_FREE_BYTES = 100L * 1024 * 1024
}

data class ExportResult(
    val total: Int,
    val done: Int,
    val skipped: Int,
    val failed: Int,
    val cancelled: Boolean,
    val failures: Map<String, Int>,
) {
    companion object {
        fun missing() = ExportResult(0, 0, 0, 0, true, emptyMap())
        fun finished(job: ExportJobEntity) = ExportResult(0, 0, 0, 0, job.state == ExportJobState.CANCELLED, emptyMap())
        fun done(queue: ExportQueue) = queue.progress().let {
            ExportResult(
                total = it.total,
                done = it.done,
                skipped = it.skipped,
                failed = it.failed,
                cancelled = queue.isCancelled,
                failures = queue.failureSummary(),
            )
        }
    }
}

/**
 * 一条导出失败的归类。
 *
 * `TargetUnavailableException` 必须排在 `IOException` 前面——它是 IOException 的子类，
 * 顺序反了「目标目录不可写」会被归成「读源失败」，界面上就是两句完全不同的文案。
 */
internal fun reasonFor(error: Throwable): String {
    val message = error.message.orEmpty()
    return when {
        error is TargetUnavailableException -> ExportReason.TARGET_UNAVAILABLE
        error is IllegalStateException && message.contains("Missing CBZ source") -> ExportReason.NO_SOURCE
        message.contains("ENOSPC", ignoreCase = true) || message.contains("No space", ignoreCase = true) ->
            ExportReason.NO_SPACE
        error is java.io.IOException -> ExportReason.IO_READ
        else -> ExportReason.TARGET_WRITE
    }
}
