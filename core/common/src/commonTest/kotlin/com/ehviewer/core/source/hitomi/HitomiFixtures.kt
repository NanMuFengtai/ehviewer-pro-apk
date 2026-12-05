package com.ehviewer.core.source.hitomi

/** 测试夹具读取。 */
internal expect fun fixtureBytes(name: String): ByteArray?

/**
 * 在测试里跑挂起代码。
 *
 * core 的 commonTest 不能直接用 runBlocking（JVM/Native 才有的 API），
 * 各平台 actual 里各接各的。
 */
internal expect fun runHitomiTest(block: suspend () -> Unit)

internal fun fixture(name: String): ByteArray = fixtureBytes(name) ?: error("测试夹具缺失：$name")

internal fun fixtureText(name: String): String = fixture(name).toString(Charsets.UTF_8)
