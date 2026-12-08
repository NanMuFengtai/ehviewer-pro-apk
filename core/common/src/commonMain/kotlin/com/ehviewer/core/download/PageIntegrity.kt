package com.ehviewer.core.download

/**
 * 本地页文件是否「还完整」——清单里记了字节数时按字节数比，没记就只看文件存不存在/非空。
 *
 * 为什么要留 10% 余量而不是要求完全相等：清单里的 `bytes` 是下载完成时记的，
 * 之后可能有正常的重写/压缩工具碰过文件；真正要拦的是「截断」这种缺一块的情况，
 * 截断通常远小于 90%，而正常文件的差异不会超过这个量级。
 *
 * 两端共用一份规则，别各写一个阈值（Android 的清单校验和 iOS 的 `pathsOf` 都调这里）。
 */
object PageIntegrity {

    /** 允许的偏小比例：低于记录值的 90% 判损坏。 */
    const val TOLERANCE_PERCENT = 90L

    /**
     * @param expectedBytes 清单里记录的字节数（老清单没有这个字段时传 null）
     * @param actualBytes 磁盘上实际的字节数
     */
    fun isIntact(expectedBytes: Long?, actualBytes: Long): Boolean {
        if (actualBytes <= 0L) return false
        if (expectedBytes == null || expectedBytes <= 0L) return true
        return actualBytes * 100L >= expectedBytes * TOLERANCE_PERCENT
    }
}
