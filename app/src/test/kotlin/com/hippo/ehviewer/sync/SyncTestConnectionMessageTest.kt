package com.hippo.ehviewer.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「测试连接」四种组合的文案。
 *
 * 为什么单独测：这四种情况的**下一步完全不同**，说错一句用户就去干错事——
 * - 根目录在、写不进 → 去改权限；
 * - 根目录不在、能建   → 什么都不用做，首次同步会建（首次配置的常态）；
 * - 根目录不在、也建不出 → 地址里那一级目录本身不存在，去改权限没用，要去服务端建目录或换地址。
 *
 * 之前一律说成「根目录不可写（检查目录权限）」，第三种情况把人引到错方向（质检实测）。
 */
class SyncTestConnectionMessageTest {

    @Test
    fun rootExistsAndWritable() {
        assertEquals("连接正常，根目录可写", SyncTestConnection.messageFor(rootExists = true, writable = true))
    }

    @Test
    fun missingRootButWritableSaysAutoCreate() {
        val msg = SyncTestConnection.messageFor(rootExists = false, writable = true)
        assertEquals("连接正常，根目录还不存在，首次同步会自动创建", msg)
        // 这条最要紧：不能出现「权限」「不可写」字样，否则用户会去改权限
        assertTrue("不该提权限：$msg", !msg.contains("权限") && !msg.contains("不可写"))
    }

    @Test
    fun rootExistsNotWritableIsPermissionProblem() {
        val msg = SyncTestConnection.messageFor(
            rootExists = true,
            writable = false,
            writeFailure = "没有建目录的权限：ehviewer-pro/.ehviewer-pro-write-probe",
        )
        assertTrue(msg, msg.startsWith("连接正常，但根目录不可写"))
        assertTrue(msg, msg.contains("检查目录权限"))
        assertTrue("原因要透出来，否则用户不知道差在哪：$msg", msg.contains("没有建目录的权限"))
    }

    @Test
    fun missingRootNotWritablePointsAtAddress() {
        val msg = SyncTestConnection.messageFor(
            rootExists = false,
            writable = false,
            writeFailure = "父目录不存在：/ehviewer-pro",
        )
        // 结论要明确：这个地址直接同步会失败，别让用户以为「首次同步会自动创建」
        assertTrue(msg, msg.contains("不存在"))
        assertTrue("必须说清同步会失败：$msg", msg.contains("同步会失败"))
        assertTrue("要给出下一步：$msg", msg.contains("建好") || msg.contains("换"))
        assertTrue("原因要透出来：$msg", msg.contains("父目录不存在"))
        // 这条不能说「检查目录权限」——权限没问题，是目录不存在
        assertTrue("不该指向权限：$msg", !msg.contains("检查目录权限"))
    }

    @Test
    fun cleartextPolicyMessageBecomesActionable() {
        // 1.0.108 真机原文（正式包连 http WebDAV）
        val raw = "网络请求失败（PROPFIND）：CLEARTEXT communication to 10.0.2.2 " +
            "not permitted by network security policy"
        val msg = SyncTestConnection.networkFailureText(raw)

        assertTrue("要指出是 http：$msg", msg.contains("http"))
        assertTrue("要给下一步（换 https）：$msg", msg.contains("https"))
        // 不能把平台原文甩给用户：他只会去查网络
        assertFalse("不该出现平台原文：$msg", msg.contains("CLEARTEXT"))
        assertFalse("不该说成网络不通：$msg", msg.contains("网络不通"))
    }

    @Test
    fun otherNetworkFailureKeepsTheReason() {
        val msg = SyncTestConnection.networkFailureText("Failed to connect to /10.0.2.2:18080")
        assertTrue(msg, msg.startsWith("网络不通："))
        assertTrue(msg, msg.contains("10.0.2.2:18080"))
        // 空原因也要有话说，不能只剩一个冒号
        assertTrue(SyncTestConnection.networkFailureText(null).startsWith("网络不通："))
    }

    @Test
    fun nullFailureDoesNotProduceEmptyReason() {
        val msg = SyncTestConnection.messageFor(rootExists = true, writable = false, writeFailure = null)
        assertTrue(msg, msg.contains("未知原因"))
    }
}
