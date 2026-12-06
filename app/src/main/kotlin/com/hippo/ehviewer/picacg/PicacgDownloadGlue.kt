package com.hippo.ehviewer.picacg

import com.ehviewer.core.source.picacg.PicacgFake
import com.hippo.ehviewer.BuildConfig
import com.hippo.ehviewer.download.source.DownloadTransfer

/**
 * 内测假数据接下载链路的胶水（**只在 debug 包生效**）。
 *
 * 假数据的图片地址是 `fake-image:…`，OkHttp 打不开；落盘层留了
 * `DownloadTransfer.fakeImageProvider` 钩子，这里把假图片本地生成。
 * 这样「下载 → 目录 → 下载页 → 从下载页跳详情」整条链能离线验。
 *
 * 真正的取页器注册不在这里（release 也要注册），见 `EhApplication.onCreate`。
 */
object PicacgDownloadGlue {

    fun installFakeImages() {
        if (!BuildConfig.DEBUG) return
        DownloadTransfer.fakeImageProvider = { url ->
            if (PicacgFake.isFakeImage(url)) {
                PicacgFakeImages.pagePng(url.removePrefix(PicacgFake.IMAGE_SCHEME))
            } else {
                null
            }
        }
    }
}
