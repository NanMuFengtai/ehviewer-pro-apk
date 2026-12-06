package com.hippo.ehviewer.ios.store

import com.hippo.ehviewer.ios.net.AppJson
import com.hippo.ehviewer.ios.source.Site
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlin.time.Clock

/**
 * iOS 的本地收藏。
 *
 * 和 Android 的 `LOCAL_FAVORITES` 表是同一个概念（站点 + gid 一条，独立于网络收藏夹的那种），
 * 但 iOS 不碰 Room，先落在 [Prefs]：
 *
 * - 每一条的**存在与否由 item key 决定**：`local_fav.<SITE>.<gid>`，值是这个条目的 JSON
 *   （标题、封面、token、时间）——这样「是否已收藏」一次 get 就知道，不用扫全表。
 * - 另外维护一个索引 `local_fav.index` = `["HITOMI|4380650", ...]`，只为了能列出收藏页
 *   （Prefs 没有枚举 key 的能力）。索引是**缓存**：读的时候发现 item key 没了就顺手剔掉，
 *   所以索引丢了/脏了也不会出现幽灵条目。
 *
 * **和 Android 不互通**：Android 的存在 Room 里、会跟着 WebDAV 同步；iOS 这份只是本机。
 * 等 core 数据层跨端（或下载功能需要共用落盘索引）时再统一。
 */
object LocalFavoritesStore {
    private const val INDEX = "local_fav.index"

    @Serializable
    data class Entry(
        val site: String,
        val id: Long,
        val token: String = "",
        val title: String = "",
        val thumb: String = "",
        /** 拉封面必须带的头：hitomi 的缩略图不带 `Referer: https://hitomi.la/` 会 404。 */
        val headers: Map<String, String> = emptyMap(),
        val time: Long = 0,
    )

    private fun itemKey(site: Site, id: Long): String = "local_fav.${site.name}.$id"

    private fun splitKey(raw: String): Pair<String, Long>? {
        val site = raw.substringBefore('|', "")
        val id = raw.substringAfter('|', "").toLongOrNull()
        return if (site.isNotBlank() && id != null) site to id else null
    }

    /** 索引里的条目（可能已经失效，[all] 会自愈）。 */
    private fun index(): List<Pair<String, Long>> {
        val raw = Prefs.getString(INDEX) ?: return emptyList()
        return runCatching { AppJson.decodeFromString<List<String>>(raw) }
            .getOrDefault(emptyList())
            .mapNotNull(::splitKey)
    }

    private fun writeIndex(keys: List<Pair<String, Long>>) {
        runCatching {
            Prefs.putString(INDEX, AppJson.encodeToString(keys.map { "${it.first}|${it.second}" }))
        }
    }

    fun isFavorite(site: Site, id: Long): Boolean = Prefs.getString(itemKey(site, id)) != null

    /** 加本地收藏。重复加就用新的标题/封面覆盖（详情重进时信息更全）。 */
    fun add(
        site: Site,
        id: Long,
        token: String = "",
        title: String = "",
        thumb: String = "",
        headers: Map<String, String> = emptyMap(),
    ) {
        val entry = Entry(
            site = site.name,
            id = id,
            token = token,
            title = title,
            thumb = thumb,
            headers = headers,
            time = Clock.System.now().epochSeconds,
        )
        runCatching { Prefs.putString(itemKey(site, id), AppJson.encodeToString(entry)) }
        val keys = index().toMutableList()
        if (keys.none { it.first == site.name && it.second == id }) {
            keys.add(0, site.name to id)
            writeIndex(keys)
        }
    }

    fun remove(site: Site, id: Long) {
        Prefs.remove(itemKey(site, id))
        writeIndex(index().filterNot { it.first == site.name && it.second == id })
    }

    /** 切换本地收藏，返回切换后的状态（true = 已收藏）。 */
    fun toggle(
        site: Site,
        id: Long,
        token: String = "",
        title: String = "",
        thumb: String = "",
        headers: Map<String, String> = emptyMap(),
    ): Boolean {
        return if (isFavorite(site, id)) {
            remove(site, id)
            false
        } else {
            add(site, id, token, title, thumb, headers)
            true
        }
    }

    /**
     * 列出本地收藏（新的在前）。[site] 为 null 时列全部。
     * 顺手把索引里已经失效的 key 剔掉，不写回也无所谓，下次读还会剔。
     */
    fun all(site: Site? = null): List<Entry> {
        val keys = index()
        val alive = ArrayList<Entry>(keys.size)
        val kept = ArrayList<Pair<String, Long>>(keys.size)
        for ((siteName, id) in keys) {
            val target = runCatching { Site.valueOf(siteName) }.getOrNull() ?: continue
            val raw = Prefs.getString(itemKey(target, id)) ?: continue
            val entry = runCatching { AppJson.decodeFromString<Entry>(raw) }.getOrNull() ?: continue
            kept.add(siteName to id)
            if (site == null || target == site) alive.add(entry)
        }
        if (kept.size != keys.size) writeIndex(kept)
        return alive.sortedByDescending { it.time }
    }

    fun count(site: Site? = null): Int = all(site).size

    fun clear(site: Site? = null) {
        if (site == null) {
            for (e in all()) Prefs.remove(itemKey(Site.valueOf(e.site), e.id))
            writeIndex(emptyList())
        } else {
            all(site).forEach { Prefs.remove(itemKey(site, it.id)) }
            writeIndex(index().filterNot { it.first == site.name })
        }
    }
}
