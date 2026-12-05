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
     */
    suspend fun detail(id: String): SourceGalleryDetail
}
