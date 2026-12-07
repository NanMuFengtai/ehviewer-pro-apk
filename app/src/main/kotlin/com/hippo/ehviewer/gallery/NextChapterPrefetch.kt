package com.hippo.ehviewer.gallery

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 「下一话预加载」的判定与契约。
 *
 * 只在**停在末屏**、**有下一话**、**下一话在本地**、**还没预取过**时预取，
 * 而且只预取第一屏（双页一屏最多两张）。在线本不预取：会抢网络和带宽，收益也不稳定。
 */
fun shouldPrefetchNextChapter(
    atEnd: Boolean,
    hasNextChapter: Boolean,
    nextChapterLocal: Boolean,
    alreadyPrefetched: Boolean,
): Boolean = atEnd && hasNextChapter && nextChapterLocal && !alreadyPrefetched

/**
 * 能预取下一话的加载器（目前是 picacg 这类多话本 + 已下载到本地的）。
 *
 * 实现方自己负责「下一话在不在本地」和「解几张」；返回解出来的张数，
 * 0 表示不适用（在线本、没有下一话、第一屏本地缺页）。
 */
interface NextChapterPrefetcher {
    /** 本次预取缓存的作用域（站点|作品|话），要和新话加载器一致。 */
    fun nextChapterPrefetchScope(): String?

    /** 下一话是不是已经下到本地了（在线本不预取）。只读本地清单，不联网。 */
    suspend fun isNextChapterLocal(): Boolean

    /**
     * 解出下一话第一屏的图放进 [PagePrefetchCache]。
     *
     * [screenIndexes] 是第一屏包含的逻辑页下标（单页 `[0]`；双页且不封面独占 `[0, 1]`）。
     * 返回真正解出来的张数。调用方负责取消：被取消时未取走的图会在 [PagePrefetchCache.discardScope] 里释放。
     */
    suspend fun prefetchNextChapterFirstScreen(screenIndexes: List<Int>): Int
}

/**
 * 预取开关的「这次要不要跑」状态机（碰屏取消、翻页后恢复）。
 *
 * 拆成独立类是为了能在单测里钉住取消路径：碰一下 → 不再预取；翻到别的页再回来 → 重新允许。
 * [suppressed] 是 Compose 快照状态，阅读器那边一变就会取消正在跑的预取协程。
 */
class NextChapterPrefetchGate {
    var suppressed by mutableStateOf(false)
        private set

    /** 用户碰了屏幕：这次不预取。 */
    fun onTouch() {
        suppressed = true
    }

    /** 页变了（翻走 / 又翻回末屏）：恢复允许。 */
    fun onPageChanged() {
        suppressed = false
    }

    fun shouldRun(
        atEnd: Boolean,
        hasNextChapter: Boolean,
        nextChapterLocal: Boolean,
        alreadyPrefetched: Boolean,
    ): Boolean = !suppressed && shouldPrefetchNextChapter(
        atEnd = atEnd,
        hasNextChapter = hasNextChapter,
        nextChapterLocal = nextChapterLocal,
        alreadyPrefetched = alreadyPrefetched,
    )
}
