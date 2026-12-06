package com.hippo.ehviewer.sync

import com.ehviewer.core.sync.SyncConflict
import com.ehviewer.core.sync.SyncOp
import com.ehviewer.core.sync.SyncOpType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncConflictActionTest {
    private fun conflict(winnerDev: String, loserDev: String = "other") = SyncConflict(
        entity = "favorite",
        key = "eh:100",
        winner = SyncOp(seq = 10, dev = winnerDev, ts = 2_000, e = "favorite", k = "eh:100", op = SyncOpType.SET),
        loser = SyncOp(seq = 5, dev = loserDev, ts = 1_000, e = "favorite", k = "eh:100", op = SyncOpType.SET),
    )

    @Test
    fun `赢家是本机时判为本地侧`() {
        assertTrue(SyncConflictAction.isLocalSide(conflict("device-a"), "device-a"))
    }

    @Test
    fun `赢家是别的设备时不是本地侧`() {
        assertFalse(SyncConflictAction.isLocalSide(conflict("device-b"), "device-a"))
    }

    @Test
    fun `没有设备 id 时一律不是本地侧`() {
        assertFalse(SyncConflictAction.isLocalSide(conflict("device-a"), null))
        assertFalse(SyncConflictAction.isLocalSide(conflict("device-a"), ""))
    }

    @Test
    fun `两端设备 id 相同不会误判成冲突处理错边`() {
        // 理论上不该出现（同设备不会跟自己冲突），但真出现时按本地侧处理更安全：
        // 只清提示，不会拿远端值去覆盖本地
        assertTrue(SyncConflictAction.isLocalSide(conflict("device-a", "device-a"), "device-a"))
    }
}
