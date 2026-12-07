package com.hippo.ehviewer.ios.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Image

/**
 * iOS 的解码实现：Skia 解码 → Compose 的 `ImageBitmap`。
 *
 * 用的是 `androidx.compose.ui.graphics.toComposeImageBitmap`（ui-graphics 的 skiko 实现，
 * 公共 API）。不要用同文件里的 `createImageBitmap(bytes)`：那是 `internal`，
 * 在本模块里访问不到（试过，编不过）。
 *
 * 不做尺寸缩放的预解码，和 Android 预取一样按原图；坏文件 / 不支持的格式返回 null，
 * 预取就当没命中，退回正常的读盘 + Coil 解码。
 */
actual fun decodePageBitmap(bytes: ByteArray): ImageBitmap? =
    runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
