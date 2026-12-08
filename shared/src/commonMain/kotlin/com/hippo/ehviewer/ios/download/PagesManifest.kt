package com.hippo.ehviewer.ios.download

import com.ehviewer.core.download.DownloadManifest
import com.ehviewer.core.download.DownloadManifests
import com.ehviewer.core.download.DownloadPage
import com.ehviewer.core.download.ManifestPage
import com.ehviewer.core.download.extension
import okio.Path

/**
 * 下载目录里的页表清单 `pages.json`（schema **v1**）。
 *
 * 和 Android 现在是**同一份类型、同一份读写**（core 的 [DownloadManifests] / [DownloadManifest]）：
 * iOS 这边只留一层薄适配，把「按页序号对齐的字节数」和 `DownloadPage` 拼成 core 的类型。
 * 以前这里手写 JsonObject 读写，两边 schema 各维护一份，字段一漂就得改两处——现在不会了。
 *
 * 规则仍然一致：
 * - `version` 不认识就当没有清单（回网络）；
 * - `pages` 里每页的 `bytes` 是可选字段（v1），没有就跳过完整性校验；
 * - 文件名 `%08d.<ext>` 用 core 的 `manifestPageFileName`。
 */
object PagesManifest {
    const val FILE_NAME = DownloadManifests.FILE_NAME
    const val CURRENT_VERSION = DownloadManifests.CURRENT_VERSION

    /** 读出来的类型就是 core 的清单（字段语义两边一份）。 */
    fun read(dir: Path): DownloadManifest? = DownloadManifests.read(dir)

    /** 删掉清单（删话/清空下载时用）。 */
    fun delete(dir: Path) = DownloadManifests.delete(dir)

    /**
     * 写清单。
     *
     * @param pageBytes 每页在磁盘上的字节数（按页序号对齐，缺的传 null）。
     *        **断点续传**时也走这里：已经下完的页有大小、还没下的位 null，下次写会补齐。
     */
    fun write(
        dir: Path,
        site: String,
        galleryId: String,
        title: String,
        pages: List<DownloadPage>,
        savedAt: Long,
        chapterId: String? = null,
        pageBytes: List<Long?> = emptyList(),
    ) {
        DownloadManifests.write(
            dir = dir,
            manifest = DownloadManifest(
                version = CURRENT_VERSION,
                site = site,
                galleryId = galleryId,
                title = title,
                chapterId = chapterId,
                pages = pages.mapIndexed { index, page ->
                    ManifestPage(
                        url = page.url,
                        headers = page.headers,
                        ext = page.extension(),
                        bytes = pageBytes.getOrNull(index)?.takeIf { it > 0 },
                    )
                },
                savedAt = savedAt,
            ),
        )
    }
}
