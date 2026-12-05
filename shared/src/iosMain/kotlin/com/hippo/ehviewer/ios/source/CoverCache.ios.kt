@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hippo.ehviewer.ios.source

import com.ehviewer.core.source.SourceImage
import com.hippo.ehviewer.ios.net.DiagLog
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fwrite
import platform.posix.mkdir
import platform.posix.remove
import platform.posix.rename
import platform.posix.stat
import platform.posix.time

/**
 * 封面磁盘缓存的 iOS 实现。
 *
 * 目录：`<NSCachesDirectory>/hitomi/covers/<图片 URL 末段>`，
 * 有效期 24h，0 字节无效，写盘先 `.part` 再 rename。
 * 下载走 [IosSources.http]（同一套 UA/Referer，hitomi 的缩略图不带 Referer 会 404）。
 */
actual object CoverCache {
    private const val COVER_TTL_MS = 24L * 60 * 60 * 1000

    private val dir: String by lazy {
        val base = NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true)
            .firstOrNull() as? String ?: ""
        "$base/hitomi/covers"
    }

    actual suspend fun load(url: String, headers: Map<String, String>): ByteArray {
        val path = "$dir/${fileName(url)}"
        readFresh(path)?.let {
            DiagLog.append("[cache] HIT ${it.size}B $url")
            return it
        }
        val image = SourceImage(urls = listOf(url), headers = headers)
        val bytes = download(image)
        write(path, bytes)
        DiagLog.append("[cache] MISS->net ${bytes.size}B $url")
        return bytes
    }

    /** URL 最后一段就是 `{hash}.webp`，天然唯一；结构不对就用 hashCode 兜底。 */
    private fun fileName(url: String): String {
        val name = url.substringAfterLast('/').substringBefore('?')
        val safe = name.isNotEmpty() && name.length <= 128 &&
            name.none { it == '/' || it == '\\' || it == ':' }
        return if (safe) name else "cover-" + url.hashCode().toUInt().toString(16)
    }

    /** 命中且未过期返回字节，否则 null。 */
    private fun readFresh(path: String): ByteArray? = memScoped {
        val st = alloc<stat>()
        if (stat(path, st.ptr) != 0) return@memScoped null
        if (st.st_size <= 0L) return@memScoped null
        // Darwin 的 stat 用 st_mtimespec（timespec），不是 Linux 的 st_mtime
        val ageMs = (time(null) - st.st_mtimespec.tv_sec) * 1000L
        if (ageMs > COVER_TTL_MS) return@memScoped null
        runCatching { readBytes(path) }.getOrNull()
    }

    private fun readBytes(path: String): ByteArray? {
        val file = fopen(path, "rb") ?: return null
        try {
            val buffer = ByteArray(1 shl 16)
            val chunks = ArrayList<ByteArray>()
            var total = 0
            while (true) {
                val read = buffer.usePinned { pinned ->
                    fread(pinned.addressOf(0), 1uL, buffer.size.convert(), file).toInt()
                }
                if (read <= 0) break
                val chunk = buffer.copyOf(read)
                chunks += chunk
                total += read
            }
            if (total == 0) return null
            val bytes = ByteArray(total)
            var offset = 0
            chunks.forEach { chunk ->
                chunk.copyInto(bytes, offset)
                offset += chunk.size
            }
            return bytes
        } finally {
            fclose(file)
        }
    }

    private fun write(path: String, bytes: ByteArray) {
        if (bytes.isEmpty()) return
        runCatching {
            makeDirs(dir)
            val part = "$path.part"
            val file = fopen(part, "wb") ?: return@runCatching
            try {
                bytes.usePinned { pinned ->
                    fwrite(pinned.addressOf(0), 1uL, bytes.size.convert(), file)
                }
            } finally {
                fclose(file)
            }
            // 目标已存在时直接 rename 在部分文件系统上不覆盖，先删
            remove(path)
            if (rename(part, path) != 0) remove(part)
        }.onFailure { DiagLog.append("[cache] write failed: ${it.message} $path") }
    }

    private fun makeDirs(path: String) {
        // 逐级建目录，避免依赖 NSFileManager 的 API 差异
        var current = ""
        path.split('/').forEachIndexed { index, segment ->
            current = if (index == 0) segment else "$current/$segment"
            if (current.isNotEmpty()) mkdir(current, 0x1FFu)
        }
    }

    private suspend fun download(image: SourceImage): ByteArray {
        var last: Throwable? = null
        for (url in image.urls) {
            try {
                val response = IosSources.http.get(url, image.headers)
                if (response.status in 200..299 && response.body.isNotEmpty()) return response.body
                last = IllegalStateException("HTTP ${response.status} $url")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                last = t
            }
        }
        throw last ?: IllegalStateException("封面地址为空")
    }
}
