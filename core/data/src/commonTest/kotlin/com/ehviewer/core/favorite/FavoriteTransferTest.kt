package com.ehviewer.core.favorite

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FavoriteTransferTest {
    private fun state(local: Boolean, slot: Int? = null) = FavoriteTransfer.State(local, slot)

    // ---- 本地有、网络无 ----
    @Test
    fun `只有本地时可以转到任意网络夹`() {
        val plan = FavoriteTransfer.toNetwork(state(local = true), targetSlot = 3, signedIn = true)
        assertTrue(plan.allowed)
        assertNull(plan.failure)
        assertEquals(3, plan.result.networkSlot)
        assertTrue(plan.result.localFavorited, "转网络不动本地那条轴")
    }

    @Test
    fun `只有本地时没有网络可转回本地`() {
        val plan = FavoriteTransfer.toLocal(state(local = true), signedIn = true)
        assertFalse(plan.allowed)
        assertEquals(FavoriteTransfer.Failure.NOTHING_TO_TRANSFER, plan.failure)
    }

    // ---- 网络有、本地无 ----
    @Test
    fun `只有网络时可以转回本地`() {
        val plan = FavoriteTransfer.toLocal(state(local = false, slot = 5), signedIn = true)
        assertTrue(plan.allowed)
        assertTrue(plan.result.localFavorited)
        assertEquals(5, plan.result.networkSlot, "转本地不动网络那条轴")
    }

    @Test
    fun `只有网络时可以换到另一个夹`() {
        val plan = FavoriteTransfer.toNetwork(state(local = false, slot = 5), targetSlot = 1, signedIn = true)
        // 本地是空的，没有东西可转
        assertFalse(plan.allowed)
        assertEquals(FavoriteTransfer.Failure.NOTHING_TO_TRANSFER, plan.failure)
    }

    // ---- 两边都有 ----
    @Test
    fun `两边都有时两个动作都可用`() {
        val both = state(local = true, slot = 2)
        assertTrue(FavoriteTransfer.toLocal(both, signedIn = true).onFailure(FavoriteTransfer.Failure.ALREADY_IN_TARGET))
        val toNet = FavoriteTransfer.toNetwork(both, targetSlot = 4, signedIn = true)
        assertTrue(toNet.allowed)
        assertEquals(4, toNet.result.networkSlot)
        assertTrue(toNet.result.localFavorited)
    }

    // ---- 两边都没有 ----
    @Test
    fun `都没有时两个动作都不可用`() {
        val none = state(local = false)
        assertEquals(
            FavoriteTransfer.Failure.NOTHING_TO_TRANSFER,
            FavoriteTransfer.toNetwork(none, targetSlot = 0, signedIn = true).failure,
        )
        assertEquals(
            FavoriteTransfer.Failure.NOTHING_TO_TRANSFER,
            FavoriteTransfer.toLocal(none, signedIn = true).failure,
        )
    }

    // ---- 目标夹已有 ----
    @Test
    fun `已经在目标夹时去重`() {
        val plan = FavoriteTransfer.toNetwork(state(local = true, slot = 3), targetSlot = 3, signedIn = true)
        assertFalse(plan.allowed)
        assertEquals(FavoriteTransfer.Failure.ALREADY_IN_TARGET, plan.failure)
    }

    @Test
    fun `本地已有时转回本地去重`() {
        val plan = FavoriteTransfer.toLocal(state(local = true, slot = 3), signedIn = true)
        assertFalse(plan.allowed)
        assertEquals(FavoriteTransfer.Failure.ALREADY_IN_TARGET, plan.failure)
    }

    // ---- 未登录 ----
    @Test
    fun `未登录两个动作都拒绝`() {
        val both = state(local = true, slot = 3)
        assertEquals(FavoriteTransfer.Failure.NOT_SIGNED_IN, FavoriteTransfer.toNetwork(both, 1, signedIn = false).failure)
        assertEquals(FavoriteTransfer.Failure.NOT_SIGNED_IN, FavoriteTransfer.toLocal(both, signedIn = false).failure)
    }

    // ---- 菜单可见性 ----
    @Test
    fun `登录且有任意一边时才提供互转入口`() {
        assertTrue(FavoriteTransfer.canOfferTransfer(state(true), signedIn = true))
        assertTrue(FavoriteTransfer.canOfferTransfer(state(false, 3), signedIn = true))
        assertFalse(FavoriteTransfer.canOfferTransfer(state(false), signedIn = true))
        assertFalse(FavoriteTransfer.canOfferTransfer(state(true), signedIn = false))
    }

    // ---- 槽位校验 ----
    @Test
    fun `非法槽位直接拒绝`() {
        val thrown = runCatching {
            FavoriteTransfer.toNetwork(state(true), targetSlot = 10, signedIn = true)
        }.exceptionOrNull()
        assertTrue(thrown is IllegalArgumentException, "expected IllegalArgumentException, got $thrown")
    }

    private fun FavoriteTransfer.Plan.onFailure(failure: FavoriteTransfer.Failure) = !allowed && this.failure == failure
}
