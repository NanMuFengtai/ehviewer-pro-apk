package com.hippo.ehviewer.ui.screen

import com.ehviewer.core.database.model.DownloadInfo

/**
 * 下载页所有计数的**唯一口径**。
 *
 * 起因：侧边栏写「全部 [101]」，列表里却有 109 本。计数走的是数据库聚合
 * （`SELECT LABEL, COUNT(*) … GROUP BY LABEL`），而那 8 本**没有标签**的记录
 * 在任何桶里都数不到；列表却是内存里的 `downloadInfoList`（含无标签）。
 * 两套数据源必然对不上，而且以后加字段/改查询还会再漂一次。
 *
 * 现在所有计数都从**列表本身**算：`byLabel` 的每一项相加必须等于 [total]，
 * 无标签的行挂在 `null` 键上（界面就是「默认」桶）。这条不变量写进单测。
 */
data class DownloadCounts(
    /** 全部条数：与列表长度严格相等，含无标签 */
    val total: Int,
    /** 标签 → 条数；无标签的条数挂在 [null] 上（「默认」桶） */
    val byLabel: Map<String?, Int>,
)

/** 列表本身的口径：不套任何筛选。 */
fun downloadCounts(infos: List<DownloadInfo>): DownloadCounts = DownloadCounts(
    total = infos.size,
    byLabel = infos.groupingBy { it.label }.eachCount(),
)

/**
 * 套了筛选（标签/画师/状态/关键词）之后的口径。
 *
 * 搜索结果、某个桶点进去之后看到的条数都该和这里一致——不要再各写一份 `count {}`。
 */
fun downloadCounts(infos: List<DownloadInfo>, filter: DownloadsFilterState): DownloadCounts {
    val visible = infos.filter { filter.take(it) }
    return downloadCounts(visible)
}

/**
 * 画师 → 条数。
 *
 * 和数据库那条 `GROUP BY ARTIST` 的语义对齐：一本书有几个画师就各算一次
 * （所以各项相加**可以大于**总条数，这是画师维度的固有问题，不是 bug）；
 * 没有画师的书挂在 `null` 上（界面是「未知画师」桶）。
 */
fun artistCounts(infos: List<DownloadInfo>): Map<String?, Int> {
    val result = mutableMapOf<String?, Int>()
    infos.forEach { info ->
        val artists = info.artistInfoList.map { it.artist }.filter { it.isNotBlank() }.distinct()
        if (artists.isEmpty()) {
            result[null] = (result[null] ?: 0) + 1
        } else {
            artists.forEach { artist -> result[artist] = (result[artist] ?: 0) + 1 }
        }
    }
    return result
}
