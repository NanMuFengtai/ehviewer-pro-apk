package com.hippo.ehviewer.sync

import androidx.work.NetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自动同步的纯逻辑：频率 → 调度参数、约束、失败提示阈值、每次启动的最小间隔。
 *
 * 为什么不测到 `PeriodicWorkRequest` 那一层：构造它要 WorkManager 的类加载和 Context，
 * JVM 单测里得挂 Robolectric，为一个「间隔填 1440 还是 720」的映射不值当。
 * 所以把能出错的判断全收进 `specFor` / `constraintsFor` 的输入侧，WorkRequest 只做搬运。
 * 约束本身（`NetworkType`、`requiresBatteryNotLow`）在这里是真对象，测的就是它。
 */
class AutoSyncTest {

    // ---- 频率 → 调度形态 ----

    @Test
    fun offCancelsEverything() {
        assertEquals(AutoSyncPlan.CANCEL, planFor(AutoSyncMode.OFF))
        val spec = specFor(AutoSyncMode.OFF, wifiOnly = true)
        assertNull("关闭时不该有周期", spec.periodicMinutes)
        assertFalse("关闭时不该按启动跑", spec.onAppStart)
    }

    @Test
    fun dailyIs1440Minutes() {
        assertEquals(AutoSyncPlan.PERIODIC, planFor(AutoSyncMode.DAILY))
        assertEquals(24L * 60, specFor(AutoSyncMode.DAILY, wifiOnly = false).periodicMinutes)
    }

    @Test
    fun every12hIs720Minutes() {
        assertEquals(AutoSyncPlan.PERIODIC, planFor(AutoSyncMode.EVERY_12H))
        assertEquals(12L * 60, specFor(AutoSyncMode.EVERY_12H, wifiOnly = false).periodicMinutes)
    }

    @Test
    fun onStartIsNotPeriodic() {
        assertEquals(AutoSyncPlan.ON_START, planFor(AutoSyncMode.ON_START))
        val spec = specFor(AutoSyncMode.ON_START, wifiOnly = true)
        assertNull("每次启动不是周期任务", spec.periodicMinutes)
        assertTrue("要走启动那条路", spec.onAppStart)
    }

    @Test
    fun everyPeriodicModeIsAboveWorkManagerMinimum() {
        // WorkManager 周期最短 15 分钟。以后有人加「每 5 分钟」这种选项，这条会先红。
        listOf(AutoSyncMode.DAILY, AutoSyncMode.EVERY_12H).forEach { mode ->
            val minutes = specFor(mode, wifiOnly = true).periodicMinutes
            assertTrue("$mode 的周期 $minutes 低于 WorkManager 下限", minutes!! >= AUTO_SYNC_MIN_PERIODIC_MINUTES)
        }
    }

    @Test
    fun prefRoundTripsAndUnknownFallsBackToOff() {
        AutoSyncMode.entries.forEach { assertEquals(it, AutoSyncMode.fromPref(it.pref)) }
        // 老版本/脏值读出来当关闭，不能变成「每次启动」那种会自己联网的模式
        assertEquals(AutoSyncMode.OFF, AutoSyncMode.fromPref(-1))
        assertEquals(AutoSyncMode.OFF, AutoSyncMode.fromPref(99))
    }

    @Test
    fun repeatedApplyIsIdempotent() {
        // 幂等靠两件事，都是结构性的、只能在这里断言到：
        // 1. 同一模式永远算出同一份 plan/spec（纯函数，无隐藏状态）；
        // 2. 调度用**同一个唯一名字** + ExistingPeriodicWorkPolicy.UPDATE，
        //    所以重复 apply 是「改那一个」，不是「再加一个」。
        AutoSyncMode.entries.forEach { mode ->
            assertEquals(mode.name, planFor(mode), planFor(mode))
            assertEquals(mode.name, specFor(mode, true), specFor(mode, true))
        }
        // 关掉和「每次启动」都走 cancel 同一个名字，切成这两种之间来回点不会留下周期任务
        assertEquals(planFor(AutoSyncMode.OFF), planFor(AutoSyncMode.OFF))
        assertEquals(AutoSyncPlan.CANCEL, planFor(AutoSyncMode.OFF))
        assertEquals(AutoSyncPlan.ON_START, planFor(AutoSyncMode.ON_START))
    }

    // ---- 约束 ----

    @Test
    fun wifiOnlyMapsToUnmeteredAndAnyNetworkMapsToConnected() {
        val wifi = AutoSyncScheduler.constraintsFor(specFor(AutoSyncMode.DAILY, wifiOnly = true))
        assertEquals(NetworkType.UNMETERED, wifi.requiredNetworkType)
        val any = AutoSyncScheduler.constraintsFor(specFor(AutoSyncMode.DAILY, wifiOnly = false))
        assertEquals(NetworkType.CONNECTED, any.requiredNetworkType)
    }

    @Test
    fun batteryNotLowIsAlwaysRequired() {
        listOf(true, false).forEach { wifi ->
            val c = AutoSyncScheduler.constraintsFor(specFor(AutoSyncMode.EVERY_12H, wifiOnly = wifi))
            assertTrue("电量低时不该跑自动同步（wifiOnly=$wifi）", c.requiresBatteryNotLow())
        }
    }

    // ---- 失败提示阈值 ----

    @Test
    fun notifyOnlyAfterTwoConsecutiveFailures() {
        assertFalse("第一次失败不打扰", shouldNotifyFailure(1))
        assertTrue("连续第二次要提示", shouldNotifyFailure(2))
        assertTrue("第三次也算（正常流程里第二次就归零了，这里只保证不丢提示）", shouldNotifyFailure(3))
    }

    @Test
    fun streakResetsAfterNotifying() {
        // 模拟 Worker 里的计数流转：1 不提示、2 提示后归零、再两次才又提示
        var streak = 0
        val notified = mutableListOf<Int>()
        repeat(4) {
            streak += 1
            if (shouldNotifyFailure(streak)) {
                notified += streak
                streak = 0
            }
        }
        assertEquals("四次失败应该只提示两次（每连续两次一次）", listOf(2, 2), notified)
        assertEquals(0, streak)
    }

    // ---- 每次启动的最小间隔 ----

    @Test
    fun firstStartAlwaysSyncs() {
        assertTrue(shouldSyncOnStart(lastAutoSyncAt = 0L, now = 1_000_000L))
    }

    @Test
    fun restartWithinAnHourIsSkipped() {
        val now = 10_000_000L
        assertFalse(
            "半小时前刚同步过，进程被杀后重启不该再跑",
            shouldSyncOnStart(lastAutoSyncAt = now - 30 * 60 * 1000L, now = now),
        )
        assertTrue(
            "刚好一小时后可以再跑",
            shouldSyncOnStart(lastAutoSyncAt = now - AUTO_SYNC_ON_START_MIN_INTERVAL_MS, now = now),
        )
    }

    // ---- 摘要文案 ----

    @Test
    fun summarySaysOffWhenDisabled() {
        assertEquals("关闭 · 只在点「立即同步」时同步", autoSyncSummary(AutoSyncMode.OFF, true, 0L))
    }

    @Test
    fun summaryMentionsNeverRunYet() {
        val s = autoSyncSummary(AutoSyncMode.DAILY, wifiOnly = true, lastAutoSyncAt = 0L)
        assertTrue(s, s.contains("每天") && s.contains("仅 Wi-Fi") && s.contains("还没跑过"))
    }

    // ---- 冲突通知 ----

    @Test
    fun conflictCountHandlesEmptyAndBrokenJson() {
        assertEquals(0, AutoSyncNotifier.conflictCount(null))
        assertEquals(0, AutoSyncNotifier.conflictCount(""))
        assertEquals(0, AutoSyncNotifier.conflictCount("不是 JSON"))
        assertEquals(0, AutoSyncNotifier.conflictCount("[]"))
        assertEquals(2, AutoSyncNotifier.conflictCount("""[{"entity":"gallery"},{"entity":"progress"}]"""))
    }
}
