package com.hippo.ehviewer.picacg

import com.ehviewer.core.source.picacg.PicacgFake
import com.hippo.ehviewer.BuildConfig
import com.hippo.ehviewer.download.source.DownloadHttpException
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
            when {
                PicacgFake.isFakeImage(url) -> {
                    PicacgFakeImages.pagePng(url.removePrefix(PicacgFake.IMAGE_SCHEME))
                }
                // 「模拟直链过期」：假图床按 token 给 200/401。
                // 401 要让下载链路真的抛出去，才会走「刷新这一话直链 → 重试一次」
                PicacgFake.usesFakeImageHost(url) -> {
                    val status = PicacgFake.imageStatus(url)
                    if (status != 200) throw DownloadHttpException(status, url)
                    PicacgFakeImages.pagePng(PicacgImages.fakePathOf(url))
                }
                else -> null
            }
        }
    }
}
