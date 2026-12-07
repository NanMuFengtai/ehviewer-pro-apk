package com.ehviewer.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 「已连接的设备」列表的判据。
 *
 * 这一层的价值全在「什么时候能删」——判错一次就是把一台还在用的设备的未合并变更删掉。
 * 所以时间解析、年龄、本机保护、未知时间不删，每条都要钉住。
 */
class SyncDeviceListTest {
    private val now = 1_796_601_600_000L // 2026-12-07 00:00:00 UTC
    private val dayMs = 86_400_000L

    private fun info(
        id: String = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
        bytes: Long? = 1_024,
        modified: String? = "Mon, 07 Dec 2026 00:00:00 GMT",
        self: Boolean = false,
    ) = SyncDeviceInfo(deviceId = id, opBytes = bytes, lastModified = modified, isSelf = self)

    private fun httpDate(ms: Long): String {
        // 从基准值反推：测试里只构造「now - n 天」，直接用已知串更可靠
        val days = (now - ms) / dayMs
        return when (days) {
            0L -> "Mon, 07 Dec 2026 00:00:00 GMT"
            1L -> "Sun, 06 Dec 2026 00:00:00 GMT"
            7L -> "Mon, 30 Nov 2026 00:00:00 GMT"
            20L -> "Tue, 17 Nov 2026 00:00:00 GMT"
            29L -> "Sat, 08 Nov 2026 00:00:00 GMT"
            30L -> "Fri, 07 Nov 2026 00:00:00 GMT"
            45L -> "Sun, 25 Oct 2026 00:00:00 GMT"
            else -> error("没准备 $days 天的日期串")
        }
    }

    @Test
    fun `短 id 只露前八位`() {
        assertEquals("aaaaaaaa…", SyncDeviceList.shortId("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"))
        assertEquals("devB", SyncDeviceList.shortId("devB"))
    }

    @Test
    fun `RFC1123 能解析到毫秒`() {
        assertEquals(784_111_777_000L, SyncDeviceList.parseLastModified("Sun, 06 Nov 1994 08:49:37 GMT"))
        assertEquals(0L, SyncDeviceList.parseLastModified("Thu, 01 Jan 1970 00:00:00 GMT"))
        assertEquals(1_796_601_600_000L, SyncDeviceList.parseLastModified("Mon, 07 Dec 2026 00:00:00 GMT"))
    }

    @Test
    fun `RFC850 与两位年份也能认`() {
        assertEquals(784_111_777_000L, SyncDeviceList.parseLastModified("Sunday, 06-Nov-94 08:49:37 GMT"))
        assertEquals(784_111_777_000L, SyncDeviceList.parseLastModified("06-Nov-1994 08:49:37 GMT"))
    }

    @Test
    fun `认不出来的时间一律 null 不猜`() {
        assertNull(SyncDeviceList.parseLastModified(null))
        assertNull(SyncDeviceList.parseLastModified(""))
        assertNull(SyncDeviceList.parseLastModified("不知道"))
        assertNull(SyncDeviceList.parseLastModified("Mon, 07 Xxx 2026 00:00:00 GMT"))
        assertNull(SyncDeviceList.parseLastModified("Mon, 07 Dec 2026"))
    }

    @Test
    fun `刚写过的是 ACTIVE，满三十天才 STALE`() {
        assertEquals(SyncDeviceState.ACTIVE, SyncDeviceList.stateOf(info(modified = httpDate(now)), now))
        assertEquals(SyncDeviceState.ACTIVE, SyncDeviceList.stateOf(info(modified = httpDate(now - dayMs)), now))
        assertEquals(SyncDeviceState.ACTIVE, SyncDeviceList.stateOf(info(modified = httpDate(now - 29 * dayMs)), now))
        assertEquals(SyncDeviceState.STALE, SyncDeviceList.stateOf(info(modified = httpDate(now - 30 * dayMs)), now))
        assertEquals(SyncDeviceState.STALE, SyncDeviceList.stateOf(info(modified = httpDate(now - 45 * dayMs)), now))
    }

    @Test
    fun `本机永远是 SELF 且不可删`() {
        val self = info(id = "self-0000", modified = httpDate(now - 45 * dayMs), self = true)
        assertEquals(SyncDeviceState.SELF, SyncDeviceList.stateOf(self, now))
        assertFalse(SyncDeviceList.canDelete(self, now))
    }

    @Test
    fun `时间未知时不提供删除`() {
        val unknown = info(modified = null)
        assertEquals(SyncDeviceState.UNKNOWN_AGE, SyncDeviceList.stateOf(unknown, now))
        assertFalse(SyncDeviceList.canDelete(unknown, now))
        assertFalse(SyncDeviceList.canDelete(info(modified = "看不懂的格式"), now))
    }

    @Test
    fun `空目录也算一台设备，年龄照常判`() {
        // 目录在但没有 ops.jsonl：可能是 PUT 之前就中断了，删掉是安全的
        val empty = info(bytes = null, modified = httpDate(now - 45 * dayMs))
        assertEquals(SyncDeviceState.STALE, SyncDeviceList.stateOf(empty, now))
        assertTrue(SyncDeviceList.canDelete(empty, now))
    }

    @Test
    fun `只有超期的非本机设备可删`() {
        assertFalse(SyncDeviceList.canDelete(info(modified = httpDate(now)), now), "刚同步过")
        assertFalse(SyncDeviceList.canDelete(info(modified = httpDate(now - 29 * dayMs)), now), "没到阈值")
        assertTrue(SyncDeviceList.canDelete(info(modified = httpDate(now - 30 * dayMs)), now))
    }

    @Test
    fun `阈值可以调`() {
        val week = info(modified = httpDate(now - 7 * dayMs))
        assertFalse(SyncDeviceList.canDelete(week, now, staleDays = 30))
        assertTrue(SyncDeviceList.canDelete(week, now, staleDays = 7))
    }

    @Test
    fun `排序：本机最前，其余新的在前，时间未知最后`() {
        val self = info(id = "self", modified = httpDate(now - 45 * dayMs), self = true)
        val fresh = info(id = "fresh", modified = httpDate(now))
        val old = info(id = "old", modified = httpDate(now - 20 * dayMs))
        val unknown = info(id = "unknown", modified = null)
        val sorted = SyncDeviceList.sortForDisplay(listOf(unknown, old, fresh, self), now)
        assertEquals(listOf("self", "fresh", "old", "unknown"), sorted.map { it.deviceId })
    }

    @Test
    fun `路径拼接`() {
        assertEquals("ehviewer-pro/devices/devA/ops.jsonl", SyncDeviceList.opsPath("ehviewer-pro", "devA"))
        assertEquals("ehviewer-pro/devices/devA/ops.jsonl", SyncDeviceList.opsPath("/ehviewer-pro/", "devA"))
        assertEquals("ehviewer-pro/devices/devA", SyncDeviceList.dirPath("ehviewer-pro", "devA"))
    }
}
