package com.hippo.ehviewer.ui.reader

import com.hippo.ehviewer.Settings
import kotlin.math.roundToInt

// 阅读器亮度的纯逻辑。
//
// 只改 App 自己窗口的亮度（`WindowManager.LayoutParams.screenBrightness`），
// 不动系统全局亮度设置——退出阅读器、切后台都会还回去。

/** 设置里的「跟随系统」：不覆盖窗口亮度。 */
const val READER_BRIGHTNESS_FOLLOW_SYSTEM = 0

/**
 * 设置值（0..100）→ 窗口亮度覆盖值。
 *
 * - 关闭自定义亮度，或百分比为 [READER_BRIGHTNESS_FOLLOW_SYSTEM]：null，表示跟随系统。
 * - 1..100：0.01..1.0。低于 1% 的输入按 1% 下限处理，屏幕不会黑掉。
 */
fun readerBrightnessOverride(enabled: Boolean, percent: Int): Float? {
    if (!enabled || percent <= READER_BRIGHTNESS_FOLLOW_SYSTEM) return null
    return percent.coerceAtMost(100) / 100f
}

/**
 * 竖滑调亮度：往上滑（[totalDy] 为负）变亮，滑满整个高度改变 100 个百分点。
 *
 * 起手值写 0（跟随系统）时由调用方换成 50，这一步不在这里做：纯函数只负责算数。
 */
fun readerBrightnessAfterDrag(startPercent: Int, totalDy: Float, heightPx: Float): Int {
    if (heightPx <= 0f) return startPercent.coerceIn(1, 100)
    val delta = -(totalDy / heightPx) * 100f
    return (startPercent + delta).roundToInt().coerceIn(1, 100)
}

/**
 * 旧值 → 新值：正数原样搬；负数（当年靠黑蒙层再压暗）折成 1%；0 还是跟随系统。
 */
fun legacyBrightnessToNew(legacy: Int): Int = when {
    legacy > 100 -> 100
    legacy > 0 -> legacy
    // 旧版的负数靠黑蒙层再压暗，新窗口亮度没有这一层，折成 1% 下限
    legacy < 0 -> 1
    else -> READER_BRIGHTNESS_FOLLOW_SYSTEM
}

/**
 * 旧版「自定义亮度」→ 新版 reader_* 的一次性迁移，只跑一次。
 */
@Suppress("DEPRECATION")
fun migrateLegacyReaderBrightness() {
    if (Settings.readerBrightnessMigrated.value) return
    if (Settings.customBrightness.value) {
        Settings.readerCustomBrightness.value = true
        Settings.readerBrightness.value = legacyBrightnessToNew(Settings.customBrightnessValue.value)
    }
    Settings.readerBrightnessMigrated.value = true
}
