package com.hippo.ehviewer.export

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf

/**
 * 批量导出任务。
 *
 * 用 WorkManager 而不是页面上的协程：导 10 本要好几分钟，用户切走页面协程就没了，
 * 这里靠 jobId 从库里恢复队列接着跑。
 */
class ExportWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val jobId = inputData.getLong(KEY_JOB_ID, -1L)
        if (jobId < 0) return Result.failure()
        return runCatching { ExportRunner.run(applicationContext, jobId) }
            .fold(
                onSuccess = { Result.success(workDataOf(KEY_DONE to it.done, KEY_FAILED to it.failed)) },
                onFailure = { if (it is kotlin.coroutines.cancellation.CancellationException) Result.success() else Result.retry() },
            )
    }

    companion object {
        const val WORK_NAME = "export-job"
        const val KEY_JOB_ID = "jobId"
        const val KEY_DONE = "done"
        const val KEY_FAILED = "failed"

        fun enqueue(context: Context, jobId: Long) {
            val request = OneTimeWorkRequestBuilder<ExportWorker>()
                .setInputData(workDataOf(KEY_JOB_ID to jobId))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }

        fun observe(context: Context) = WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(WORK_NAME)

        fun isRunning(info: WorkInfo?) = info != null && !info.state.isFinished
    }
}
