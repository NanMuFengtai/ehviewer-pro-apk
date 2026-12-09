package com.hippo.ehviewer.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.hippo.ehviewer.Settings
import java.util.concurrent.TimeUnit

/**
 * 自动同步的调度。
 *
 * 只用 WorkManager 的「唯一周期任务」，不做 `setExpedited`——加急任务会被系统当成
 * 用户可见的紧急工作，同步不是。低优先级靠两件事：
 * 1. 不加 expedited（默认就是普通优先级，系统按 Doze/App Standby 自己去排）；
 * 2. **和下载单向互斥**：下载在进行就让路（见 [SyncWorker]），而不是反过来。
 *
 * 为什么是单向：下载是用户当场点的、要立刻看到进度；同步是后台的、晚半小时没关系。
 * 互相让会让两边都卡住。
 */
object AutoSyncScheduler {
    /**
     * 周期任务的唯一名字。用 `enqueueUniquePeriodicWork` + 同名，
     * 所以反复改设置**不会叠加**出多个任务——这是幂等性的来源。
     */
    const val PERIODIC_WORK_NAME = "webdav-auto-sync"

    /** 按当前设置重排。设置页每次改动都调它一次。 */
    fun apply(context: Context, mode: AutoSyncMode, wifiOnly: Boolean) {
        val wm = WorkManager.getInstance(context)
        when (planFor(mode)) {
            // 关闭、以及「每次启动」都不是周期任务；两种都先撤掉周期那个，
            // 免得用户从「每天」切到「每次启动」之后每天那个还在后台跑。
            AutoSyncPlan.CANCEL, AutoSyncPlan.ON_START -> wm.cancelUniqueWork(PERIODIC_WORK_NAME)
            AutoSyncPlan.PERIODIC -> wm.enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                // UPDATE 而不是 CANCEL_AND_REENQUEUE：换频率/换网络约束时保留已有进度，
                // 不会把刚跑到一半的那次打断重来。
                ExistingPeriodicWorkPolicy.UPDATE,
                periodicRequest(specFor(mode, wifiOnly)),
            )
        }
    }

    fun periodicRequest(spec: AutoSyncSpec): PeriodicWorkRequest {
        val minutes = requireNotNull(spec.periodicMinutes) {
            "不是周期配置（periodicMinutes=null），不该走周期分支"
        }
        require(minutes >= AUTO_SYNC_MIN_PERIODIC_MINUTES) {
            "WorkManager 周期最短 $AUTO_SYNC_MIN_PERIODIC_MINUTES 分钟，实际 $minutes"
        }
        return PeriodicWorkRequestBuilder<SyncWorker>(minutes, TimeUnit.MINUTES)
            .setConstraints(constraintsFor(spec))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, spec.backoffMinutes, TimeUnit.MINUTES)
            .setInputData(SyncWorker.autoInputData())
            .build()
    }

    fun constraintsFor(spec: AutoSyncSpec): Constraints = Constraints.Builder()
        .setRequiredNetworkType(if (spec.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresBatteryNotLow(spec.requiresBatteryNotLow)
        .build()

    /**
     * 「每次启动」：Application.onCreate 里调。
     *
     * 只在设置就是这个模式时跑；一小时内有过的就跳过（见 [shouldSyncOnStart]）——
     * 进程被系统杀、用户切回来也是一次「启动」，不该一小时内同步十遍。
     */
    fun onAppStart(context: Context) {
        val mode = AutoSyncMode.fromPref(Settings.webDavAutoSync.value)
        // 打一行启动时的判定：这条路径是 Application.onCreate 里调的，
        // 不记日志的话「每次启动到底有没有排任务」只能靠推断。
        val lastAuto = Settings.webDavLastAutoSyncAt.value
        val due = shouldSyncOnStart(lastAuto, System.currentTimeMillis())
        com.ehviewer.core.util.logcat("AUTO-SYNC") {
            "启动检查 mode=$mode lastAuto=$lastAuto 该不该跑=$due"
        }
        if (mode != AutoSyncMode.ON_START) return
        if (!due) return
        // replace = true：上一次失败可能让同名任务停在退避里，
        // 这次启动必须真排一次，否则「每次启动」看起来像没生效。
        SyncWorker.enqueue(context, manual = false, replace = true)
    }
}
