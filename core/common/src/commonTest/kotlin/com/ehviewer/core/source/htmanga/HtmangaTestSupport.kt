package com.ehviewer.core.source.htmanga

/** 在测试里跑挂起代码；commonTest 不能用 runBlocking，各平台 actual 各接各的。 */
internal expect fun runHtmangaTest(block: suspend () -> Unit)
