package com.hippo.ehviewer.ios.download

import com.hippo.ehviewer.ios.net.IosLog
import platform.UIKit.UIBackgroundTaskIdentifier
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UIKit.UIApplication

/**
 * iOS 的 `beginBackgroundTask` 实现。
 *
 * 用法：下载开始 `begin()` 拿 token，结束时 `end(token)`。
 * 到期（宽限期用完）系统会调 expiration handler，这里只记一条日志——
 * 协程会被系统挂起，回前台继续，不需要在这里做清理。
 */
actual object BackgroundTask {

    actual fun begin(): Long {
        val application = UIApplication.sharedApplication
        var token: UIBackgroundTaskIdentifier = UIBackgroundTaskInvalid
        token = application.beginBackgroundTaskWithExpirationHandler {
            // 宽限期到了：系统马上挂起进程，这里只留个痕迹，协程回来会自己续
            IosLog.append("[download] background task expired")
            if (token != UIBackgroundTaskInvalid) {
                application.endBackgroundTask(token)
            }
        }
        if (token == UIBackgroundTaskInvalid) {
            IosLog.append("[download] beginBackgroundTask 没拿到 token")
            return 0L
        }
        return token.toLong()
    }

    actual fun end(token: Long) {
        if (token == 0L) return
        val application = UIApplication.sharedApplication
        val id = token.toULong()
        if (id != UIBackgroundTaskInvalid) {
            application.endBackgroundTask(id)
        }
    }
}
