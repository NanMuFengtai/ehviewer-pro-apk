package com.hippo.ehviewer.ios.download

/**
 * 系统分享 / 存储面板。
 *
 * 导出完把 CBZ 交给系统（「存储到文件」或别的 App）。文件本来就在下载目录里，
 * **不往 Caches 里塞**。
 */
expect object CbzShare {
    /** 弹出分享面板；false 表示没找到可用窗口（比如 App 在后台）。 */
    fun present(path: String): Boolean
}
