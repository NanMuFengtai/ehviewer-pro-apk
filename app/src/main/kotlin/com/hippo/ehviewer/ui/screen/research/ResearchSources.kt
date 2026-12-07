package com.hippo.ehviewer.ui.screen.research

import com.ehviewer.core.model.SiteKey

/**
 * 换源重搜的源枚举、映射结果、查询映射规则都在 core：
 * `com.ehviewer.core.source.search.QueryMapping`（iOS 共用同一份，18 条单测）。
 *
 * 这里只剩 Android 侧真正需要的那层薄包装：
 * - [siteKey]：卡片 key 用 `"$siteKey:$id"`，两站同 id 不会串味；
 * - [researchSourceOfSiteKey]：页面入参是字符串站点键，转回枚举；未知站点沿用原来的兜底（当 E 站），
 *   禁漫本来就不会进这个页面。
 *
 * **别在这里再写一遍映射规则**——两份规则漂移过，就是这次合并的原因。
 */
typealias ResearchSource = com.ehviewer.core.source.search.ResearchSource
typealias MappedQuery = com.ehviewer.core.source.search.MappedQuery
typealias UnsupportedQuery = com.ehviewer.core.source.search.UnsupportedQuery
typealias UnsupportedCode = com.ehviewer.core.source.search.UnsupportedCode

/** 与 `SiteKey` 一一对应，显式写死：哪边改了名字，编译期就会发现对不上。 */
val ResearchSource.siteKey: String
    get() = when (this) {
        ResearchSource.EH -> SiteKey.EH
        ResearchSource.NHENTAI -> SiteKey.NHENTAI
        ResearchSource.HITOMI -> SiteKey.HITOMI
        ResearchSource.HTMANGA -> SiteKey.HTMANGA
        ResearchSource.PICACG -> SiteKey.PICACG
    }

fun researchSourceOfSiteKey(site: String): ResearchSource = ResearchSource.entries.firstOrNull { it.siteKey == site } ?: ResearchSource.EH
