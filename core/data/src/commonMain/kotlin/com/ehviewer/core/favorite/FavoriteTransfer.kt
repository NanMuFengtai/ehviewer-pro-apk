package com.ehviewer.core.favorite

/**
 * 本地收藏与网络收藏夹之间的互转规则。
 *
 * 25 版起这是两条独立的轴：一本可以「本地收了、网络夹 3 也收了」，也可以只在一边。
 * 互转只是「把一轴的状态复制到另一轴」，不删原来那边——删由调用方决定。
 *
 * 抽成纯函数是因为这里最容易出现「菜单里两个勾都对，但转完状态不对」的问题，
 * 而它跟网络、数据库无关，完全可以在单测里穷举。
 */
object FavoriteTransfer {
    /** 转不了的原因，调用方直接拿去显示。 */
    enum class Failure {
        /** 没登录，网络收藏夹动不了 */
        NOT_SIGNED_IN,

        /** 要复制的那一边本来就是空的，没东西可转 */
        NOTHING_TO_TRANSFER,

        /** 网络收藏已经在目标夹里了，不需要再转一次 */
        ALREADY_IN_TARGET,
    }

    /** 一本画廊在两条轴上的当前状态。 */
    data class State(
        val localFavorited: Boolean,
        /** 网络夹槽位，null 表示没有网络收藏 */
        val networkSlot: Int?,
    )

    data class Plan(
        val allowed: Boolean,
        val failure: Failure? = null,
        /** 转完之后的状态（allowed 为 false 时等于原状态） */
        val result: State,
    )

    /**
     * 本地 → 网络收藏夹 [targetSlot]。
     *
     * 只看「本地有没有」，不看网络有没有：网络已经在别的夹时，转过去等于换夹。
     */
    fun toNetwork(state: State, targetSlot: Int, signedIn: Boolean): Plan {
        if (targetSlot !in 0..9) {
            throw IllegalArgumentException("Favorite slot out of range: $targetSlot")
        }
        if (!signedIn) return Plan(false, Failure.NOT_SIGNED_IN, state)
        if (!state.localFavorited) return Plan(false, Failure.NOTHING_TO_TRANSFER, state)
        if (state.networkSlot == targetSlot) return Plan(false, Failure.ALREADY_IN_TARGET, state)
        return Plan(true, result = state.copy(networkSlot = targetSlot))
    }

    /**
     * 网络收藏夹 → 本地。
     *
     * 网络那边有才算有东西可转；本地已经有的话就是幂等成功（不报「已在」，
     * 因为用户点的是「转回本地」，结果一致就算成功）。
     */
    fun toLocal(state: State, signedIn: Boolean): Plan {
        if (!signedIn) return Plan(false, Failure.NOT_SIGNED_IN, state)
        if (state.networkSlot == null) return Plan(false, Failure.NOTHING_TO_TRANSFER, state)
        if (state.localFavorited) return Plan(false, Failure.ALREADY_IN_TARGET, state)
        return Plan(true, result = state.copy(localFavorited = true))
    }

    /** 菜单里两条互转动作是不是该出现（只在 E 站且登录后给）。 */
    fun canOfferTransfer(state: State, signedIn: Boolean): Boolean = signedIn && (state.localFavorited || state.networkSlot != null)
}
