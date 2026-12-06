package com.hippo.ehviewer.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class TapZoneResolverTest {
    @Test
    fun boundariesWithDefaultEdge() {
        val config = TapZoneConfig(edgePercent = 20)
        // 左区 [0, 0.20)，中区 [0.20, 0.80)，右区 [0.80, 1]
        assertEquals(TapZoneAction.PREV, resolveTapZone(0f, config))
        assertEquals(TapZoneAction.PREV, resolveTapZone(0.19f, config))
        assertEquals(TapZoneAction.MENU, resolveTapZone(0.20f, config))
        assertEquals(TapZoneAction.MENU, resolveTapZone(0.79f, config))
        assertEquals(TapZoneAction.NEXT, resolveTapZone(0.80f, config))
        assertEquals(TapZoneAction.NEXT, resolveTapZone(1f, config))
    }

    @Test
    fun edgeZeroMeansWholeScreenIsCenter() {
        val config = TapZoneConfig(edgePercent = 0)
        assertEquals(0f, config.edgeFraction)
        assertEquals(TapZoneAction.MENU, resolveTapZone(0f, config))
        assertEquals(TapZoneAction.MENU, resolveTapZone(0.5f, config))
        assertEquals(TapZoneAction.MENU, resolveTapZone(0.999f, config))
    }

    @Test
    fun maxEdgeLeavesTenPercentCenter() {
        val config = TapZoneConfig(edgePercent = TapZoneConfig.MAX_EDGE_PERCENT)
        assertEquals(0.45f, config.edgeFraction)
        assertEquals(TapZoneAction.PREV, resolveTapZone(0.44f, config))
        assertEquals(TapZoneAction.MENU, resolveTapZone(0.45f, config))
        assertEquals(TapZoneAction.MENU, resolveTapZone(0.54f, config))
        assertEquals(TapZoneAction.NEXT, resolveTapZone(0.55f, config))
    }

    @Test
    fun outOfRangeCoordinatesAreClamped() {
        val config = TapZoneConfig(edgePercent = 20)
        // 负坐标按最左、超过 1 按最右
        assertEquals(config.left, resolveTapZone(-0.5f, config))
        assertEquals(config.right, resolveTapZone(1.5f, config))
    }

    @Test
    fun edgePercentIsClamped() {
        assertEquals(0f, TapZoneConfig(edgePercent = -10).edgeFraction)
        assertEquals(0.45f, TapZoneConfig(edgePercent = 100).edgeFraction)
    }

    @Test
    fun everyActionCombinationMapsToTheConfiguredZone() {
        val actions = TapZoneAction.entries
        actions.forEach { left ->
            actions.forEach { center ->
                actions.forEach { right ->
                    val config = TapZoneConfig(
                        edgePercent = 20,
                        left = left,
                        center = center,
                        right = right,
                    )
                    assertEquals(
                        "左区应返回 $left（配置 $left/$center/$right）",
                        left,
                        resolveTapZone(0.1f, config),
                    )
                    assertEquals(
                        "中区应返回 $center（配置 $left/$center/$right）",
                        center,
                        resolveTapZone(0.5f, config),
                    )
                    assertEquals(
                        "右区应返回 $right（配置 $left/$center/$right）",
                        right,
                        resolveTapZone(0.9f, config),
                    )
                }
            }
        }
    }

    @Test
    fun noneIsNotTurnedIntoMenu() {
        val config = TapZoneConfig(
            edgePercent = 30,
            left = TapZoneAction.NONE,
            center = TapZoneAction.NONE,
            right = TapZoneAction.NONE,
        )
        assertEquals(TapZoneAction.NONE, resolveTapZone(0.1f, config))
        assertEquals(TapZoneAction.NONE, resolveTapZone(0.5f, config))
        assertEquals(TapZoneAction.NONE, resolveTapZone(0.95f, config))
    }

    @Test
    fun physicalSideDoesNotFlipInRtl() {
        // 动作是语义的：左区就是左边，RTL 不改变归属。同一配置同一坐标结果恒定。
        val config = TapZoneConfig(edgePercent = 25, left = TapZoneAction.NEXT, right = TapZoneAction.PREV)
        repeat(3) {
            assertEquals(TapZoneAction.NEXT, resolveTapZone(0.1f, config))
            assertEquals(TapZoneAction.PREV, resolveTapZone(0.9f, config))
        }
    }

    @Test
    fun fromValueFallsBackToPrev() {
        assertEquals(TapZoneAction.PREV, TapZoneAction.fromValue(-1))
        assertEquals(TapZoneAction.PREV, TapZoneAction.fromValue(99))
        assertEquals(TapZoneAction.MENU, TapZoneAction.fromValue(2))
        assertEquals(TapZoneAction.NONE, TapZoneAction.fromValue(3))
    }
}
