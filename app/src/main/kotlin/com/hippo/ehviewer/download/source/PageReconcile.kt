package com.hippo.ehviewer.download.source

/**
 * 一次目录扫描的结果：几话、清单共几页、盘上实际有几页。
 *
 * 三者分开是因为它们各自回答不同问题：话数决定「还有没有这本」，
 * 清单页数决定卡片的「xP」，盘上页数决定「已下几页」。
 */
data class BookScan(val chapters: Int, val manifestPages: Int, val existingPages: Int)

/**
 * 对账要做的事。
 *
 * @param totalPages 卡片「xP」应该写多少
 * @param finishedPages 重算出的「已下几页」；**-1 表示别动**（任务在跑，进度归 runner）
 * @param pageAction 页数那一路的处置（写回 / 撤记录 / 不动）
 */
data class ReconcilePlan(val totalPages: Int, val finishedPages: Int, val pageAction: PageTotalAction)

/**
 * 按盘上实际情况决定对账动作（纯函数，单测锁住）。
 *
 * 为什么要重算 `finished`：`DOWNLOADS` 表**没有 finished 列**，它只活在内存里
 * （`DownloadInfo.finished`）。重启后重新组装，`finished` 恒为 0——盘上明明躺着 18/24 页，
 * 卡片却显示「未启动」，「已暂停」那条文案永远走不到。加列要动 schema，
 * 这里改成启动时按目录重算，走已有的对账链路。
 */
fun reconcilePlan(scan: BookScan, dbPages: Int, running: Boolean): ReconcilePlan = if (running) {
    // 任务在跑：页数和进度都归 runner，别插手（否则进度条分母/分子会跳）
    ReconcilePlan(totalPages = dbPages, finishedPages = -1, pageAction = PageTotalAction.SkipRunning)
} else {
    val total = if (scan.manifestPages > 0) scan.manifestPages else dbPages
    val ceiling = maxOf(total, dbPages, scan.existingPages).coerceAtLeast(0)
    ReconcilePlan(
        totalPages = total,
        // 盘上有几页就是几页；超过总数的脏账夹住
        finishedPages = scan.existingPages.coerceIn(0, ceiling),
        pageAction = pageTotalAction(scan.chapters, scan.manifestPages, dbPages, running = false),
    )
}

/**
 * 遍历**快照**再动手。
 *
 * 对账里 DropRecord 会调 `DownloadManager.deleteDownload`，那会从
 * `DownloadManager.downloadInfoList` 里移除条目；直接遍历活集合就是
 * `ConcurrentModificationException`——外部删掉下载目录后，**每次启动崩一次、删掉一条孤儿才前进**。
 *
 * @return 实际处理的条数
 */
inline fun <T> forEachSnapshot(items: List<T>, action: (T) -> Unit): Int {
    var handled = 0
    items.toList().forEach {
        action(it)
        handled++
    }
    return handled
}
