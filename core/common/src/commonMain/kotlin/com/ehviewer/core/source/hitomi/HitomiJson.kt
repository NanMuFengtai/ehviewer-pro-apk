package com.ehviewer.core.source.hitomi

import com.ehviewer.core.source.SourceException
import com.ehviewer.core.source.SourceTag
import kotlin.time.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.toInstant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

/** 画廊详情页 `galleries/{id}.js` 的解析结果，已归一成 core 需要的形状。 */
internal data class HitomiGallery(
    val id: Long,
    val title: String,
    val publishedAt: Instant?,
    val language: String?,
    val kind: String?,
    val artists: List<String>,
    val groups: List<String>,
    val parodies: List<String>,
    val characters: List<String>,
    val tags: List<SourceTag>,
    val files: List<HitomiFile>,
    val related: List<Long>,
    val hasVideo: Boolean,
)

/** 一页图：hash 用来拼图床 URL，宽高给列表卡片和预排版用。 */
internal data class HitomiFile(
    val hash: String,
    val width: Int,
    val height: Int,
    val name: String?,
)

@Serializable
private data class GalleryJson(
    val id: Long = 0,
    val title: String = "",
    val date: String? = null,
    val language: String? = null,
    val type: String? = null,
    val artists: List<NameJson>? = null,
    val groups: List<NameJson>? = null,
    val parodys: List<NameJson>? = null,
    val characters: List<NameJson>? = null,
    val tags: List<TagJson>? = null,
    val files: List<FileJson>? = null,
    val video: JsonElement? = null,
    val related: List<Long>? = null,
)

@Serializable
private data class NameJson(
    val artist: String? = null,
    val group: String? = null,
    val parody: String? = null,
    val character: String? = null,
)

@Serializable
private data class TagJson(
    val tag: String? = null,
    val url: String? = null,
)

@Serializable
private data class FileJson(
    val hash: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val name: String? = null,
    val hasavif: Int = 0,
)

/**
 * `var galleryinfo = {...}` 的解析。
 *
 * 真实响应没有换行，只有一层变量赋值；从第一个 `{` 截到最后一个 `}`，
 * 避免服务端偶尔在末尾加分号或注释。
 */
internal object HitomiJson {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val dateRegex = Regex(
        """^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2}):(\d{2})(?:([+-])(\d{2})(?::?(\d{2}))?)?$""",
    )

    fun parseGallery(body: String): HitomiGallery {
        val start = body.indexOf('{')
        val end = body.lastIndexOf('}')
        if (start < 0 || end <= start) {
            throw SourceException.Parse("hitomi gallery: no JSON object in ${body.take(200)}")
        }
        val raw = try {
            json.decodeFromString(GalleryJson.serializer(), body.substring(start, end + 1))
        } catch (e: Throwable) {
            throw SourceException.Parse("hitomi gallery JSON broken: ${body.substring(start, end + 1).take(200)}", e)
        }
        val tags = raw.tags.orEmpty().mapNotNull { tag ->
            val name = tag.tag?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val fromUrl = namespaceAndName(tag.url)
            if (fromUrl != null) SourceTag(namespace = fromUrl.first, name = fromUrl.second) else SourceTag("tag", name)
        }
        return HitomiGallery(
            id = raw.id,
            title = raw.title,
            publishedAt = parseDate(raw.date),
            language = raw.language?.takeIf { it.isNotBlank() },
            kind = raw.type?.takeIf { it.isNotBlank() },
            artists = raw.artists.orEmpty().mapNotNull { it.artist?.takeIf(String::isNotBlank) },
            groups = raw.groups.orEmpty().mapNotNull { it.group?.takeIf(String::isNotBlank) },
            parodies = raw.parodys.orEmpty().mapNotNull { it.parody?.takeIf(String::isNotBlank) },
            characters = raw.characters.orEmpty().mapNotNull { it.character?.takeIf(String::isNotBlank) },
            tags = tags,
            files = raw.files.orEmpty()
                .filter { it.hash.length >= 64 }
                .map { HitomiFile(hash = it.hash, width = it.width, height = it.height, name = it.name) },
            related = raw.related.orEmpty(),
            hasVideo = raw.video != null && raw.video !is JsonNull,
        )
    }

    /**
     * `/tag/female%3Abig%20breasts-all.html` → (`female`, `big breasts`)；
     * `/tag/rough%20translation-all.html` → (`tag`, `rough translation`)。
     *
     * female/male 不是独立路径，而是标签名里的前缀，必须从 URL 里解出来，
     * 否则点标签会搜成不带命名空间的普通词，结果只有一两条。
     */
    private fun namespaceAndName(url: String?): Pair<String, String>? {
        val raw = url?.trim() ?: return null
        if (!raw.startsWith("/tag/")) return null
        val encoded = raw.removePrefix("/tag/").substringBeforeLast("-all.html", "")
        if (encoded.isBlank()) return null
        val decoded = percentDecode(encoded)
        if (decoded.contains(':')) {
            val namespace = decoded.substringBefore(':').trim()
            val name = decoded.substringAfter(':').trim()
            if (namespace.isNotBlank() && name.isNotBlank()) return namespace to name
        }
        return "tag" to decoded.trim()
    }

    private fun percentDecode(value: String): String = buildString {
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '%' && i + 2 < value.length) {
                val code = value.substring(i + 1, i + 3).toIntOrNull(16)
                if (code != null) {
                    append(code.toChar())
                    i += 3
                    continue
                }
            }
            append(ch)
            i++
        }
    }

    /**
     * `2026-12-05 02:13:00-06`：时区只有小时，没有冒号也没有分钟。
     * 缺时区时按 UTC 处理，解析不了就返回 null（列表照常显示，只是没有日期）。
     */
    fun parseDate(raw: String?): Instant? {
        val match = dateRegex.matchEntire(raw?.trim() ?: return null) ?: return null
        val values = match.groupValues
        val sign = if (values[7] == "-") -1 else 1
        val offsetHours = values[8].toIntOrNull()?.let { it * sign } ?: 0
        val offsetMinutes = values[9].toIntOrNull()?.let { it * sign } ?: 0
        return runCatching {
            LocalDateTime(
                year = values[1].toInt(),
                monthNumber = values[2].toInt(),
                dayOfMonth = values[3].toInt(),
                hour = values[4].toInt(),
                minute = values[5].toInt(),
                second = values[6].toInt(),
            ).toInstant(UtcOffset(hours = offsetHours, minutes = offsetMinutes))
        }.getOrNull()
    }
}
