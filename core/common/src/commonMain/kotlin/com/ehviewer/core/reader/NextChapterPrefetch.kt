package com.ehviewer.core.reader

/**
 * 「停在末屏时预取下一话首屏」的判据。
 *
 * 纯逻辑、零依赖：Android 在 `PagePrefetchCache` 前面用它，iOS 在 `NextChapterPrefetch`
 * 前面用它，两端的触发条件和跳过原因必须同口径，所以放 core，不各写一份。
 *
 * 只回答「要不要预取、预取哪一话的哪几页」，不碰 IO、不碰图片：
 * 真正的读盘和解码在各自平台层。
 */
enum class PrefetchSkip(val label: String) {
    /** 没停在最后一屏（双页按屏算，末屏 ≠ 末页）。 */
    NOT_LAST_SCREEN("不在末屏"),

    /** 已经是最后一话。 */
    LAST_CHAPTER("已是最后一话"),

    /** 下一话没下完：在线本不预取，别抢网络。 */
    ONLINE("下一话不在本地"),

    /** 纵向连续滚动没有「下一话」这个动作。 */
    VERTICAL("纵向模式不预取"),

    /** 调用方把预取关了（冒烟对照组 / 设置）。 */
    DISABLED("预取已关"),

    /** 这一话的首屏已经在缓存里，别重复取。 */
    ALREADY("已经预取过"),

    /** 第一屏没有可取的页（页表为空 / 屏号越界）。 */
    NO_PAGES("没有可预取的页"),
}

sealed interface PrefetchDecision {
    /** 预取 [chapterIndex] 这一话的 [pages]（逻辑页，0 基）。 */
    data class Start(val chapterIndex: Int, val pages: List<Int>) : PrefetchDecision

    /** 不预取，[reason] 只用于日志和界面判定。 */
    data class Skip(val reason: PrefetchSkip) : PrefetchDecision
}

/**
 * 判断当前这一刻要不要预取下一话首屏。
 *
 * @param atLastScreen 是否停在最后一屏
 * @param vertical 是否纵向连续滚动
 * @param enabled 预取开关（冒烟对照组会传 false）
 * @param chapterIndex 当前是第几话（0 基）
 * @param chapterCount 一共几话（单话本为 1）
 * @param nextChapterLocal 下一话是否整话在本地（没下完就是 false）
 * @param alreadyPrefetched 下一话首屏是否已经在缓存里
 * @param firstScreenPages 下一话第一屏包含的逻辑页（单页 `[0]`；双页不封面独占 `[0, 1]`）
 */
fun decideNextChapterPrefetch(
    atLastScreen: Boolean,
    vertical: Boolean,
    enabled: Boolean,
    chapterIndex: Int,
    chapterCount: Int,
    nextChapterLocal: Boolean,
    alreadyPrefetched: Boolean,
    firstScreenPages: List<Int>,
): PrefetchDecision = when {
    !enabled -> PrefetchDecision.Skip(PrefetchSkip.DISABLED)
    !atLastScreen -> PrefetchDecision.Skip(PrefetchSkip.NOT_LAST_SCREEN)
    vertical -> PrefetchDecision.Skip(PrefetchSkip.VERTICAL)
    chapterIndex + 1 >= chapterCount -> PrefetchDecision.Skip(PrefetchSkip.LAST_CHAPTER)
    !nextChapterLocal -> PrefetchDecision.Skip(PrefetchSkip.ONLINE)
    alreadyPrefetched -> PrefetchDecision.Skip(PrefetchSkip.ALREADY)
    firstScreenPages.isEmpty() -> PrefetchDecision.Skip(PrefetchSkip.NO_PAGES)
    else -> PrefetchDecision.Start(chapterIndex + 1, firstScreenPages)
}
