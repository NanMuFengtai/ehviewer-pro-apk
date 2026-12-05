package com.hippo.ehviewer.ios.source

import com.ehviewer.core.source.Source

/**
 * 装配平台侧的内容源。
 *
 * 为什么要有这个 expect：core 的源实现需要 [com.ehviewer.core.source.SourceHttp]
 * 的具体传输（iOS 是 Ktor Darwin，在 iosMain），而 `App()` 在 commonMain，
 * 不能直接引用 iosMain 的类型。所以这里只留一个开关，实现在各平台。
 */
expect fun installPlatformSources()

/**
 * 当前平台已经装好的源（给设置页显示状态用）。
 * 实现必须幂等，可以重复调用。
 */
expect fun installedSourceIds(): List<String>

/** 把一处装的源统一登记，两边实现共用。 */
internal fun registerSource(source: Source) {
    CoreSources.install(source)
}
