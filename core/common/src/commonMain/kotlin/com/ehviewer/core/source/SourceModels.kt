package com.ehviewer.core.source

import kotlin.time.Instant

/**
 * 一次列表请求。所有源共用，不支持的组合由 [Source.capabilities] 先挡掉。
 *
 * - [mode] 决定语义：最新 / 热门 / 文本搜索 / 标签 / 相关推荐 / 随机
 * - [page] 从 0 开始
 * - [language] 站点语言代码，`all` 表示不限；各源自行映射
 */
data class SourceQuery(
    val mode: QueryMode,
    val text: String = "",
    val tags: List<SourceTag> = emptyList(),
    val language: String = "all",
    val period: PopularPeriod = PopularPeriod.TODAY,
    val relatedTo: String? = null,
    val page: Int = 0,
    val pageSize: Int = 25,
) {
    init {
        require(page >= 0) { "page must be >= 0" }
        require(pageSize in 1..100) { "pageSize must be in 1..100" }
    }
}

enum class QueryMode {
    LATEST,
    POPULAR,
    SEARCH,
    TAGS,
    RELATED,
    RANDOM,
}

enum class PopularPeriod {
    TODAY,
    WEEK,
    MONTH,
    YEAR,
}

enum class SourceCapability {
    LATEST,
    POPULAR,
    SEARCH,
    TAG_BROWSE,
    RELATED,
    RANDOM,
    FAVORITES,
    LOGIN,
    VIDEO,

    /** 按语言过滤搜索结果（nhentai 没有，hitomi 只认已知语言码）。 */
    LANGUAGE_FILTER,
}

/**
 * 标签。hitomi 的命名空间是 tag/artist/group/series/character/parody/language 等；
 * E 站通常用 `namespace="tag"`，把 `female:`、`male:` 之类并进 [name] 也可以，
 * 但能分开就分开，UI 上要分色显示。
 */
data class SourceTag(
    val namespace: String,
    val name: String,
)

/**
 * 一张图（封面或正文页）。
 *
 * [urls] 第一个是首选，其余是等价备用（图床轮换、域名镜像）。
 * [headers] 是拉这张图**必须**带上的请求头——hitomi 不带 Referer 会直接 404，
 * 接入 Coil/阅读器时一定要透传，不能只把 URL 交给图片库。
 */
data class SourceImage(
    val urls: List<String>,
    val headers: Map<String, String> = emptyMap(),
    val width: Int = 0,
    val height: Int = 0,
    val mimeType: String? = null,
) {
    init {
        require(urls.isNotEmpty()) { "SourceImage.urls must not be empty" }
    }

    val primaryUrl: String get() = urls.first()
}

/** 列表卡片。字段够 UI 直接画，不需要再回源。 */
data class SourceGallery(
    val source: SourceId,
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val cover: SourceImage? = null,
    val pageCount: Int = 0,
    val language: String? = null,
    val publishedAt: Instant? = null,
    val tags: List<SourceTag> = emptyList(),
    val kind: String? = null,
    val hasVideo: Boolean = false,
)

/** 详情 = 卡片 + 全部页地址 + 分类信息。 */
data class SourceGalleryDetail(
    val gallery: SourceGallery,
    val pages: List<SourceImage> = emptyList(),
    val artists: List<String> = emptyList(),
    val groups: List<String> = emptyList(),
    val parodies: List<String> = emptyList(),
    val characters: List<String> = emptyList(),
    val relatedIds: List<String> = emptyList(),
    val uploader: String? = null,
    val rating: Float? = null,
    /**
     * 「一本书多话」的源（picacg、禁漫）才有，按阅读顺序排。
     *
     * 没有章节概念的源（hitomi、nhentai、E 站）留空，[pages] 就是全部页；
     * 有章节时 [pages] 是**当前话**的页，具体哪话由 `Source.detail(id, chapter)` 的 `chapter` 指定。
     */
    val chapters: List<SourceChapter> = emptyList(),
)

/**
 * 一本书里的一话。
 *
 * [id] 是该源自己认的章节标识（picacg 是 `order`，禁漫是 chapter id），原样回传给
 * `Source.detail(id, chapter)` 就行，不要在 UI 层解释。
 */
data class SourceChapter(
    val id: String,
    val title: String = "",
    /** 阅读顺序，从 0 开始；等于列表下标，方便 UI 直接显示「第 N 话」。 */
    val index: Int = 0,
    /** 这一话多少页；源不提供时为 null（要拉页表才知道）。 */
    val pageCount: Int? = null,
)

/** 一页列表结果。 */
data class SourcePage(
    val galleries: List<SourceGallery>,
    val page: Int,
    val hasMore: Boolean,
)
