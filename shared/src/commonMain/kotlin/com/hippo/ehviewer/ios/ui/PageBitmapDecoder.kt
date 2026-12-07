package com.hippo.ehviewer.ios.ui

import androidx.compose.ui.graphics.ImageBitmap

/**
 * 把一张图片的字节解码成 [ImageBitmap]。
 *
 * 预取要的是「解码结果」而不是字节：iOS 的阅读页是 `AsyncImage(model = ByteArray)`，
 * Coil 对 ByteArray 没有稳定的内存缓存键，每次组合都会重新解码。
 *
 * 解码用的是 Compose 自己的 `createImageBitmap`（skiko 平台实现），不另开一条 Coil loader：
 * 少一份缓存、少一处组件注册，错的话也只是预取没命中，退回正常的读盘 + Coil 解码。
 *
 * 解不出来返回 null，调用方按「没预取」处理。
 */
expect fun decodePageBitmap(bytes: ByteArray): ImageBitmap?
