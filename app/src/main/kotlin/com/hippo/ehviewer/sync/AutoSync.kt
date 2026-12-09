package com.hippo.ehviewer.sync

// 自动同步的纯逻辑：频率 → 调度参数、失败计数 → 要不要提示。
//
// 全部是纯函数/纯数据，不碰 Android、不碰 WorkManager——
// 「周期配置映射成什么参数」和「失败几次才提示」这种事必须能单测，
// 否则只能靠推一次 CI、等 WorkManager 真跑起来才知道对不对。

/** 自动同步频率。默认 [OFF]：自动联网不该替用户默认打开。 */
enum class AutoSyncMode(val pref: Int, val label: String) {
    OFF(0, "关闭"),
    DAILY(1, "每天"),
    EVERY_12H(2, "每 12 小时"),
    ON_START(3, "每次启动"),
    ;

    companion object {
        fun fromPref(value: Int): AutoSyncMode = entries.firstOrNull { it.pref == value } ?: OFF
    }
}

/** 调度形态：要么撤掉，要么周期任务，要么只在 App 启动时跑一次。 */
enum class AutoSyncPlan { CANCEL, PERIODIC, ON_START }

/**
 * 调度参数。纯数据，单测直接比它，不需要 WorkManager 的 Context。
 *
 * @param periodicMinutes 周期长度；null 表示不是周期任务
 * @param wifiOnly 只在非计费网络跑（`NetworkType.UNMETERED`），否则 `CONNECTED`
 * @param requiresBatteryNotLow 电量低时不跑——同步不是急事，别在快没电时耗
 * @param backoffMinutes 失败退避起点，指数退避
 */
data class AutoSyncSpec(
    val periodicMinutes: Long?,
    val wifiOnly: Boolean,
    val requiresBatteryNotLow: Boolean = true,
    val backoffMinutes: Long = 30,
    val onAppStart: Boolean = false,
)

fun planFor(mode: AutoSyncMode): AutoSyncPlan = when (mode) {
    AutoSyncMode.OFF -> AutoSyncPlan.CANCEL
    AutoSyncMode.DAILY, AutoSyncMode.EVERY_12H -> AutoSyncPlan.PERIODIC
    AutoSyncMode.ON_START -> AutoSyncPlan.ON_START
}

fun specFor(mode: AutoSyncMode, wifiOnly: Boolean): AutoSyncSpec = when (mode) {
    AutoSyncMode.OFF -> AutoSyncSpec(periodicMinutes = null, wifiOnly = wifiOnly)
    AutoSyncMode.DAILY -> AutoSyncSpec(periodicMinutes = 24 * 60, wifiOnly = wifiOnly)
    AutoSyncMode.EVERY_12H -> AutoSyncSpec(periodicMinutes = 12 * 60, wifiOnly = wifiOnly)
    AutoSyncMode.ON_START -> AutoSyncSpec(periodicMinutes = null, wifiOnly = wifiOnly, onAppStart = true)
}

/**
 * WorkManager 的周期任务最短 15 分钟。12 小时和 24 小时都远在其上，
 * 这条常量放在这里是为了让「以后有人加一个『每 5 分钟』的选项」时单测能拦住。
 */
const val AUTO_SYNC_MIN_PERIODIC_MINUTES = 15L

/** 连续失败几次才提示一次。到了就提示、然后把计数归零，所以是「每连续两次一次」。 */
const val AUTO_SYNC_NOTIFY_AFTER_FAILURES = 2

fun shouldNotifyFailure(streak: Int): Boolean = streak >= AUTO_SYNC_NOTIFY_AFTER_FAILURES

/**
 * 「每次启动」的最小间隔。
 *
 * 进程启动 ≠ 用户想同步：切出去被系统杀了、切回来就是一次「启动」，
 * 一小时里重启十次不该跑十次同步。所以上次自动同步在一小时内就跳过。
 */
const val AUTO_SYNC_ON_START_MIN_INTERVAL_MS = 60 * 60 * 1000L

fun shouldSyncOnStart(lastAutoSyncAt: Long, now: Long): Boolean = lastAutoSyncAt <= 0L || now - lastAutoSyncAt >= AUTO_SYNC_ON_START_MIN_INTERVAL_MS

fun autoSyncSummary(mode: AutoSyncMode, wifiOnly: Boolean, lastAutoSyncAt: Long): String {
    if (mode == AutoSyncMode.OFF) return "关闭 · 只在点「立即同步」时同步"
    val net = if (wifiOnly) "仅 Wi-Fi" else "任意网络"
    val last = if (lastAutoSyncAt <= 0L) "还没跑过" else "上次 ${formatTimestamp(lastAutoSyncAt)}"
    return "${mode.label} · $net · $last"
}

private fun formatTimestamp(ms: Long): String = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
    .format(java.util.Date(ms))
