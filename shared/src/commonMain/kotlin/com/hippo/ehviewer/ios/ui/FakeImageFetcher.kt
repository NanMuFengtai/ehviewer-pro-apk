package com.hippo.ehviewer.ios.ui

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import com.ehviewer.core.source.picacg.PicacgFake
import com.hippo.ehviewer.ios.download.IosFakeImage
import okio.Buffer
import okio.FileSystem

/**
 * Coil 的 `fake-image:` 取图器（picacg 假数据专用）。
 *
 * core 的 `PicacgFake` 会把封面和正文页的地址写成 `fake-image:<path>`，这不是能联网的
 * scheme。不加这一层的话，假数据模式下卡片没封面、在线阅读器整页空白——看起来像坏了，
 * 其实只是图片地址没人接。它只在地址以 `fake-image:` 开头时命中，真实图片一律不碰。
 *
 * Coil 3 的 `ImageSource` 是 `coil3.decode` 里的**接口**，构造要用同名的顶层工厂函数
 * （`ImageSource(source = BufferedSource, fileSystem = FileSystem)`）；
 * `Fetcher.Factory` 是泛型接口，数据类型写 `String`。
 */
class FakeImageFetcher(private val url: String) : Fetcher {

    override suspend fun fetch(): FetchResult = SourceFetchResult(
        source = ImageSource(
            source = Buffer().write(IosFakeImage.png(url)),
            fileSystem = FileSystem.SYSTEM,
        ),
        mimeType = "image/png",
        dataSource = DataSource.MEMORY,
    )

    class Factory : Fetcher.Factory<String> {
        override fun create(data: String, options: Options, imageLoader: ImageLoader): Fetcher? =
            if (PicacgFake.isFakeImage(data)) FakeImageFetcher(data) else null
    }
}
