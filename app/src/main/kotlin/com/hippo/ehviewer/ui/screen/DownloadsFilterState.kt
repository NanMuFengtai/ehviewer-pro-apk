package com.hippo.ehviewer.ui.screen

import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.util.containsIgnoreCase
import com.hippo.ehviewer.download.DownloadsFilterMode
import kotlinx.serialization.Serializable

@Serializable
data class DownloadsFilterState(
    val mode: DownloadsFilterMode,
    val label: String?,
    val state: Int = -1,
    val keyword: String = "",
)

fun DownloadsFilterState.take(info: DownloadInfo) = mode.take(info, label) &&
    (state == -1 || info.state == state) &&
    with(info) {
        title.containsIgnoreCase(keyword) ||
            titleJpn.containsIgnoreCase(keyword) ||
            simpleTags?.any { it.containsIgnoreCase(keyword) } == true
    }

/**
 * 选中的过滤标签还在不在。
 *
 * `label` 的语义：`""` = 全部，`null` = 无标签一组，其它是具体下载标签。
 *
 * 为什么需要：这个选择存在 DataStore 里（`recent_download_label`），会跨启动保留；
 * 一旦标签被删、或者库被重建过（下载标签表跟着清空），列表就会被一个**已经不存在的标签**
 * 过滤成空——界面上看起来就是「Nothing downloaded yet」，但库里明明有下载行。
 * 这种时候要回「全部」，不是让用户对着空页面猜。
 */
fun shouldResetLabel(selected: String?, knownLabels: Set<String>): Boolean = !selected.isNullOrEmpty() && selected !in knownLabels
