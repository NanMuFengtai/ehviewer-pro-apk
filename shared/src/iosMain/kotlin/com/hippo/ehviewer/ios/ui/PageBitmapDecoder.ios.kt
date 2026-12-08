package com.hippo.ehviewer.ios.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.ehviewer.core.reader.DecodedImage
import com.hippo.ehviewer.ios.net.IosLog
import org.jetbrains.skia.Image

/**
 * iOS 的解码实现：Skia 解码 → Compose 的 `ImageBitmap`。
 *
 * 用的是 `androidx.compose.ui.graphics.toComposeImageBitmap`（ui-graphics 的 skiko 实现，
 * 公共 API）。不要用同文件里的 `createImageBitmap(bytes)`：那是 `internal`。
 *
 * **两道闸**（和 Android 的 `isDecodedImageUsable` 同口径，规则在 core 的 [DecodedImage]）：
 *
 * 1. 先看 Skia 给出的宽高（`Image.width/height` 不用解像素，是头部读出来的），
 *    1×1 / 0 宽 / 2 万像素以上 / 总像素超 40MP 一律当不可用——避免「截断图解出灰图」和
 *    「10000×10000 图解出 400MB 位图」两件事；
 * 2. 通过之后才真正解像素。
 */
actual fun decodePageBitmap(bytes: ByteArray): ImageBitmap? {
    val image = runCatching { Image.makeFromEncoded(bytes) }.getOrNull() ?: return null
    val width = image.width
    val height = image.height
    if (!DecodedImage.isUsable(width, height)) {
        IosLog.append("[decode] unusable ${width}x$height bytes=${bytes.size}")
        return null
    }
    return runCatching { image.toComposeImageBitmap() }
        .onFailure { IosLog.append("[decode] failed ${it.message}") }
        .getOrNull()
}
