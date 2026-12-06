package com.ehviewer.core.source.picacg

import com.ehviewer.core.source.SourceException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 错误码映射。样本都是实测响应（docs/PICACG.md §8），不联网。
 */
class PicacgErrorsTest {

    private fun check(status: Int, body: String) = assertFailsWith<SourceException> { PicacgErrors.check(status, body, "https://picaapi.picacomic.com/comics") }

    @Test
    fun unauthorizedBecomesUnauthorized() {
        val e = check(401, """{"code":401,"error":"1005","message":"unauthorized"}""")
        assertTrue(e is SourceException.Unauthorized)
        assertTrue(e.message!!.contains("登录"))
    }

    @Test
    fun badCredentialsIsUnauthorizedNotHttp() {
        val e = check(400, """{"code":400,"error":"1004","message":"invalid email or password"}""")
        assertTrue(e is SourceException.Unauthorized)
        assertTrue(e.message!!.contains("账号或密码"))
    }

    @Test
    fun timeNotSyncMentions1029AndFix() {
        val e = check(400, """{"code":400,"error":"1029","message":"time is not sync"}""")
        assertTrue(e is SourceException.Http)
        assertEquals(400, (e as SourceException.Http).status)
        assertTrue(e.message!!.contains("1029"))
        assertTrue(e.message!!.contains("校准"))
    }

    @Test
    fun rateLimitedIsItsOwnType() {
        assertTrue(check(429, """{"code":429,"message":"too many"}""") is SourceException.RateLimited)
    }

    @Test
    fun serverErrorFallsBackToHttpWithStatus() {
        val e = check(502, "<html>bad gateway</html>")
        assertTrue(e is SourceException.Http)
        assertEquals(502, (e as SourceException.Http).status)
    }

    @Test
    fun okStatusDoesNotThrow() {
        PicacgErrors.check(200, """{"code":200,"message":"success","data":{}}""", "https://x")
    }

    // 签名错时服务端不报错：200 + 没有 data。必须当错误，不能当空列表
    @Test
    fun missingDataIsParseErrorNotEmptyResult() {
        val e = assertFailsWith<SourceException.Parse> { throw PicacgErrors.missingData("https://x/comics") }
        assertTrue(e.message!!.contains("签名"))
    }

    @Test
    fun envelopeCodeIsMappedToo() {
        assertTrue(PicacgErrors.envelopeError(1005, "unauthorized", "https://x") is SourceException.Unauthorized)
        val skew = PicacgErrors.envelopeError(1029, "time is not sync", "https://x")
        assertTrue(skew is SourceException.Http && skew.message!!.contains("1029"))
    }
}
