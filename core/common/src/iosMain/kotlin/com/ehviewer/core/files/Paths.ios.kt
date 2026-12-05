package com.ehviewer.core.files

import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import okio.Path as OkioPath

/**
 * iOS 的读写实现。
 *
 * 原来这文件直接拿 okio 的 FileSystem.source() 去接 kotlinx.io 的 Source/Sink，
 * 类型对不上（expect 里用的是 kotlinx.io 的类型），从来没在 iOS 上编过所以一直没暴露。
 * 这里改用 kotlinx.io 自己的 SystemFileSystem，和 expect 的类型保持一致。
 */
actual inline fun <T> OkioPath.read(f: Source.() -> T): T =
    SystemFileSystem.source(Path(toString())).buffered().use(f)

actual inline fun <T> OkioPath.write(f: Sink.() -> T): T =
    SystemFileSystem.sink(Path(toString())).buffered().use(f)
