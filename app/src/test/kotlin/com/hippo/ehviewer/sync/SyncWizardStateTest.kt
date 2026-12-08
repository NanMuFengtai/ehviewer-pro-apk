package com.hippo.ehviewer.sync

import com.hippo.ehviewer.sync.SyncWizardState.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 向导的状态机：什么时候能往下走、失败之后停在哪。
 *
 * 最要紧的一条是 [canSync]：必须**测试成功过**才能点「开始首次同步」，
 * 不是「点过测试」。放宽成后者，用户会在没连通的地址上跑同步，然后拿着
 * 一个网络错误来问「为什么同步失败」。
 */
class SyncWizardStateTest {
    private fun connected() = SyncWizardState(address = "https://dav.example.com/dav", testOk = true)

    @Test
    fun startsAtAddressStep() {
        assertEquals(Step.ADDRESS, SyncWizardState().step)
    }

    @Test
    fun emptyAddressCannotAdvance() {
        val s = SyncWizardState()
        assertNotNull(s.addressError)
        assertFalse(s.canTest)
        assertEquals("校验不过就停在原地", Step.ADDRESS, s.goTest().step)
    }

    @Test
    fun validAddressCanAdvanceToTest() {
        val s = SyncWizardState(address = "dav.example.com/dav")
        assertNull(s.addressError)
        assertTrue(s.canTest)
        assertEquals(Step.TEST, s.goTest().step)
    }

    @Test
    fun webPageAddressIsBlockedWithReason() {
        val s = SyncWizardState(address = "https://cloud.example.com/apps/files")
        assertNotNull(s.addressError)
        assertFalse(s.canTest)
    }

    @Test
    fun cannotSyncBeforeTestSucceeds() {
        val untested = connected().copy(testOk = null, step = Step.TEST)
        assertFalse("没测过不能同步", untested.canSync)
        assertEquals(Step.TEST, untested.goSync().step)
    }

    @Test
    fun failedTestCannotSync() {
        val failed = connected().copy(testOk = false, step = Step.TEST)
        assertFalse(failed.canSync)
        assertEquals(Step.TEST, failed.goSync().step)
    }

    @Test
    fun successfulTestCanSync() {
        val ok = connected().copy(step = Step.TEST)
        assertTrue(ok.canSync)
        assertEquals(Step.SYNC, ok.goSync().step)
    }

    @Test
    fun backClearsPreviousResult() {
        val s = connected().copy(step = Step.SYNC, syncOk = true)
        val back = s.back()
        assertEquals(Step.TEST, back.step)
        assertNull("回上一步要清掉旧的同步结果", back.syncOk)
    }

    @Test
    fun failedSyncStaysOnSyncStep() {
        val s = connected().copy(step = Step.SYNC).syncing().synced(false, "网络不通")
        assertEquals("失败不能跳到完成页", Step.SYNC, s.step)
        assertEquals(false, s.syncOk)
    }

    @Test
    fun successfulSyncGoesToDone() {
        val s = connected().copy(step = Step.SYNC).syncing().synced(true, "同步完成")
        assertEquals(Step.DONE, s.step)
        assertEquals(true, s.syncOk)
    }

    @Test
    fun busyBlocksBothButtons() {
        val s = connected().copy(step = Step.TEST)
        assertFalse(s.testing().canTest)
        assertFalse(s.copy(busy = true).canSync)
    }
}
