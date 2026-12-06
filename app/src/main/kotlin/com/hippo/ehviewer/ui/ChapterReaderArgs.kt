package com.hippo.ehviewer.ui

import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.source.picacg.PicacgId
import com.hippo.ehviewer.ui.reader.ReaderScreenArgs

/**
 * 下载页章节表里点一话 → 阅读器参数。
 *
 * 章节 id **原样透传**（picacg 的 `"1".."n"`，就是 `pages.json` 里的 `chapterId`），
 * 页从 0 开始；不在这里做「第几项 = 第几话」的换算——定位交给阅读器侧的
 * `ChapterStore.find(chapter)`，和点卡片进阅读器走同一套查找，不做第二份规则。
 *
 * 只有多话源（picacg）的阅读器参数带章节；hitomi / 绅漫没有话这一层，
 * 点了也只是从第 1 页打开，行为不变。
 */
fun readerArgsForChapter(site: String, gid: Long, gidText: String?, chapterId: String): ReaderScreenArgs = when (site) {
    SiteKey.PICACG -> ReaderScreenArgs.Picacg(
        id = gidText ?: PicacgId.prefixOf(gid),
        chapter = chapterId,
        page = 0,
    )
    SiteKey.HITOMI -> ReaderScreenArgs.Hitomi(gid.toString(), 0)
    SiteKey.HTMANGA -> ReaderScreenArgs.Htmanga(gid.toString(), 0)
    else -> ReaderScreenArgs.Gallery(com.ehviewer.core.model.BaseGalleryInfo(site = site, gid = gid), 0)
}
