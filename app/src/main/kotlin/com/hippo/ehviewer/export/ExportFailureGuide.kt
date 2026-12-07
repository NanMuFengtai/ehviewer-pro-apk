package com.hippo.ehviewer.export

import com.ehviewer.core.export.ExportReason

/**
 * 失败原因 → 用户下一步该做什么。
 *
 * 「导出失败」四个字对用户没有用：磁盘满该去清空间、目录被删该重选位置、源图缺了该
 * 重新下载。这几种的下一步完全不同，不能共用一句话。
 */
object ExportFailureGuide {
    fun nextStep(reason: String): String = when (reason) {
        ExportReason.NO_SPACE -> "清理存储空间后重试"
        // 原因本身已经写了「请重新选择位置」，这里只给去哪儿点，别重复一遍
        ExportReason.TARGET_UNAVAILABLE -> "高级 → 导出到其他位置…"
        ExportReason.TARGET_WRITE -> "换一个可写的目录重试"
        ExportReason.NO_SOURCE -> "源图已丢失，重新下载这本书"
        ExportReason.NO_DIRNAME -> "这本书没有下载目录记录，先重新下载"
        ExportReason.IO_READ -> "源文件读不出来，重试一次；还不行就重新下载"
        ExportReason.SKIPPED_EXISTS -> "目标里已有同名文件，换成「覆盖」策略再试"
        ExportReason.CANCELLED -> "重新开始导出"
        else -> "重试一次；还不行就重启 App 再看"
    }

    /** 「原因；下一步」，给列表里一行用。 */
    fun describe(reason: String): String = "$reason；${nextStep(reason)}"
}
