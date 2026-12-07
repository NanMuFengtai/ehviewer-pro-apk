package com.hippo.ehviewer.ios.net

import com.ehviewer.core.source.SourceHttp
import com.hippo.ehviewer.ios.source.IosSources

/** iOS 实现：就是 [IosSources.http]（带离线开关的那一个），不另建客户端。 */
actual object AppHttp {
    actual val client: SourceHttp get() = IosSources.http
}
