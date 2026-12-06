package com.ehviewer.core.source.picacg

import java.io.File

internal actual fun picacgFixtureBytes(name: String): ByteArray? {
    // Gradle 测试的工作目录是模块目录（core/common）；顺手兜住从仓库根跑的情况
    val roots = listOf(
        "src/commonTest/resources/picacg",
        "core/common/src/commonTest/resources/picacg",
        "../core/common/src/commonTest/resources/picacg",
    )
    roots.asSequence()
        .map { File(it, name) }
        .firstOrNull { it.isFile }
        ?.let { return it.readBytes() }
    return PicacgFixtureAnchor::class.java.classLoader?.getResourceAsStream("picacg/$name")?.use { it.readBytes() }
}

private object PicacgFixtureAnchor
