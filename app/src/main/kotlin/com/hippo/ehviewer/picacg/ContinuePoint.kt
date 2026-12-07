package com.hippo.ehviewer.picacg

/**
 * 详情页主按钮「续读」指向哪一话、哪一页。
 *
 * 「开始阅读」原来固定进第一话第 1 页：读到第 2 话再回详情，点它会被送回第 1 话。
 * 这里按**最近一次实际读过的那一话**算，没历史才回第一话。
 */
internal data class ContinuePoint(
    /** 0 基的话下标。 */
    val chapterIndex: Int,
    val chapterId: String,
    /** 0 基的页号。 */
    val page: Int,
) {
    val chapterNumber: Int get() = chapterIndex + 1

    /** 真正的续读（至少读到第二页）；否则算从头开始读。 */
    val resumable: Boolean get() = page > 0
}

/**
 * @param chapterIds 章节表，按阅读顺序。
 * @param latestChapter 历史里最近读过的那一话 id；null 表示这本书没读过。
 * @param progressOf 某一话读到的页号（0 基）。
 */
internal fun continuePoint(
    chapterIds: List<String>,
    latestChapter: String?,
    progressOf: (String) -> Int,
): ContinuePoint? {
    val fallback = chapterIds.firstOrNull() ?: return null
    val chapterId = latestChapter?.takeIf { it in chapterIds } ?: fallback
    return ContinuePoint(
        chapterIndex = chapterIds.indexOf(chapterId),
        chapterId = chapterId,
        page = progressOf(chapterId).coerceAtLeast(0),
    )
}
