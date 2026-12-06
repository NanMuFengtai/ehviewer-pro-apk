package com.ehviewer.core.source.picacg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 签名用**独立实现算出来的黄金向量**（Python hmac）钉住，防止以后重构改坏：
 * 签名错时服务端不报错，只回一个 200 的空 success，真跑到线上才发现等于「全站没结果」。
 */
class PicacgSignerTest {

    private val nonce = "0123456789abcdef0123456789abcdef"
    private val time = "1700000000"

    @Test
    fun signatureMatchesGoldenVector() {
        assertEquals(
            "e645333a5d09910d80c28d4232b99eca2154a065fc56542ebaf2a4602c028638",
            PicacgSigner.signature("comics?page=1&s=dd", time, nonce, "GET"),
        )
        assertEquals(
            "3e6b93f8837b7e878cd64e70af6be1e61fef03bc5dd56df3ac8364c7b39bc770",
            PicacgSigner.signature("auth/sign-in", "1700000123", "fedcba9876543210fedcba9876543210", "POST"),
        )
    }

    // 整串签名前会 lowercase，所以 path 大小写不影响结果
    @Test
    fun signatureIsCaseInsensitiveForPath() {
        assertEquals(
            PicacgSigner.signature("comics/advanced-search?page=2", time, nonce, "POST"),
            PicacgSigner.signature("Comics/Advanced-Search?page=2", time, nonce, "post"),
        )
        assertEquals(
            "bc18acd2fabded8c4448462136bb3fe01d55997fd4a1294564e50c143fbc9239",
            PicacgSigner.signature("Comics/Advanced-Search?page=2", time, nonce, "POST"),
        )
    }

    // query 是签名的一部分：换页码签名就变
    @Test
    fun queryIsPartOfSignature() {
        val p1 = PicacgSigner.signature("comics?page=1&s=dd", time, nonce, "GET")
        val p2 = PicacgSigner.signature("comics?page=2&s=dd", time, nonce, "GET")
        assertTrue(p1 != p2)
    }

    @Test
    fun nonceIs32HexChars() {
        repeat(20) {
            val value = PicacgSigner.nonce()
            assertEquals(32, value.length)
            assertTrue(value.all { it in "0123456789abcdef" })
        }
        assertTrue(PicacgSigner.nonce() != PicacgSigner.nonce())
    }

    @Test
    fun headersCarryEverythingTheServerChecks() {
        val headers = PicacgSigner.headers("comics?page=1&s=dd", "GET", token = "jwt-token", time = time, nonce = nonce)
        assertEquals(PicacgEndpoints.API_KEY, headers["api-key"])
        assertEquals(time, headers["time"])
        assertEquals(nonce, headers["nonce"])
        assertEquals("jwt-token", headers["authorization"])
        assertEquals("3", headers["app-channel"])
        assertEquals("original", headers["image-quality"])
        assertEquals(PicacgSigner.signature("comics?page=1&s=dd", time, nonce, "GET"), headers["signature"])
        assertEquals(64, headers["signature"]!!.length)
    }

    // 未登录时不带 authorization（只有 sign-in 能这么发）
    @Test
    fun noAuthorizationWhenSignedOut() {
        val headers = PicacgSigner.headers("auth/sign-in", "POST", token = "", time = time, nonce = nonce)
        assertFalse(headers.containsKey("authorization"))
    }

    // 实测 ±180s 可用、±300s 报 1029
    @Test
    fun detectsClockSkew() {
        assertTrue(PicacgSigner.isTimeSynced(1_700_000_000, 1_700_000_180))
        assertTrue(PicacgSigner.isTimeSynced(1_700_000_000, 1_700_000_000))
        assertFalse(PicacgSigner.isTimeSynced(1_700_000_000, 1_700_000_300))
        assertFalse(PicacgSigner.isTimeSynced(1_700_000_000, 1_699_999_700))
        assertEquals(120L, PicacgSigner.skewSeconds(1_700_000_000, 1_700_000_120))
    }

    @Test
    fun pathOfStripsBaseAndQueryStays() {
        assertEquals(
            "comics?page=3&s=dd",
            PicacgEndpoints.pathOf("https://picaapi.picacomic.com/comics?page=3&s=dd"),
        )
        assertEquals("auth/sign-in", PicacgEndpoints.pathOf("https://picaapi.picacomic.com/auth/sign-in"))
    }

    // 分类名是中文，必须百分号编码
    @Test
    fun percentEncodesChineseCategory() {
        assertEquals("%E5%A5%B3%E8%A3%9D", PicacgEndpoints.percentEncode("女裝"))
        assertEquals("abc-_.~", PicacgEndpoints.percentEncode("abc-_.~"))
        assertEquals(
            "comics?page=1&c=%E5%A5%B3%E8%A3%9D&s=dd",
            PicacgEndpoints.comics(page = 1, sort = "dd", category = "女裝"),
        )
    }
}
