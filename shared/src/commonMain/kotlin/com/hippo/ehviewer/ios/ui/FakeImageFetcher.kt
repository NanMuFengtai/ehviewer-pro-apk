package com.hippo.ehviewer.ios.ui

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import com.hippo.ehviewer.ios.download.IosFakeImage
import okio.Buffer
import okio.FileSystem

/**
 * Coil 的 `fake-image:` 取图器（picacg 假数据专用）。
 *
 * core 的 `PicacgFake` 会把封面和正文页的地址写成 `fake-image:<path>`，这不是能联网的
 * scheme。取数走 [FakeImageData]（由 [FakeImageMapper] 在 Mapper 阶段换好），
 * 这里负责把 [IosFakeImage] 的字节包成 Coil 的 `ImageSource`。
 */
class FakeImageFetcher(private val data: FakeImageData) : Fetcher {

    override suspend fun fetch(): FetchResult = SourceFetchResult(
        source = ImageSource(
            source = Buffer().write(IosFakeImage.png(data.url)),
            fileSystem = FileSystem.SYSTEM,
        ),
        mimeType = "image/png",
        dataSource = DataSource.MEMORY,
    )

    class Factory : Fetcher.Factory<FakeImageData> {
        override fun create(data: FakeImageData, options: Options, imageLoader: ImageLoader): Fetcher =
            FakeImageFetcher(data)
    }
}
