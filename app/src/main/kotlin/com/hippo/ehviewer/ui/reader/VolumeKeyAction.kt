package com.hippo.ehviewer.ui.reader

import android.view.KeyEvent

/**
 * 音量键 → 翻页方向。
 *
 * 抽成纯函数是为了单测钉住映射；真正的按键拦截在 [com.hippo.ehviewer.ui.MainActivity.dispatchKeyEvent]，
 * 因为 Android 的音量键在到达 Compose 节点之前就被 WindowManager policy 消费了，
 * `Modifier.onPreviewKeyEvent` 收不到（实测见 feat/reader-volumekeys 的 commit 说明）。
 */
fun volumeKeyAction(keyCode: Int, inverted: Boolean): PageTurnDirection? = when (keyCode) {
    // 默认：音量+ 上一页、音量- 下一页
    KeyEvent.KEYCODE_VOLUME_UP -> if (inverted) PageTurnDirection.NEXT else PageTurnDirection.PREVIOUS
    KeyEvent.KEYCODE_VOLUME_DOWN -> if (inverted) PageTurnDirection.PREVIOUS else PageTurnDirection.NEXT
    else -> null
}
