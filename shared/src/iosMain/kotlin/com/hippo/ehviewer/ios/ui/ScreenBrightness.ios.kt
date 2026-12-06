package com.hippo.ehviewer.ios.ui

import platform.UIKit.UIScreen

/**
 * 屏幕亮度：iOS 只有 `UIScreen.mainScreen.brightness`（CGFloat，Kotlin 侧是 Double），
 * 没有 Android 那种按窗口覆盖的能力，所以退出阅读器必须还原，否则整个 App 都被改暗。
 */
actual object ScreenBrightness {
    actual fun current(): Float = UIScreen.mainScreen.brightness.toFloat()

    actual fun set(value: Float) {
        // 0.01 是下限：拖到底不至于黑屏，用户还能把滑块拖回来
        UIScreen.mainScreen.brightness = value.coerceIn(0.01f, 1f).toDouble()
    }

    actual fun restore(value: Float) {
        UIScreen.mainScreen.brightness = value.coerceIn(0f, 1f).toDouble()
    }
}
