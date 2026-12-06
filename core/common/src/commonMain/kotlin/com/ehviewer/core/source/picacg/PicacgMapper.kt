package com.ehviewer.core.source.picacg

import com.ehviewer.core.source.SourceChapter
import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.source.SourceId
import com.ehviewer.core.source.SourceImage
import com.ehviewer.core.source.SourceTag

/**
 * picacg 的 JSON → core 契约模型。
 *
 * 只做字段搬运和 URL 拼接，不发请求，方便单测钉住形状。
 */
internal object PicacgMapper {

    /** `fileServer + "/static/" + path`；两段缺一就返回 null（别拼出个半截 URL）。 */
    fun staticUrl(thumb: PicacgThumb?): String? {
        val server = thumb?.fileServer?.trim()?.trimEnd('/').orEmpty()
        val path = thumb?.path?.trim()?.trimStart('/').orEmpty()
        if (server.isEmpty() || path.isEmpty()) return null
        return "$server/static/$path"
    }

    /**
     * 图片缓存的 key。
     *
     * 同一个 `path` 在低画质和原图下是不同文件（服务端按 `image-quality` 头返回不同 path，
     * 但换画质后 path 也可能不变），所以画质必须进 key，否则换档位会命中旧缓存。
     */
    fun imageCacheKey(url: String, imageQuality: String): String = "picacg:$imageQuality:$url"

    fun cover(comic: PicacgComic): SourceImage? = staticUrl(comic.thumb)?.let { SourceImage(urls = listOf(it)) }

    fun gallery(comic: PicacgComic): SourceGallery = SourceGallery(
        source = SourceId.PICACG,
        id = comic.id,
        title = comic.title,
        subtitle = comic.author.takeIf { it.isNotBlank() },
        cover = cover(comic),
        pageCount = comic.pages,
        language = null,
        tags = buildList {
            comic.tags.filter { it.isNotBlank() }.forEach { add(SourceTag("tag", it)) }
            comic.categories.filter { it.isNotBlank() }.forEach { add(SourceTag("category", it)) }
        },
    )

    fun episodes(titles: List<String>): List<SourceChapter> = titles.mapIndexed { index, title ->
        SourceChapter(
            // picacg 的 order 从 1 开始，等于阅读顺序里的位置
            id = (index + 1).toString(),
            title = title,
            index = index,
            pageCount = null,
        )
    }

    /** `chapter` 为空取第一话；不是数字就当解析失败，别悄悄从头读。 */
    fun chapterOrder(chapter: String?): Int {
        if (chapter.isNullOrBlank()) return 1
        val order = chapter.trim().toIntOrNull()
        if (order == null || order <= 0) {
            throw SourceException.Parse("picacg 章节 id 不是正整数：${chapter.take(20)}")
        }
        return order
    }

    fun pages(thumbs: List<PicacgThumb>): List<SourceImage> = thumbs.mapNotNull { thumb ->
        staticUrl(thumb)?.let { SourceImage(urls = listOf(it)) }
    }

    fun detail(
        comic: PicacgComic,
        pageThumbs: List<PicacgThumb>,
        chapters: List<SourceChapter>,
    ): SourceGalleryDetail = SourceGalleryDetail(
        gallery = gallery(comic),
        pages = pages(pageThumbs),
        artists = listOfNotEmpty(comic.author),
        groups = listOfNotEmpty(comic.chineseTeam),
        parodies = emptyList(),
        characters = emptyList(),
        relatedIds = emptyList(),
        uploader = comic.creator?.name?.takeIf { it.isNotBlank() },
        rating = null,
        chapters = chapters,
    )

    private fun listOfNotEmpty(value: String?): List<String> = value?.takeIf { it.isNotBlank() }?.let { listOf(it) } ?: emptyList()
}
