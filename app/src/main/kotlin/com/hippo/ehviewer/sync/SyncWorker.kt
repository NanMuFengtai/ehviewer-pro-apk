package com.hippo.ehviewer.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters

/**
 * 一次性同步任务。
 *
 * 用 WorkManager 而不是在页面上直接跑协程：设置页一退出协程就被取消，同步可能停在半路
 * （本机日志已经推了一半、合并没做）。周期同步（自动同步）还没做，那要先解决被系统杀和抢网络的问题。
 */
class SyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = runCatching { SyncRunner.run() }.fold(
        onSuccess = { Result.success() },
        onFailure = { error ->
            // 同步失败时把原因写进 App 日志：WorkManager 的日志默认是关的，
            // 用户报「同步失败」时只有这一行能定位问题。
            com.hippo.ehviewer.util.AppLog.e("SYNC", "同步失败：${error.javaClass.simpleName}: ${error.message}", error)
            // 网络/服务端问题可以重试；配置不全（没填地址之类）重试也没用
            if (error is IllegalArgumentException || error is IllegalStateException) Result.failure() else Result.retry()
        },
    )

    companion object {
        const val WORK_NAME = "webdav-sync"

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }

        fun observe(context: Context) = WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(WORK_NAME)

        fun isFinished(info: WorkInfo?) = info != null && info.state.isFinished
    }
}
