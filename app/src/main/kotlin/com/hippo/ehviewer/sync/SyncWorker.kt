package com.hippo.ehviewer.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.download.DownloadManager

/**
 * 一次性同步任务。
 *
 * 用 WorkManager 而不是在页面上直接跑协程：设置页一退出协程就被取消，同步可能停在半路
 * （本机日志已经推了一半、合并没做）。
 *
 * 同一个 Worker 既跑**手动**同步（设置页「立即同步」）也跑**自动**同步（周期任务 /
 * 每次启动），区别在 [KEY_MANUAL]：自动那条要给下载让路、要记连续失败次数、冲突时要发通知；
 * 手动那条用户在界面上看着，不该被这些东西打扰。
 */
class SyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    private val manual: Boolean get() = inputData.getBoolean(KEY_MANUAL, true)

    override suspend fun doWork(): Result {
        // 自动同步给下载让路。**单向**：下载是用户当场点的、要立刻看到进度；
        // 同步是后台的，晚半小时没事。互相让会让两边都卡住。
        // 用 WorkManager 自己的退避重排，不 sleep 占着线程。
        if (!manual && DownloadManager.isBusy) {
            logcat("AUTO-SYNC") { "下载进行中，这次让路，稍后按退避重试" }
            return Result.retry()
        }

        return runCatching { SyncRunner.run() }.fold(
            onSuccess = {
                markAutoSyncSucceeded()
                Result.success()
            },
            onFailure = { error ->
                // 同步失败时把原因写进 App 日志：WorkManager 的日志默认是关的，
                // 用户报「同步失败」时只有这一行能定位问题。
                com.hippo.ehviewer.util.AppLog.e("SYNC", "同步失败：${error.javaClass.simpleName}: ${error.message}", error)
                // 网络/服务端问题可以重试；配置不全（没填地址之类）重试也没用
                if (error is IllegalArgumentException || error is IllegalStateException) {
                    markAutoSyncFailed()
                    Result.failure()
                } else {
                    markAutoSyncFailed()
                    Result.retry()
                }
            },
        )
    }

    /** 自动那次成功后：记时间、清失败计数、有冲突才提示。 */
    private fun markAutoSyncSucceeded() {
        if (!manual) {
            Settings.webDavLastAutoSyncAt.value = System.currentTimeMillis()
            Settings.webDavAutoSyncFailStreak.value = 0
            AutoSyncNotifier.notifyConflictsIfAny()
        }
    }

    /**
     * 自动那次失败后：连续到阈值才提示一次，提示完归零。
     *
     * 为什么不是每次都提示：网络偶尔抖一下是常态，后台任务反复弹通知只会让人关掉通知权限；
     * 但一直不成功得说一声。所以「每连续两次一次」，而且手动同步失败不计数——
     * 手动那条用户当场就看到结果了。
     */
    private fun markAutoSyncFailed() {
        if (manual) return
        val streak = Settings.webDavAutoSyncFailStreak.value + 1
        if (shouldNotifyFailure(streak)) {
            AutoSyncNotifier.notifyRepeatedFailure(streak)
            Settings.webDavAutoSyncFailStreak.value = 0
        } else {
            Settings.webDavAutoSyncFailStreak.value = streak
        }
    }

    companion object {
        const val WORK_NAME = "webdav-sync"

        /** 这次是不是用户手动点的。缺省 true：手工调用一律按手动算（不被下载挡住）。 */
        const val KEY_MANUAL = "manual"

        fun autoInputData(): Data = Data.Builder().putBoolean(KEY_MANUAL, false).build()

        /**
         * @param manual true = 设置页「立即同步」，false = 自动同步（周期任务 / 每次启动）
         * @param replace 同名任务还在排队（比如上次失败进了退避）时，要不要顶掉它重排。
         *   手动同步用 false（KEEP：已经有一个在跑就别再排）；
         *   **「每次启动」用 true**——用户重启了 App 就该真跑一次，不该因为上一次失败
         *   进了 30 分钟指数退避而什么都不发生（实测踩到：force-stop 之后重启，
         *   任务一直 ENQUEUED，看起来像「每次启动」没生效）。
         */
        fun enqueue(context: Context, manual: Boolean = true, replace: Boolean = false) {
            val builder = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                )
            if (!manual) {
                // 自动那次跟着设置里的网络约束和退避走。
                // 这里不管频次（`periodicMinutes` 对一次性任务是 null）：约束只看
                // 「能不能用流量」「电量低不低」，两种自动模式共用一份。
                val spec = AutoSyncSpec(
                    periodicMinutes = null,
                    wifiOnly = Settings.webDavAutoSyncWifiOnly.value,
                )
                builder
                    .setConstraints(AutoSyncScheduler.constraintsFor(spec))
                    .setBackoffCriteria(
                        androidx.work.BackoffPolicy.EXPONENTIAL,
                        spec.backoffMinutes,
                        java.util.concurrent.TimeUnit.MINUTES,
                    )
                    .setInputData(autoInputData())
            }
            val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, builder.build())
        }

        fun observe(context: Context) = WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(WORK_NAME)

        fun isFinished(info: WorkInfo?) = info != null && info.state.isFinished
    }
}
