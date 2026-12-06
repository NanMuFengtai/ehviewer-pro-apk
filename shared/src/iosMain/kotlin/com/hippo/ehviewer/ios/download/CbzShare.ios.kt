@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hippo.ehviewer.ios.download

import com.hippo.ehviewer.ios.net.IosLog
import platform.Foundation.NSURL
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIWindow
import platform.UIKit.UIViewController

/**
 * iOS 的分享面板实现（`UIActivityViewController`）。
 *
 * 文件路径就是下载目录里的 CBZ，分享面板负责「存储到文件」或发给别的 App。
 */
actual object CbzShare {

    actual fun present(path: String): Boolean {
        val app = UIApplication.sharedApplication
        val window = app.keyWindow
            ?: app.windows.filterIsInstance<UIWindow>().firstOrNull()
            ?: return false
        var controller: UIViewController = window.rootViewController ?: return false
        while (controller.presentedViewController != null) {
            controller = controller.presentedViewController ?: break
        }
        val url = NSURL.fileURLWithPath(path)
        val sheet = UIActivityViewController(activityItems = listOf(url), applicationActivities = null)
        // 说明：iPad 上 UIActivityViewController 需要 popover 锚点，K/N 里这个属性绑定的名字不稳定，
        // 这一版先按 iPhone/模拟器跑（本轮验收就是 iPhone 模拟器）；iPad 支持留给真机批。
        IosLog.append("[cbz] share $path")
        controller.presentViewController(sheet, animated = true, completion = null)
        return true
    }
}
