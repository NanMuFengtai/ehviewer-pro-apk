package com.hippo.ehviewer.ios.net

import com.ehviewer.core.source.SourceHttp

/**
 * commonMain 能拿到的传输层。
 *
 * 为什么要有这一层：core 的源用 [SourceHttp]，但具体的实现（`IosSources.http`）在 iosMain，
 * commonMain 里的下载引擎要用它，又不能直接引用 iosMain 的 object，所以留一个 expect。
 *
 * iOS 侧就是全 App 复用的那一个实例（带离线开关），别在这里另建客户端——连接池/超时/UA 会不一致。
 */
expect object AppHttp {
    val client: SourceHttp
}
