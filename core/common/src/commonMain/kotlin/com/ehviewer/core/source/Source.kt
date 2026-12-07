package com.ehviewer.core.source

/**
 * 一个内容源。
 *
 * 约定：
 * - 实现必须线程安全，可被多个协程并发调用；
 * - 抛出的业务失败一律是 [SourceException] 的子类，不要把 IOException / JSON 异常漏出去；
 * - `capabilities` 没声明的入口，UI 不显示，不要做了再返回空。
 */
interface Source {
    val id: SourceId

    val capabilities: Set<SourceCapability>

    /**
     * 列表：最新 / 热门 / 搜索 / 标签 / 相关 / 随机，由 [SourceQuery.mode] 区分。
     * 不支持的组合抛 [SourceException.Unsupported]。
     */
    suspend fun list(query: SourceQuery): SourcePage

    /**
     * 详情：一次拿全，[SourceGalleryDetail.pages] 按阅读顺序排好。
     * id 是字符串，因为不同源的主键类型不一致（hitomi 是数字，JM/picacg 不是）。
     *
     * [chapter] 只对「一本书多话」的源有意义（picacg、禁漫）：传 `SourceChapter.id` 取那一话的页；
     * 传 null 取默认话（一般是第 1 话）。没有章节概念的源忽略这个参数，`chapters` 也会是空列表——
     * 老调用方只传 id，行为不变。
     *
     * [includeRelated] 只影响「顺手多拿一份相关推荐」的源（现在是 picacg：每话一次 detail 会多打
     * 一次 `/recommendation`）。批量下载逐话取页时传 `false`；不传等价于原来的行为。
     */
    suspend fun detail(id: String, chapter: String? = null, includeRelated: Boolean = true): SourceGalleryDetail
}
