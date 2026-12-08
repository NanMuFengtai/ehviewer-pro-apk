package com.ehviewer.core.reader

/** 跨话自动衔接的一档倒计时（3 档 ≈ 2.1 秒）。 */
const val AUTO_NEXT_CHAPTER_STEP_MS = 700L

/** 倒计时一共几档；[AUTO_NEXT_CHAPTER_STEP_MS] × 这个数 = 末屏停留多久后跳话。 */
const val AUTO_NEXT_CHAPTER_STEP_COUNT = 3

/**
 * 倒计时为什么没跳（或为什么被取消）。
 *
 * 这些值会原样出现在 debug 日志的 `reason=` 里，所以 [label] 是中文短句——
 * 质检看日志就能判断「我等了 3 秒它没跳，是因为我碰了屏，还是因为这本来就是最后一话」。
 */
enum class AutoNextCancelReason(val label: String) {
    DISABLED("设置已关"),
    WEBTOON("条漫不参与"),
    LAST_CHAPTER("已是最后一话"),
    LEFT_END("离开末屏"),
    APP_BAR("打开顶栏"),
    TOUCH("碰屏"),
    LEAVE_READER("退出阅读器"),
}

/**
 * 「读完自动进下一话」的倒计时状态。
 *
 * [fired] 只在倒计时走完、还没切话的那一小段为 true：切话会重建整个阅读器，
 * 中间要是有重组（比如顶栏动画）不能让倒计时重新起跑。
 */
data class AutoNextChapterState(
    /** 还剩几档；0 表示没在倒计时。 */
    val stepsLeft: Int = 0,
    val fired: Boolean = false,
    val cancelReason: AutoNextCancelReason? = null,
) {
    val running: Boolean get() = stepsLeft > 0

    /** 以毫秒计的剩余时间，日志里打这个。 */
    val remainingMs: Long get() = stepsLeft * AUTO_NEXT_CHAPTER_STEP_MS

    /** 浮层上显示的秒数；没在倒计时是 null。 */
    val displaySecond: Int? get() = stepsLeft.takeIf { it > 0 }
}

/**
 * 按当前条件推进状态机。
 *
 * 和 Android 阅读器里那个 `shouldAutoAdvanceChapter` 是同一套判据，只是这里还要说明「为什么不做」——
 * app 侧留了一条单测钉住两者结论一致，免得以后改一个忘了另一个。
 *
 * 放在 core 是因为两端共用一份：Android 阅读器（`app/.../ReaderScreen.kt`）和 iOS 阅读器
 * （`shared/.../ui/ReaderScreen.kt`）都调这三个函数，谁也不许再写第二份。
 */
fun autoNextChapterEvaluate(
    state: AutoNextChapterState,
    enabled: Boolean,
    webtoon: Boolean,
    hasNextChapter: Boolean,
    atEnd: Boolean,
    appBarVisible: Boolean,
): AutoNextChapterState {
    val reason = when {
        !enabled -> AutoNextCancelReason.DISABLED
        webtoon -> AutoNextCancelReason.WEBTOON
        !hasNextChapter -> AutoNextCancelReason.LAST_CHAPTER
        !atEnd -> AutoNextCancelReason.LEFT_END
        appBarVisible -> AutoNextCancelReason.APP_BAR
        else -> null
    }
    if (reason != null) {
        return if (state.running) state.copy(stepsLeft = 0, cancelReason = reason) else state.copy(cancelReason = reason)
    }
    // 条件仍成立：没在倒计时也没触发过就开始；正在倒计时就原样保持（别被重组打断）
    return if (state.running || state.fired) state else state.copy(stepsLeft = AUTO_NEXT_CHAPTER_STEP_COUNT, cancelReason = null)
}

/** 过了一档。最后一档走完时 [AutoNextChapterState.fired] 置 true。 */
fun autoNextChapterTick(state: AutoNextChapterState): AutoNextChapterState = when {
    !state.running -> state
    state.stepsLeft <= 1 -> state.copy(stepsLeft = 0, fired = true)
    else -> state.copy(stepsLeft = state.stepsLeft - 1)
}

/** 显式取消（碰屏、退出阅读器）。不在倒计时时也记下原因，日志能解释「为什么没跳」。 */
fun autoNextChapterCancel(state: AutoNextChapterState, reason: AutoNextCancelReason): AutoNextChapterState = state.copy(stepsLeft = 0, cancelReason = reason)
