package com.hippo.ehviewer.download.source

import com.ehviewer.core.database.model.DownloadInfo

/**
 * 批量下载的「站点 + 数字 id」句柄。
 *
 * 下载服务要跨进程传参，只能传字符串数组，不能传 `DownloadInfo` 对象。
 * 这一对编解码就是**站点信息的载体**——原来的 `LongArray` 把站点丢了，
 * `startRangeDownload(gidList)` 只能当 E 站用，多站点的 gid 拿去 E 站查是 null，
 * 被 `mapNotNull` 滤成空表：点「开始」什么都不发生，只在 logcat 留一句
 * `Background started FGS: act=start_range`。
 *
 * 形如 `picacg:26843545600`；站点键本身不含冒号，解析用 [lastIndexOf] 更稳。
 */
fun rangeKeyOf(site: String, gid: Long): String = "$site:$gid"

fun rangeKeysOf(infos: List<DownloadInfo>): List<String> = infos.distinctBy { it.site to it.gid }.map { rangeKeyOf(it.site, it.gid) }

fun parseRangeKey(key: String): Pair<String, Long>? {
    val split = key.lastIndexOf(':')
    if (split <= 0 || split == key.lastIndex) return null
    val gid = key.substring(split + 1).toLongOrNull() ?: return null
    val site = key.substring(0, split)
    if (site.isBlank()) return null
    return site to gid
}

/** 解析一整批；坏键直接跳过（不因为一条脏数据让整批不开始）。 */
fun parseRangeKeys(keys: Collection<String>): List<Pair<String, Long>> = keys.mapNotNull(::parseRangeKey)
