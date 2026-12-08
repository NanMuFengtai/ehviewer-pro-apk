package com.hippo.ehviewer.download.source

import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.model.SiteKey
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "DownloadReconcile"

/**
 * 下载页打开时，用**盘上实际内容**校正每个下载记录的页数。
 *
 * 病根：卡片的「xP」读的是 `DOWNLOADS.PAGES`，它只在下任务结算/删话时更新。
 * 如果下载目录被外部删掉（清理工具、`adb rm`、存储迁移），记录和盘上就对不上，
 * 卡片会一直写「6P」而点进去是空的。详情页有自己的触发点，列表页原来没有。
 *
 * 只在**打开下载页时跑一次**（可重入，别每帧扫）：一次扫描每本一个目录，
 * 全部在 IO 上做。E 站不走这里——它的页数语义和目录布局是另一套（SpiderQueen）。
 */
object DownloadPageReconcile {

    /**
     * @return 被写回 / 被撤记录的条数，给日志用
     */
    suspend fun run(infos: List<DownloadInfo>): Int = withContext(Dispatchers.IO) {
        var changed = 0
        infos.forEach { info ->
            if (info.site == SiteKey.EH) return@forEach
            val result = runCatching { reconcileOne(info) }
                .onFailure { AppLog.w(TAG, "reconcile ${info.site}:${info.gid} failed", it) }
                .getOrDefault(false)
            if (result) changed++
        }
        if (changed > 0) AppLog.i(TAG, "reconciled $changed 本（页数写回或撤记录）")
        changed
    }

    private suspend fun reconcileOne(info: DownloadInfo): Boolean {
        val dir = DownloadDirs.warm(info.site, info.gid) ?: return false
        val store = ChapterStore(dir)
        val chapters = runCatching { store.chapters() }.getOrDefault(emptyList())
        val diskPages = chapters.sumOf { it.manifest.pages.size }
        val running = info.state == DownloadInfo.STATE_DOWNLOAD || info.state == DownloadInfo.STATE_WAIT
        val action = pageTotalAction(chapters.size, diskPages, info.pages, running)
        if (action == PageTotalAction.Keep || action == PageTotalAction.SkipRunning) return false
        AppLog.i(
            TAG,
            "reconcile ${info.site}:${info.gid} dir=${info.dirname} chapters=${chapters.size} diskPages=$diskPages dbPages=${info.pages} action=$action",
        )
        when (action) {
            PageTotalAction.WriteBack -> DownloadManager.setPageTotal(info.site, info.gid, diskPages)
            PageTotalAction.DropRecord -> DownloadManager.deleteDownload(info.site, info.gid, deleteFiles = true)
            else -> Unit
        }
        return true
    }
}
