package com.hippo.ehviewer.ios.source

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.getenv

actual fun installPlatformSources() {
    IosSources.install()
}

actual fun refreshPlatformSources() {
    IosSources.reinstall()
}

actual fun installedSourceIds(): List<String> = CoreSources.ids().map { it.key }

/**
 * `xcrun simctl launch` 用 `SIMCTL_CHILD_DSH_SMOKE_ROUTE=...` 传进来；
 * 正式运行（从桌面点开）没有这个变量，返回 null。
 */
@OptIn(ExperimentalForeignApi::class)
actual fun smokeRoute(): String? = getenv("DSH_SMOKE_ROUTE")?.toKString()?.trim()?.takeIf { it.isNotEmpty() }

@OptIn(ExperimentalForeignApi::class)
actual fun smokeOffline(): Boolean = getenv("DSH_SMOKE_OFFLINE")?.toKString()?.trim() == "1"
