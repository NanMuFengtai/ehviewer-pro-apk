package com.ehviewer.core.download

/**
 * 断点恢复时的进度与待下页（纯函数，单测锁住）。
 *
 * 多话本最容易出「看起来对、实际错」的地方就在这儿：计划层会**剔除已经整话下完的话**
 * （不然整本重复点会重扫一遍所有话），于是计划里的页号是「剩下那几话」的相对页号，
 * 而进度条的分母必须是整本。两边混在一起就会出现「暂停继续后 18/24 变成 6/12」。
 *
 * 约定：
 * - [planPages]：本次计划里要下的页数（可能只是半本）
 * - [donePages]：计划外、盘上已经下完的页数
 * - [bookTotal]：整本页数
 * - [existing]：盘上已经存在的**计划内**页号（0 until planPages）
 */
data class ResumeProgress(
    /** 已经完成的页数（含计划外那部分），进度的分子 */
    val finished: Int,
    /** 整本页数，进度的分母 */
    val total: Int,
    /** 还要下的计划内页号 */
    val pending: List<Int>,
)

fun resumeProgress(
    planPages: Int,
    donePages: Int,
    bookTotal: Int,
    existing: Iterable<Int>,
): ResumeProgress {
    // 计划页 + 已完成页才是「这一本已知的页数」；源给的整本页数可能更大（还有别的话）
    val total = maxOf(bookTotal, planPages + donePages).coerceAtLeast(0)
    // 去重后再数：同一个页号可能在字节表里出现两次（同目录两种扩展名）
    val presentSet = existing.filter { it in 0 until planPages }.toSet()
    // 完成数不能超过总数：删过文件、清单变化都可能有这种脏账
    val finished = (donePages + presentSet.size).coerceIn(0, total)
    val pending = (0 until planPages).filter { it !in presentSet }
    return ResumeProgress(finished = finished, total = total, pending = pending)
}
