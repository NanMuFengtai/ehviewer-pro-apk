package com.hippo.ehviewer.download.source

import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.model.SiteKey
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "DownloadReconcile"

/**
 * 下载页打开时，用**盘上实际内容**校正每条下载记录。
 *
 * 两件事：
 * 1. 「xP」——卡片页数读的是 `DOWNLOADS.PAGES`，只在下任务结算/删话时更新；
 *    目录被外部删掉后，卡片会一直写旧数字，点进去是空的。
 * 2. 「已下几页」——`DOWNLOADS` **没有 finished 列**，`finished` 只活在内存里，
 *    重启后组装恒为 0，于是盘上明明 18/24 页、卡片却显示「未启动」，
 *    「已暂停」那条文案永远走不到。
 *
 * 只在**打开下载页 / 启动后第一次**跑一次（可重入，别每帧扫）：一次扫描每本一个目录，
 * 全部在 IO 上。E 站不走这里——它的页数语义和目录布局是另一套（SpiderQueen）。
 */
object DownloadPageReconcile {

    suspend fun run(infos: List<DownloadInfo>): Int = withContext(Dispatchers.IO) {
        var changed = 0
        // 遍历快照：DropRecord 会从 DownloadManager 的列表里移除条目，
        // 直接遍历活集合 = ConcurrentModificationException（每启动崩一次、删一条孤儿才前进）
        forEachSnapshot(infos) { info ->
            if (info.site == SiteKey.EH) return@forEachSnapshot
            val result = runCatching { reconcileOne(info) }
                .onFailure { AppLog.w(TAG, "reconcile ${info.site}:${info.gid} failed", it) }
                .getOrDefault(false)
            if (result) changed++
        }
        if (changed > 0) AppLog.i(TAG, "reconciled $changed 本（页数/已下页数写回，或撤记录）")
        changed
    }

    private suspend fun reconcileOne(info: DownloadInfo): Boolean {
        val dir = DownloadDirs.warm(info.site, info.gid) ?: return false
        val store = ChapterStore(dir)
        val chapters = runCatching { store.chapters() }.getOrDefault(emptyList())
        val scan = BookScan(
            chapters = chapters.size,
            manifestPages = chapters.sumOf { it.manifest.pages.size },
            // 盘上真的有几页：逐文件判断，不是按清单信
            existingPages = chapters.sumOf { chapter -> runCatching { store.completePages(chapter) }.getOrDefault(0) },
        )
        val running = info.state == DownloadInfo.STATE_DOWNLOAD || info.state == DownloadInfo.STATE_WAIT
        val plan = reconcilePlan(scan, info.pages, running)
        if (plan.pageAction == PageTotalAction.Keep && (plan.finishedPages < 0 || plan.finishedPages == info.finished)) {
            return false
        }
        AppLog.i(
            TAG,
            "reconcile ${info.site}:${info.gid} dir=${info.dirname} chapters=${scan.chapters} " +
                "manifest=${scan.manifestPages} existing=${scan.existingPages} " +
                "dbPages=${info.pages} dbFinished=${info.finished} action=${plan.pageAction}",
        )
        when (plan.pageAction) {
            PageTotalAction.WriteBack -> DownloadManager.setPageTotal(info.site, info.gid, plan.totalPages)
            PageTotalAction.DropRecord -> DownloadManager.deleteDownload(info.site, info.gid, deleteFiles = true)
            else -> Unit
        }
        // 页数写回/撤记录之后，进度也要跟着对（同一本只发一次通知最好，但两条命令各自可重入）
        if (plan.finishedPages >= 0 && plan.finishedPages != info.finished) {
            DownloadManager.setDownloadedPages(info.site, info.gid, plan.finishedPages)
        }
        return true
    }
}
