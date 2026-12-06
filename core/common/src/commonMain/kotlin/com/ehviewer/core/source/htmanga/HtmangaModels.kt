package com.ehviewer.core.source.htmanga

/** 列表里的一本。字段名对应 wnacg 页面上的可见信息。 */
data class HtmangaComic(
    val id: String,
    val title: String,
    val coverUrl: String?,
    /** 图片页数，来自「62張圖片」；解析不到时为 0。 */
    val pages: Int,
    /** 创建/上传时间，原样保留页面上的字符串。 */
    val postedAt: String?,
    /** 列表链接的相对路径，详情请求直接用。 */
    val path: String?,
)

data class HtmangaListPage(
    val comics: List<HtmangaComic>,
    val currentPage: Int,
    /** 分页器上最大的数字；只有一页时为 null。 */
    val lastPage: Int?,
)

/** 详情页（第 1 页的缩略图 + 基本信息 + 缩略图分页）。 */
data class HtmangaDetail(
    val id: String,
    val title: String,
    val coverUrl: String?,
    val category: String?,
    val pageCount: Int,
    val tags: List<String>,
    val uploader: String?,
    val description: String?,
    /** 当前缩略图分页里的图（详情页一页 12 张）。 */
    val thumbnails: List<String>,
    val thumbPage: Int,
    val thumbLastPage: Int?,
)

/** 阅读页解析出来的整本图片地址（带 verify 签名）。 */
data class HtmangaGallery(
    val images: List<String>,
)
