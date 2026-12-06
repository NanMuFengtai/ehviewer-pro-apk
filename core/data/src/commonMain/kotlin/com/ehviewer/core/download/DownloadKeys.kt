package com.ehviewer.core.download

import com.ehviewer.core.model.GalleryInfo

/**
 * 下载索引的 key。
 *
 * `DOWNLOADS`/`DOWNLOAD_DIRNAME`/`DOWNLOAD_ARTISTS` 在 M0 就改成了 `(SITE, GID)` 复合主键，
 * 但内存里的下载索引一直只按 gid 存。两个站点出现同一个 gid 时，后落库的那条会把
 * 前一条从索引里顶掉：下载页少一本、状态读错、导出可能导错文件。
 *
 * 抽成独立的纯函数是为了能在普通单测里锁住「两站同 gid 得到不同 key」这个性质，
 * 不用起 Room 或设备。
 */
object DownloadKeys {
    /** 站点之间用冒号隔开：站点名不含冒号，gid 是数字，拼出来不会歧义。 */
    fun of(site: String, gid: Long): String = "$site:$gid"

    fun of(info: GalleryInfo): String = of(info.site, info.gid)

    /** 解析回 (site, gid)；格式不对返回 null（只用于调试/迁移，不要拿它当主路径）。 */
    fun parse(key: String): Pair<String, Long>? {
        val idx = key.indexOf(':')
        if (idx <= 0 || idx == key.length - 1) return null
        val gid = key.substring(idx + 1).toLongOrNull() ?: return null
        return key.substring(0, idx) to gid
    }
}
