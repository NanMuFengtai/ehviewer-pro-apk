package com.hippo.ehviewer.ios.source

actual fun installPlatformSources() {
    IosSources.install()
}

actual fun installedSourceIds(): List<String> = CoreSources.ids().map { it.key }
