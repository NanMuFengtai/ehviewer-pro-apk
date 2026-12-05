package com.hippo.ehviewer.ios.source

/**
 * 封面磁盘缓存（iOS 侧）。
 *
 * 语义和 Android 的 `HitomiImages.cover` 对齐：
 * - 目录在 NSCachesDirectory 下（系统可清理），文件名用图片 URL 最后一段（`{hash}.webp`）；
 * - 24 小时有效，0 字节视为无效；
 * - 先写 `.part` 再改名，避免读到半截文件；
 * - 写盘失败不影响显示，直接回退到内存里的字节。
 *
 * 只缓存封面/缩略图，正文页不缓存（正文由阅读器自己管，和 Android 一致）。
 */
expect object CoverCache {
    /**
     * 取封面字节：磁盘命中直接读，未命中按 [url] + [headers] 下载并落盘。
     * 失败时抛异常，调用方回退到网络加载。
     */
    suspend fun load(url: String, headers: Map<String, String>): ByteArray
}
