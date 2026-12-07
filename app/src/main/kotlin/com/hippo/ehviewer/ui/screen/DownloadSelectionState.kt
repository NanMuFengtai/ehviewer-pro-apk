package com.hippo.ehviewer.ui.screen

/**
 * 下载页的多选状态（纯数据，单测锁住）。
 *
 * 之前这个状态直接存成 `mutableStateMapOf<Long, DownloadInfo>`，选择逻辑散在
 * 列表项、顶栏、FAB 十来处 lambdas 里，结果就是**网格视图那条路根本没接线**：
 * 长按网格卡片进的是详情页，批量导出/删除/暂停在网格下完全没有入口
 * （质检实测：长按进详情，三点菜单里也没有选择态）。
 *
 * 抽成不可变状态机之后，「进入选择态／全选／退出」只有一处实现，两套布局共用；
 * 选中项只存 gid，要 `DownloadInfo` 时从当前列表里取——过滤条件一变，
 * 就不会剩下一堆「已选 3 但只看得见 1 本」的幽灵选中。
 */
data class DownloadSelectionState(val selected: Set<Long> = emptySet()) {

    /** 有选中项就是选择态：长按任意一张卡就进得去。 */
    val active: Boolean get() = selected.isNotEmpty()

    val count: Int get() = selected.size

    fun contains(gid: Long): Boolean = gid in selected

    /** 长按/点击都要能进选择态，所以这个动作必须幂等。 */
    fun select(gid: Long): DownloadSelectionState = if (gid in selected) this else copy(selected = selected + gid)

    /** 选择态里再点同一张卡 = 取消它。 */
    fun toggle(gid: Long): DownloadSelectionState = if (gid in selected) copy(selected = selected - gid) else copy(selected = selected + gid)

    /** 全选只选**当前列表里看得见的**，不是整个库。 */
    fun selectAll(gids: Collection<Long>): DownloadSelectionState = copy(selected = gids.toSet())

    fun exit(): DownloadSelectionState = DownloadSelectionState()

    /**
     * 过滤条件变了之后调用：只保留还在列表里的选中项。
     *
     * 切到别的标签还留着选中项的话，批量删除会删掉用户看不见的书——这比多选进不去更危险。
     */
    fun retain(gids: Collection<Long>): DownloadSelectionState {
        val visible = gids.toSet()
        val kept = selected intersect visible
        return if (kept.size == selected.size) this else copy(selected = kept)
    }
}
