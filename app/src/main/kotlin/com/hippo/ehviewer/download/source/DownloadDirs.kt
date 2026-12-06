package com.hippo.ehviewer.download.source

import com.ehviewer.core.files.exists
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.download.downloadLocation
import java.util.concurrent.ConcurrentHashMap
import okio.Path

/**
 * （站点, gid）→ 下载目录。
 *
 * 目录名存在 `DOWNLOAD_DIRNAME`（M0 起就是 `(SITE, GID)` 主键），查一次缓存起来：
 * 阅读器要按页判断「这一页是不是已经下载过」，每翻一页查一次库没必要。
 *
 * 只在下载/阅读主路径上用；删除下载后缓存不会主动失效——但删除会把目录一起删掉，
 * 这里命中一个不存在的目录时文件自然找不到，会退回走网络，不会读到脏数据。
 */
object DownloadDirs {
    private val cache = ConcurrentHashMap<String, Path>()

    private fun key(site: String, gid: Long) = "$site:$gid"

    /** 查库拿目录（不保证存在），并写进缓存。 */
    suspend fun warm(site: String, gid: Long): Path? {
        cache[key(site, gid)]?.let { return it }
        val dirname = runCatching { EhDB.getDownloadDirname(site, gid) }.getOrNull() ?: return null
        val dir = downloadLocation / dirname
        cache[key(site, gid)] = dir
        return dir
    }

    /** 只读缓存：给不能挂起的地方（图片源构造）用，没预热过就返回 null。 */
    fun peek(site: String, gid: Long): Path? = cache[key(site, gid)]

    fun forget(site: String, gid: Long) {
        cache.remove(key(site, gid))
    }

    fun clear() = cache.clear()

    /** 缓存里那个目录下面这一页存在就返回它。 */
    fun localFile(site: String, gid: Long, name: String): Path? {
        val dir = peek(site, gid) ?: return null
        val file = dir / name
        return file.takeIf { it.exists() }
    }
}
