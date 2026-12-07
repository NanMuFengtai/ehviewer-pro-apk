package com.hippo.ehviewer.ios.download

/**
 * picacg 假数据的图片字节（iOS 侧）。
 *
 * core 的 `PicacgFake` 只给 JSON 和 `fake-image:` 地址约定，图片字节按设计留给各端生成：
 * Android 用 `PicacgFakeImages`（`android.graphics`）现画，iOS 这里内嵌一张 96×96 的 PNG
 * （362 字节），所有假页共用。
 *
 * 为什么不用 `kotlin.io.encoding.Base64`：那套 API 在不同 Kotlin 版本上 opt-in 状态不稳，
 * 这里直接存十六进制字符串、自己解，commonMain 里零依赖、JVM/Native 都一样。
 * 为什么不做「按页画页码」：那要 UIKit 渲染 + PNG 编码，收益只是截图里能看到页码，
 * 而页码阅读器底栏本来就有。冒烟要证明的是「页表→下载→能显示」，同一张图足够。
 */
object IosFakeImage {

    /** 96×96 纯色 + 对角亮带，一眼能看出是图不是空白。 */
    // 字符串拼接不是编译期常量，不能用 const val（Kotlin 会报 initializer 不是常量）
    private val PNG_HEX: String =
            "89504e470d0a1a0a0000000d49484452000000600000006008020000006d" +
            "fae06f000001314944415478daeddbc10dc2301444c1ed8892b85312274a" +
            "a2243a584bc4899278a414b09a13c8ffe5f9fe0ebfc7eb73d877b63da1d3" +
            "f7844edf133a7d4fe8f43da1d3f7844edf133a7d4fe8f43da1d3f7844e5f" +
            "123a03203a6701bae8bfe2d0e97b42a7ef099dbe2774fa9ed0e97b42a7ef" +
            "099dbe2774fa9ed019bc6ad03908e8aeef6ba1b33bd0bddf66436747a015" +
            "def5436717a0756e42426732d06af744a1330d68cd5bb4d09900b4f21d63" +
            "e86c0272031b3a7f02d16940741a109d0644a701d16940741a109d064467" +
            "530ea517a3a317d38be9c5f4627a31bd985e4c2f46472fa617d38be9c5f4" +
            "627a31bd985e8c8e5e4c2fa617d38be9c5f4627a31bd985e8c8e5e4c2fa6" +
            "17d38be9c5f4627a31bd181dbd985e4c2fa617d38be9c5f4627a313a7a31" +
            "bd985e4c2fa617bbc22f8c1f23e816e0b9f186e80000000049454e44ae42" +
            "6082"

    private val bytes: ByteArray by lazy { decodeHex(PNG_HEX) }

    /** 假页/假封面的字节。参数只用于日志/调试，内容不随它变。 */
    @Suppress("UNUSED_PARAMETER")
    fun png(path: String): ByteArray = bytes

    private fun decodeHex(text: String): ByteArray {
        val out = ByteArray(text.length / 2)
        for (i in out.indices) {
            // digitToIntOrNull 是 common 的稳定 API；Character.digit 是 JVM 的，K/N 上不存在
            val hi = text[i * 2].digitToIntOrNull(16)
            val lo = text[i * 2 + 1].digitToIntOrNull(16)
            require(hi != null && lo != null) { "PNG_HEX 里有非十六进制字符：index ${i * 2}" }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}
