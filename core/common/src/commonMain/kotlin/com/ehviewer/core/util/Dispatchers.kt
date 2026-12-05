package com.ehviewer.core.util

import kotlinx.coroutines.CoroutineDispatcher

/**
 * 后台 IO 调度器。
 *
 * `Dispatchers.IO` 只在 JVM 上是公开 API，Kotlin/Native 上它是 internal，
 * 所以 core 的 commonMain 不能直接引用它。这里按平台各给一个实际值：
 * Android/JVM 用 [kotlinx.coroutines.Dispatchers.IO]，iOS 用 Default。
 */
internal expect val ioDispatcher: CoroutineDispatcher
