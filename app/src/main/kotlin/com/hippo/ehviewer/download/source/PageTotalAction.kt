package com.hippo.ehviewer.download.source

/**
 * 「盘上实际页数」和「下载记录里写的页数」对不上时怎么办（纯函数，单测锁住）。
 *
 * 起因是个真 bug：两话下完卡片写 24P，删掉一话盘上只剩 12 页，卡片还写 24P。
 * 页数写在 `DOWNLOADS` 里，改它要走 `DownloadManager` 那条「改 info.pages → 写库 →
 * notifyFlow」的链路；那条链路失败时如果被 `runCatching` 吞掉，就会**不报错、也不刷新**。
 * 所以判据单独抽出来，任何源（hitomi/htmanga 根目录、picacg 分话目录）共用一套。
 *
 * 注意 [SkipRunning]：任务在跑时不能动页数，否则进度条的分母会跟着跳。
 */
enum class PageTotalAction {
    /** 盘上和库里一致，什么都不用做。 */
    Keep,

    /** 盘上还有页：把页数写回下载记录（卡片跟着 notifyFlow 刷新）。 */
    WriteBack,

    /** 盘上一话不剩：整条下载记录撤掉。 */
    DropRecord,

    /** 任务正在下载/排队，页数归 runner 管，别插手。 */
    SkipRunning,
}

/**
 * @param leftChapters 盘上还剩几话（按话目录数，不是按页）
 * @param diskPages 盘上还剩几页（各话清单页数之和）
 * @param dbPages 下载记录里现在写的页数
 * @param running 这一本是不是正在下载/排队
 */
fun pageTotalAction(leftChapters: Int, diskPages: Int, dbPages: Int, running: Boolean): PageTotalAction = when {
    running -> PageTotalAction.SkipRunning
    leftChapters <= 0 -> PageTotalAction.DropRecord
    // 话目录还在但页数记成 0：清单坏了，别把卡片改成 0P，留着让人看到异常
    diskPages <= 0 -> PageTotalAction.Keep
    diskPages == dbPages -> PageTotalAction.Keep
    else -> PageTotalAction.WriteBack
}
