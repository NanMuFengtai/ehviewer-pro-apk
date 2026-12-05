package com.ehviewer.core.source.hitomi

import kotlinx.coroutines.runBlocking

/** iOS 侧暂不跑 hitomi 的单测（夹具走 JVM 文件系统），这里只保证 test 源集能编译。 */
internal actual fun fixtureBytes(name: String): ByteArray? = null

internal actual fun runHitomiTest(block: suspend () -> Unit) {
    runBlocking { block() }
}
