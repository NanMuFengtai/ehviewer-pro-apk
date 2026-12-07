package com.hippo.ehviewer.ios.ui

import coil3.map.Mapper
import coil3.request.Options
import com.ehviewer.core.source.picacg.PicacgFake

/**
 * 假图地址的专用数据类型。
 *
 * 为什么要过一道 Mapper：`coil-network-ktor3` 注册了 `String → Url` 的 Mapper，
 * 会在 Fetcher 之前把 String 变成 URL 类型；`fake-image:/…` 被 Ktor 当成**合法 scheme**
 * 解析掉，于是我们的 `Fetcher<String>` 根本轮不到，Coil 直接交给 NSURLSession，
 * 报 `NSURLError -1002 不支持的URL`（第一轮实拍封面全空就是这个原因）。
 *
 * 这个 Mapper 先注册、只看 `fake-image:` 前缀，命中就换成 [FakeImageData]，
 * 后面的 String Mapper 就不再匹配它。
 */
data class FakeImageData(val url: String)

class FakeImageMapper : Mapper<String, FakeImageData> {
    override fun map(data: String, options: Options): FakeImageData? =
        if (PicacgFake.isFakeImage(data)) FakeImageData(data) else null
}
