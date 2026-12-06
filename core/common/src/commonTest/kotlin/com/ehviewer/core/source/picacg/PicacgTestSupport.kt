package com.ehviewer.core.source.picacg

/**
 * 在测试里跑挂起代码。
 *
 * commonTest 不能直接用 runBlocking（JVM/Native 才有），各平台 actual 各接各的。
 */
internal expect fun runPicacgTest(block: suspend () -> Unit)
