package com.ehviewer.core.util

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * iOS 上没有 JDK 那套 IO 线程池，`Dispatchers.IO` 是 internal 的。
 * Default 共享的线程池已经是后台线程，网络/文件都交给它，够用。
 */
internal actual val ioDispatcher: CoroutineDispatcher
    get() = Dispatchers.Default
