package com.ehviewer.core.source.picacg

/**
 * iOS 侧读不到 JVM 文件系统上的夹具，返回 null；
 * [PicacgRecordedFixturesTest] 会因此跳过（和 hitomi 的处理一致）。
 */
internal actual fun picacgFixtureBytes(name: String): ByteArray? = null
