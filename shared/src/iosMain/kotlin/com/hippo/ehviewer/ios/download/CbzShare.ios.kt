@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hippo.ehviewer.ios.download

import com.hippo.ehviewer.ios.net.IosLog
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSURL
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIPopoverArrowDirectionUnknown
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow

/**
 * iOS 的分享面板实现（`UIActivityViewController`）。
 *
 * 文件路径就是下载目录里的 CBZ，分享面板负责「存储到文件」或发给别的 App。
 *
 * **iPad**：`UIActivityViewController` 在 iPad 上是 popover，present 前必须给
 * `sourceView` + `sourceRect`，否则直接崩（`UIPopoverPresentationController` 要求锚点）。
 * 这里把锚点定在宿主 view 的下缘中间，箭头方向不限。iPhone 上
 * `popoverPresentationController` 为 null，这段不生效，行为不变。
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
        val hostView = controller.view
        if (hostView != null) {
            (sheet as UIViewController).popoverPresentationController?.let { popover ->
                val bounds = hostView.bounds
                popover.sourceView = hostView
                popover.sourceRect = CGRectMake(
                    bounds.useContents { size.width } / 2.0,
                    bounds.useContents { size.height } - 1.0,
                    0.0,
                    0.0,
                )
                // 不限方向：iPad 上分屏/横竖屏都能落在屏幕内
                popover.permittedArrowDirections = UIPopoverArrowDirectionUnknown
            }
        }
        IosLog.append("[cbz] share $path ipadAnchor=${(sheet as UIViewController).popoverPresentationController != null}")
        controller.presentViewController(sheet, animated = true, completion = null)
        return true
    }
}
