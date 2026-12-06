package com.hippo.ehviewer.ios.ui

/**
 * 阅读器亮度（iOS 只能改屏幕亮度，不能改窗口）。
 *
 * 实现：`UIScreen.mainScreen.brightness`（0..1）。
 * 约定：进阅读器时先 [current] 存原值，退出时 [restore] 回去；[set] 的下限是 0.01，
 * 免得用户把滑块拖到底把屏幕调黑找不回来。
 */
expect object ScreenBrightness {
    /** 当前屏幕亮度（0..1）。 */
    fun current(): Float

    /** 设置亮度，下限 0.01。 */
    fun set(value: Float)

    /** 恢复成进阅读器前的值。 */
    fun restore(value: Float)
}
