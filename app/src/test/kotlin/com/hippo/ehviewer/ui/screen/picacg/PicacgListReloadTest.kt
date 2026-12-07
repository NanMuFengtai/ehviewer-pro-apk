package com.hippo.ehviewer.ui.screen.picacg

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「从别的页面回到列表时要不要重拉」的规则。
 *
 * 这条规则看着琐碎，但它决定了「在详情页取消收藏 → 返回收藏列表，那一条还在不在」。
 * 之前收藏列表和其它模式共用一个 onResume，登录态没变就直接 return，取消完收藏返回还是旧列表。
 */
class PicacgListReloadTest {

    @Test
    fun favoritesModeAlwaysReloadsOnResume() {
        assertTrue(picacgShouldReloadOnResume(PICACG_MODE_FAVORITES, signedIn = true, loginChanged = false))
    }

    @Test
    fun otherModesDoNotReloadWhenLoginUnchanged() {
        // 最新/热门/分类返回时不动，免得白刷一次还把滚动位置顶掉
        assertFalse(picacgShouldReloadOnResume(PICACG_MODE_LATEST, signedIn = true, loginChanged = false))
        assertFalse(picacgShouldReloadOnResume(PICACG_MODE_POPULAR, signedIn = true, loginChanged = false))
        assertFalse(picacgShouldReloadOnResume(PICACG_MODE_CATEGORY, signedIn = true, loginChanged = false))
    }

    @Test
    fun loginChangeReloadsAnyMode() {
        assertTrue(picacgShouldReloadOnResume(PICACG_MODE_LATEST, signedIn = true, loginChanged = true))
        assertTrue(picacgShouldReloadOnResume(PICACG_MODE_FAVORITES, signedIn = true, loginChanged = true))
    }

    @Test
    fun signedOutNeverFetches() {
        // 未登录不发请求：页面显示「去登录」，而不是拿一次注定 401 的请求去刷
        assertFalse(picacgShouldReloadOnResume(PICACG_MODE_FAVORITES, signedIn = false, loginChanged = true))
        assertFalse(picacgShouldReloadOnResume(PICACG_MODE_LATEST, signedIn = false, loginChanged = false))
    }
}
