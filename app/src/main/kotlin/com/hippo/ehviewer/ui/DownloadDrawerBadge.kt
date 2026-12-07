package com.hippo.ehviewer.ui

import com.ehviewer.core.database.model.DownloadInfo

/**
 * 抽屉里「下载」入口右侧的徽标。
 *
 * 三个多源站点（哔咔 / hitomi / 绅士漫画）和 E 站共用同一个下载页，徽标也共用这一套规则：
 * - 有任务在进行中 → `N 下载中`（优先，用户最想知道的是「还在下」）；
 * - 没有进行中但有历史任务 → 直接显示总数；
 * - 一条都没有 → **不显示**（挂个 0 比不显示更吵）。
 *
 * 纯函数，单测直接钉字符串，不用起设备。
 */
internal fun drawerDownloadBadge(downloading: Int, total: Int): String? = when {
    downloading > 0 -> "$downloading 下载中"
    total > 0 -> total.toString()
    else -> null
}

/**
 * 某个站点当前有多少条下载、其中几条在进行中。
 *
 * 只数**当前站点**：抽屉是按站点切的，在哔咔抽屉里看到 hitomi 的下载数会莫名其妙，
 * 和下载页「按站点隔离」也保持一致。
 */
internal fun countDrawerDownloads(infos: List<DownloadInfo>, siteKey: String): Pair<Int, Int> {
    var total = 0
    var downloading = 0
    infos.forEach { info ->
        if (info.site != siteKey) return@forEach
        total++
        if (info.state == DownloadInfo.STATE_DOWNLOAD || info.state == DownloadInfo.STATE_WAIT) {
            downloading++
        }
    }
    return downloading to total
}
