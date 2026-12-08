package com.hippo.ehviewer.sync

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 「设置同步」向导的确定性入口。
 *
 * 为什么要它：向导是三步 UI，验证要连点三次按钮；5558 那台在 Dialog 里丢点击、
 * 还白屏了四五次，整条路根本走不下去。这里把三步**同一个函数**跑一遍——
 * `SyncWizardActions` 就是 UI 调的，没有第二条实现，所以验的是产品逻辑而不是替身。
 *
 * 它验的是：
 * 1. 测试连接成功（不是「点了」）；
 * 2. 首次同步成功；
 * 3. `deviceId` / `maxSeq` / `lastSyncAt` 三个 key 都初始化好（设置页不再显示一堆 0）。
 *
 * 它**不验**：键盘、按钮可点性、Dialog 布局——那些是设备交互，归 UI 冒烟。
 *
 * ```
 * R=moe.tarsin.ehviewer.pro.debug.test/androidx.test.runner.AndroidJUnitRunner
 * adb shell am instrument -w -e class com.hippo.ehviewer.sync.SyncWizardHarnessTest#runWizard \
 *   -e url http://10.0.2.2:18096 $R
 * ```
 */
@RunWith(AndroidJUnit4::class)
class SyncWizardHarnessTest {
    private val tag = "SYNC-WIZARD"

    @Test
    fun runWizard() = runBlocking<Unit> {
        val url = argValue("url") ?: "http://10.0.2.2:18096"
        val user = argValue("user") ?: ""
        val password = argValue("password") ?: ""

        SyncWizardActions.saveConnection(url, user, password)
        Log.i(tag, "STEP1 saved url=$url user=${user.ifEmpty { "-" }}")

        val test = SyncWizardActions.testConnection()
        Log.i(
            tag,
            "STEP2 ok=${test.ok} kind=${test.serverKind} writable=${test.writable} " +
                "latencyMs=${test.latencyMs} msg=${test.message}",
        )
        check(test.ok) { "测试连接失败：${test.message}" }

        val report = SyncWizardActions.firstSync()
        Log.i(
            tag,
            "STEP3 pushed=${report.pushedOps} pulled=${report.pulledOps} applied=${report.appliedRecords} " +
                "devices=${report.devices} maxSeq=${report.maxSeq}",
        )

        val snapshot = SyncWizardActions.snapshot()
        Log.i(
            tag,
            "SETTINGS deviceId=${snapshot.deviceId} maxSeq=${snapshot.maxSeq} " +
                "lastSyncAt=${snapshot.lastSyncAt} lastResult=${snapshot.lastResult}",
        )
        check(snapshot.initialized) {
            "三个 key 没初始化全：deviceId=${snapshot.deviceId} " +
                "maxSeq=${snapshot.maxSeq} lastSyncAt=${snapshot.lastSyncAt}"
        }
        // lastSyncAt 应该是「刚刚」，不是 0 也不是未来
        val now = System.currentTimeMillis()
        check(snapshot.lastSyncAt in (now - 10 * 60_000)..(now + 60_000)) {
            "lastSyncAt 不合理：${snapshot.lastSyncAt}（now=$now）"
        }
        Log.i(tag, "WIZARD PASS deviceId=${snapshot.deviceId} maxSeq=${snapshot.maxSeq}")
    }

    /** 只看三个 key 的当前值，不跑流程。 */
    @Test
    fun dumpSettings() = runBlocking<Unit> {
        val snapshot = SyncWizardActions.snapshot()
        Log.i(
            tag,
            "DUMP deviceId=${snapshot.deviceId} maxSeq=${snapshot.maxSeq} " +
                "lastSyncAt=${snapshot.lastSyncAt} initialized=${snapshot.initialized} " +
                "lastResult=${snapshot.lastResult}",
        )
    }

    private fun argValue(key: String): String? = InstrumentationRegistry.getArguments().getString(key)
}
