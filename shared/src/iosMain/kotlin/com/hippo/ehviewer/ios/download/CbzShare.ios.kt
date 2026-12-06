@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hippo.ehviewer.ios.download

import com.hippo.ehviewer.ios.net.IosLog
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSNumber
import platform.Foundation.NSSelectorFromString
import platform.Foundation.NSURL
import platform.Foundation.NSValue
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIView
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.valueWithCGRect
import platform.darwin.NSObject

/**
 * iOS 的分享面板实现（`UIActivityViewController`）。
 *
 * 文件路径就是下载目录里的 CBZ，分享面板负责「存储到文件」或发给别的 App。
 *
 * **iPad**：`UIActivityViewController` 在 iPad 上是 popover，present 前必须给
 * `sourceView` + `sourceRect`，否则直接崩。K/N 的 UIKit 绑定里既没有
 * `popoverPresentationController` 属性，NSObject 上也没有 KVC（`valueForKey:`）绑定，
 * 所以这里用 `performSelector` 直接调 Objective-C 方法（getter + 三个 setter），
 * 运行时和原生写法等价。iPhone 上 getter 返回 nil，直接返回，行为不变。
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
        controller.view?.let { hostView -> anchorPopover(sheet, hostView) }
        IosLog.append("[cbz] share $path")
        controller.presentViewController(sheet, animated = true, completion = null)
        return true
    }

    private fun anchorPopover(sheet: UIActivityViewController, hostView: UIView) {
        val base = sheet as NSObject
        val popover = base.performSelector(NSSelectorFromString("popoverPresentationController")) as? NSObject
            ?: return
        val bounds = hostView.bounds
        popover.performSelector(NSSelectorFromString("setSourceView:"), withObject = hostView)
        popover.performSelector(
            NSSelectorFromString("setSourceRect:"),
            withObject = NSValue.valueWithCGRect(
                CGRectMake(
                    bounds.useContents { size.width } / 2.0,
                    bounds.useContents { size.height } - 1.0,
                    0.0,
                    0.0,
                ),
            ),
        )
        // 0 = UIPopoverArrowDirectionUnknown：不限方向，分屏/横竖屏都能落在屏幕内
        popover.performSelector(
            NSSelectorFromString("setPermittedArrowDirections:"),
            withObject = NSNumber.numberWithInt(0),
        )
        IosLog.append("[cbz] ipad anchor set")
    }
}
