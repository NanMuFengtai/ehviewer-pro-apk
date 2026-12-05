package com.ehviewer.core.source.hitomi

import java.io.File
import kotlinx.coroutines.runBlocking

internal actual fun fixtureBytes(name: String): ByteArray? {
    // Gradle 测试的工作目录是模块目录（core/common）；顺手兜住从仓库根跑的情况
    val roots = listOf(
        "src/commonTest/resources/hitomi",
        "core/common/src/commonTest/resources/hitomi",
        "../core/common/src/commonTest/resources/hitomi",
    )
    roots.asSequence()
        .map { File(it, name) }
        .firstOrNull { it.isFile }
        ?.let { return it.readBytes() }
    return FixtureAnchor::class.java.classLoader?.getResourceAsStream("hitomi/$name")?.use { it.readBytes() }
}

internal actual fun runHitomiTest(block: suspend () -> Unit) {
    runBlocking { block() }
}

private object FixtureAnchor
