package com.hippo.ehviewer.download

/**
 * 下载页过滤标签的两个兜底，专门治「库里明明有下载，页面却是空的」。
 *
 * 下载页的列表是 `DownloadManager.downloadInfoList` 再按 [DownloadsFilterState] 过一遍，
 * 而过滤状态里那个标签来自 DataStore 的 `recent_download_label`：
 *
 * - **null** 表示「用户从没选过」，可它和「选了未分类桶」在 DataStore 里长得一模一样
 *   （都是没有这个键）。以前把 null 原样塞进过滤状态，而 CUSTOM/ARTIST 模式下 null 的
 *   语义是「**没有标签** / 没有画师」那个桶：带默认标签「默认」的下载一条都不匹配，
 *   页面就空了，重启也一样空——2026-12-07 质检那台就是这么“空”的。
 *   所以首帧把 null 当「全部」。
 * - 非空标签如果**库里已经没有**（删了标签、换库、清了应用数据但 DataStore 还在），
 *   同样会把整页锁死，这时回落到「全部」。
 */
internal fun initialDownloadLabel(saved: String?): String = saved ?: ""

/** 打开下载页后校正：标签已被删掉就回「全部」；null / 空串 / 标签还在，都原样保留。 */
internal fun sanitizeDownloadLabel(label: String?, availableLabels: Collection<String>): String? = when {
    label.isNullOrEmpty() -> label
    // 标签表还没读到（冷启动首帧）时别急着改用户的过滤条件
    availableLabels.isEmpty() -> label
    label in availableLabels -> label
    else -> ""
}
