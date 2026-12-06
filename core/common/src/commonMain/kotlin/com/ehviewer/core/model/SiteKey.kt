package com.ehviewer.core.model

/**
 * 内容源的稳定字符串标识。
 *
 * 为什么不复用 app 里的 [com.hippo.ehviewer.Sites]：那套是 Int，只服务「当前选中哪个源」这个瞬时状态；
 * 这里要进数据库主键、要跨 iOS 端传、要出现在同步日志里，所以必须是稳定且可读的字符串。
 * **改这里的值等于改数据库主键，绝不允许**。
 */
object SiteKey {
    const val EH = "eh"
    const val NHENTAI = "nhentai"
    const val JM = "jm"
    const val HITOMI = "hitomi"
    const val HTMANGA = "htmanga"
    const val PICACG = "picacg"

    /** 已知站点，用于校验和迁移时的断言。 */
    val all = arrayOf(EH, NHENTAI, JM, HITOMI, HTMANGA, PICACG)

    fun isValid(key: String) = key in all
}
