package com.hippo.ehviewer.ios.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.createImageBitmap

/**
 * iOS 的解码实现：Compose（skiko）自带的 `createImageBitmap`。
 *
 * 它直接走 Skia 的 `Image.makeFromEncoded`，不解码时不做尺寸缩放（和 Android 预取一样是原图），
 * 失败（坏文件、不支持的格式）返回 null，预取就当没命中。
 */
actual fun decodePageBitmap(bytes: ByteArray): ImageBitmap? =
    runCatching { createImageBitmap(bytes) }.getOrNull()
