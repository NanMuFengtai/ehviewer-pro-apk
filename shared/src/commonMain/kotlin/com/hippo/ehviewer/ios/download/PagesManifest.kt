package com.hippo.ehviewer.ios.download

import com.ehviewer.core.download.DEFAULT_DOWNLOAD_EXT
import com.ehviewer.core.download.PageIntegrity
import com.ehviewer.core.download.extension
import com.ehviewer.core.download.PageIntegrity
import com.ehviewer.core.download.extensionFromUrl
import com.hippo.ehviewer.ios.net.AppJson
import com.hippo.ehviewer.ios.net.IosLog
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

/**
 * 下载目录里的页表清单 `pages.json`（schema **v1**，和 Android 同一份）。
 *
 * 为什么需要它：进阅读器要先知道「第 1..N 页分别是什么」，这一步原来是联网的，下载完一离线就
 * 打不开。清单和页文件放在同一个目录里，阅读器优先读它；URL 可能过期，但本地文件都在，
 * 只有缺页时才回网络。
 *
 * 为什么不用 `@Serializable` 数据类：Android 的 `DownloadManifest` 还在 `app/` 里（没挪进 core），
 * 这边如果也定一个同名字段的数据类，就等于复制了一份类型。这里只用 `JsonObject` 按**字段名**
 * 读写文档化的 schema，等 Android 那份挪进 core 之后，这个文件整体换成 import 即可，字段语义不会漂。
 *
 * 格式（`docs/MULTI-SOURCE-DOWNLOAD.md` §4.1）：
 * ```json
 * {"version":1,"site":"hitomi","galleryId":"4383139","title":"ISH BARBARIA",
 *  "pages":[{"url":"https://…","headers":{"referer":"https://hitomi.la/"},"ext":"webp"}],
 *  "savedAt":1796551202000}
 * ```
 * 规则：`version` 不认识就当没有清单（回网络）；写的时候必须带默认值（`version`/`savedAt`
 * 有默认值，序列化开 `encodeDefaults` 才写得出来——Android 侧就在这儿踩过一次）。
 */
object PagesManifest {
    const val FILE_NAME = "pages.json"
    const val CURRENT_VERSION = 1

    /** 读出来的视图（不是 Android 那个实体，只是这份 JSON 的形状）。 */
    data class Manifest(
        val site: String,
        val galleryId: String,
        val title: String,
        /** 多话源的章节 id（Android 的 `DownloadManifest.chapterId`，可选）；单话源为 null。 */
        val chapterId: String? = null,
        val pages: List<ManifestPage>,
        val savedAt: Long,
    )

    /**
     * 一页。[bytes] 是**下载完成时**记下的字节数（schema v1 的可选字段，和 Android 同名字段）。
     *
     * 老清单没有这个字段 → 读取时跳过完整性校验，行为不变；
     * 有的话就由 [PageIntegrity] 判「少了 10% 以上 = 截断」。
     */
    data class ManifestPage(
        val url: String,
        val headers: Map<String, String>,
        val ext: String,
        val bytes: Long? = null,
    )

    fun write(
        dir: Path,
        site: String,
        galleryId: String,
        title: String,
        pages: List<com.ehviewer.core.download.DownloadPage>,
        savedAt: Long,
        chapterId: String? = null,
        /** 每页在磁盘上的字节数（按页序号对齐）；缺的传 null 就不写这个字段。 */
        pageBytes: List<Long?> = emptyList(),
    ) {
        runCatching {
            val root = buildJsonObject {
                put("version", CURRENT_VERSION)
                put("site", site)
                put("galleryId", galleryId)
                put("title", title)
                if (chapterId != null) put("chapterId", chapterId)
                putJsonArray("pages") {
                    for ((index, page) in pages.withIndex()) {
                        add(
                            buildJsonObject {
                                put("url", page.url)
                                putJsonObject("headers") {
                                    for ((name, value) in page.headers) put(name, value)
                                }
                                // 扩展名规则用 core 的：别在 iOS 再写一套（会漂）
                                put("ext", page.extension())
                                // 可选字段：下载完才知道，老清单没有它
                                pageBytes.getOrNull(index)?.takeIf { it > 0 }?.let { put("bytes", it) }
                            },
                        )
                    }
                }
                put("savedAt", savedAt)
            }
            val text = AppJson.encodeToString(JsonObject.serializer(), root)
            writeText(dir, text)
            IosLog.append("[download] manifest ${pages.size} pages -> ${dir.name}/$FILE_NAME")
        }.onFailure { IosLog.append("[download] manifest write failed: ${it.message}") }
    }

    fun read(dir: Path): Manifest? = runCatching {
        val file = dir / FILE_NAME
        val fs = FileSystem.SYSTEM
        if (!fs.exists(file)) return null
        val text = fs.read(file) { readUtf8() }
        val root = AppJson.parseToJsonElement(text).jsonObject
        val version = root["version"]?.jsonPrimitive?.content?.toIntOrNull() ?: return null
        // 不认识的版本当没有清单：宁可回网络，也不要用旧字段解释新文件
        if (version != CURRENT_VERSION) return null
        val pages = (root["pages"] as? JsonArray).orEmpty().mapNotNull { element ->
            val page = element as? JsonObject ?: return@mapNotNull null
            val url = page["url"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val headers = (page["headers"] as? JsonObject).orEmpty().mapValues { (_, value) ->
                (value as? JsonPrimitive)?.content.orEmpty()
            }
            val ext = page["ext"]?.jsonPrimitive?.content ?: extensionFromUrl(url) ?: DEFAULT_DOWNLOAD_EXT
            val bytes = page["bytes"]?.jsonPrimitive?.content?.toLongOrNull()?.takeIf { it > 0 }
            ManifestPage(url = url, headers = headers, ext = ext, bytes = bytes)
        }
        Manifest(
            site = root["site"]?.jsonPrimitive?.content.orEmpty(),
            galleryId = root["galleryId"]?.jsonPrimitive?.content.orEmpty(),
            title = root["title"]?.jsonPrimitive?.content.orEmpty(),
            chapterId = root["chapterId"]?.jsonPrimitive?.content,
            pages = pages,
            savedAt = root["savedAt"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L,
        )
    }.getOrNull()

    fun delete(dir: Path) {
        runCatching {
            val file = dir / FILE_NAME
            val fs = FileSystem.SYSTEM
            if (fs.exists(file)) fs.delete(file)
        }
    }

    private fun writeText(dir: Path, text: String) {
        val fs = FileSystem.SYSTEM
        fs.createDirectories(dir)
        val target = dir / FILE_NAME
        val tmp = dir / "$FILE_NAME.part"
        fs.write(tmp) { writeUtf8(text) }
        fs.atomicMove(tmp, target)
    }

    /** 便捷入口：字符串路径版本（UI 那边大多只有路径）。 */
    fun readAt(path: String): Manifest? = read(path.toPath())
}
