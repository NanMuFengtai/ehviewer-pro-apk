package com.hippo.ehviewer.ios.source

/**
 * 装配平台侧的内容源。
 *
 * 为什么要有这个 expect：core 的源实现需要 [com.ehviewer.core.source.SourceHttp]
 * 的具体传输（iOS 是 Ktor Darwin，在 iosMain），而 `App()` 在 commonMain，
 * 不能直接引用 iosMain 的类型。所以这里只留一个开关，实现在各平台。
 */
expect fun installPlatformSources()

/** 重建所有源（设置项变更后调用）。 */
expect fun refreshPlatformSources()

/**
 * 当前平台已经装好的源（给设置页显示状态用）。
 * 实现必须幂等，可以重复调用。
 */
expect fun installedSourceIds(): List<String>

/**
 * 模拟器冒烟用的启动路由（只在 CI 里设，正式包里永远是 null）。
 *
 * 值来自环境变量 `DSH_SMOKE_ROUTE`：`hitomi` 直接进 H 站列表，
 * `hitomi-detail` 直接进 4380650 的详情页。这样 runner 不需要模拟点击就能截到目标页面。
 */
expect fun smokeRoute(): String?

/**
 * 冒烟专用离线开关：`DSH_SMOKE_OFFLINE=1` 时为 true（正式包恒 false）。
 *
 * 只拦 core 的 HTTP 还不够——图片走的是 Coil 自己的网络栈和磁盘缓存，
 * 所以 [App] 里在离线时会把 Coil 的网络 fetcher 和缓存都关掉，
 * 这样「页面还能显示」就只能是读了本地文件。
 */
expect fun smokeOffline(): Boolean
