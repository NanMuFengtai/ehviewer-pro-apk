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
        // iPad 上必须给锚点，否则运行期抛异常；iPhone 上是 sheet，不吃这个
        sheet.popoverPresentationController?.sourceView = window
        IosLog.append("[cbz] share $path")
        controller.presentViewController(sheet, animated = true, completion = null)
        return true
    }
}
