package com.hippo.ehviewer.ui.reader

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 「退出阅读器、回列表」的动作。
 *
 * 阅读器的错误页要给「重试」和「回列表」两个出口，但错误页在 `PagerItem` 里，
 * 离带 `navigator` 的外层隔了 GalleryPager / 三种 viewer 四五层。为了一个按钮
 * 把回调一路穿下去，改的是四个人都在动的阅读器 UI；用 CompositionLocal 提供，
 * 只在这一层注入一次，`PagerItem` 直接取。
 *
 * 默认 null = 没有提供（比如别处复用 PagerItem 的场合），那时错误页只显示「重试」。
 */
val LocalReaderExit = staticCompositionLocalOf<(() -> Unit)?> { null }
