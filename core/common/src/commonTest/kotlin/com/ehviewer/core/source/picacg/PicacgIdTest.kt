package com.ehviewer.core.source.picacg

import com.ehviewer.core.source.SourceException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * picacg 的 id 与数据库主键（Long）之间的换算。
 *
 * 规则：24 位十六进制取**前 15 位**（60 bit）当 `GID`，完整 id 存 `GID_TEXT`。
 * 这里钉住四件事：大小写、精度（只取前 15 位）、非法串要报错、以及「碰撞只可能发生在
 * 前 15 位相同」这个事实（写在这里是为了让人一眼看到 2^-60 从哪来）。
 */
class PicacgIdTest {

    private val sample = "5f7a1b2c3d4e5f6a7b8c9d0e"

    @Test
    fun toLongGidUsesFirstFifteenHexDigits() {
        val gid = PicacgId.toLongGid(sample)
        // 0x5f7a1b2c3d4e5f6 = 429990078598931958（15 位十六进制 = 60 bit）
        assertEquals("5f7a1b2c3d4e5f6", gid.toString(16))
        assertEquals(429990078598931958L, gid)
        assertTrue(gid > 0, "60 bit 必须落在正数区间，主键出现负数说明取多了")
    }

    @Test
    fun caseDoesNotMatter() {
        assertEquals(PicacgId.toLongGid(sample), PicacgId.toLongGid(sample.uppercase()))
        assertEquals(PicacgId.toLongGid(sample), PicacgId.toLongGid("  ${sample.uppercase()}  "), "前后空白应被忽略")
    }

    @Test
    fun onlyFirstFifteenDigitsAffectGid() {
        // 后 9 位不同、前 15 位相同 → 同一个 GID，靠 GID_TEXT 区分（2^-60 的碰撞面）
        val a = "0123456789abcde" + "000000001"
        val b = "0123456789abcde" + "ffffffff9"
        assertEquals(a.length, 24)
        assertEquals(b.length, 24)
        assertEquals(PicacgId.toLongGid(a), PicacgId.toLongGid(b))

        // 第 15 位（下标 14）一改，GID 就不同
        val c = "0123456789abcdf" + "000000001"
        assertTrue(PicacgId.toLongGid(c) != PicacgId.toLongGid(a))
    }

    @Test
    fun allZeroIdIsZeroButValid() {
        val zero = "000000000000000000000000"
        assertTrue(PicacgId.isValid(zero))
        assertEquals(0L, PicacgId.toLongGid(zero))
    }

    @Test
    fun invalidIdsThrowParse() {
        // 长度不对
        assertFailsWith<SourceException.Parse> { PicacgId.toLongGid("5f7a1b2c") }
        assertFailsWith<SourceException.Parse> { PicacgId.toLongGid("5f7a1b2c3d4e5f6a7b8c9d0e00") }
        // 非十六进制（内测假数据的 fake-1-0 也是这种：真跑下载前必须换成真 id）
        assertFailsWith<SourceException.Parse> { PicacgId.toLongGid("fake-1-0") }
        assertFailsWith<SourceException.Parse> { PicacgId.toLongGid("zzzzzzzzzzzzzzzzzzzzzzzz") }
        // 空串
        assertFailsWith<SourceException.Parse> { PicacgId.toLongGid("") }
    }

    @Test
    fun isValidMatchesToLongGid() {
        assertTrue(PicacgId.isValid(sample))
        assertTrue(PicacgId.isValid(sample.uppercase()))
        assertFalse(PicacgId.isValid("fake-1-0"))
        assertFalse(PicacgId.isValid("5f7a1b2c"))
        assertFalse(PicacgId.isValid(""))
    }

    @Test
    fun prefixRoundTripsBackToFifteenDigits() {
        val gid = PicacgId.toLongGid(sample)
        assertEquals("5f7a1b2c3d4e5f6", PicacgId.prefixOf(gid))
        // 前导 0 也要补齐 15 位，否则拼回去不是同一本书
        assertEquals("00000000000000a", PicacgId.prefixOf(PicacgId.toLongGid("00000000000000a00000000b")))
    }
}
