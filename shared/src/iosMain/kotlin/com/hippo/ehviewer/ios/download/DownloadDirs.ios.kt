@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hippo.ehviewer.ios.download

import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDomainMask
import kotlinx.cinterop.ObjCObjectVar

/**
 * iOS 的下载根目录：`<Application Support>/downloads`。
 *
 * 为什么不是 `Caches`：Caches 在磁盘吃紧时会被系统清掉，下载是用户明确要保留的内容。
 * 为什么不是 `Documents`：Documents 在启用「文件 App 可见」时会被用户直接删改，
 * 半截目录会让 `pages.json` 和文件对不上；导出走分享面板（CBZ）。
 *
 * 首次访问时创建目录，并给根目录打 **`NSURLIsExcludedFromBackupKey`**：图片可以重下，
 * 不该把几百 MB 塞进 iCloud 备份（码匠已拍板）。
 */
actual object DownloadDirs {

    private val cachedRoot: String by lazy {
        val dirs = NSSearchPathForDirectoriesInDomains(
            NSApplicationSupportDirectory,
            NSUserDomainMask,
            true,
        )
        val base = dirs.firstOrNull() as? String ?: NSTemporaryDirectory()
        val path = "$base/downloads"
        runCatching { FileSystem.SYSTEM.createDirectories(path.toPath()) }
        excludeFromBackup(path)
        path
    }

    actual fun root(): String = cachedRoot

    /** 打上「不参与 iCloud 备份」的标记；失败不影响下载（打个日志由调用方自己看）。 */
    private fun excludeFromBackup(path: String) {
        runCatching {
            if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return
            val url = NSURL.fileURLWithPath(path)
            memScoped {
                val error = alloc<ObjCObjectVar<NSError?>>()
                url.setResourceValue(
                    value = true,
                    forKey = NSURLIsExcludedFromBackupKey,
                    error = error.ptr,
                )
            }
        }
    }
}
