@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hippo.ehviewer.ios.download

import com.hippo.ehviewer.ios.net.IosLog
import platform.Foundation.NSURL
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIWindow
import platform.UIKit.UIViewController

/**
 * 系统分享 / 存储面板（`UIActivityViewController`）。
 *
 * 用来把导出的 CBZ 交给「存储到文件」或别的 App。**不往 Caches 里塞**：
 * 文件本来就在 Application Support 的下载目录里，分享面板拿的是那个路径。
 */
object CbzShare {

    /** 弹出分享面板；返回 false 表示没找到可用的窗口（比如 App 正在后台）。 */
    fun present(path: String, from: UIViewController? = null): Boolean {
        val app = UIApplication.sharedApplication
        val window = app.keyWindow
            ?: app.windows.filterIsInstance<UIWindow>().firstOrNull()
            ?: return false
        var controller = from ?: window.rootViewController ?: return false
        while (controller.presentedViewController != null) {
            controller = controller.presentedViewController!!
        }
        val url = NSURL.fileURLWithPath(path)
        val sheet = UIActivityViewController(activityItems = listOf(url), applicationActivities = null)
        // iPad 必须给锚点，否则运行期抛异常；iPhone 上是 sheet，不吃这个
        sheet.popoverPresentationController?.sourceView = window
        IosLog.append("[cbz] share $path")
        controller.presentViewController(sheet, animated = true, completion = null)
        return true
    }
}
