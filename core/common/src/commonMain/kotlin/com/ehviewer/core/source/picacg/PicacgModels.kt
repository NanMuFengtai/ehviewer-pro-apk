package com.ehviewer.core.source.picacg

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * 统一信封：`{"code":200,"message":"success","data":{...}}`。
 *
 * **签名不对时服务端回 200 且没有 data**，所以 [data] 可空，缺 data 要在 API 层当错误处理，
 * 不能当成空列表（docs/PICACG.md §1.3）。
 */
@Serializable
internal data class PicacgEnvelope<T>(
    val code: Int = 0,
    val message: String? = null,
    val error: String? = null,
    val data: T? = null,
)

/**
 * 数值字段容错：官方接口里同一个字段有时是数字、有时是字符串
 * （PicaComic 就在 `likesCount` 上写了 `int.parse(toString())`）。
 */
internal object FlexibleIntSerializer : KSerializer<Int> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.ehviewer.picacg.FlexibleInt", PrimitiveKind.INT)

    @OptIn(ExperimentalSerializationApi::class)
    override fun serialize(encoder: Encoder, value: Int) = encoder.encodeInt(value)

    override fun deserialize(decoder: Decoder): Int {
        val json = decoder as? JsonDecoder ?: return decoder.decodeInt()
        val element: JsonElement = json.decodeJsonElement()
        return when (element) {
            is JsonPrimitive -> element.content.toIntOrNull() ?: 0
            else -> 0
        }
    }
}

/** 图片/封面：`fileServer + "/static/" + path`。 */
@Serializable
internal data class PicacgThumb(
    val fileServer: String = "",
    val path: String = "",
)

@Serializable
internal data class PicacgCreator(
    @SerialName("_id") val id: String = "",
    val name: String = "",
    val title: String? = null,
    val slogan: String? = null,
)

@Serializable
internal data class PicacgComic(
    @SerialName("_id") val id: String = "",
    val title: String = "",
    val author: String = "",
    val description: String? = null,
    val chineseTeam: String? = null,
    val tags: List<String> = emptyList(),
    val categories: List<String> = emptyList(),
    @SerialName("likesCount") val likes: Int = 0,
    @SerialName("commentsCount") val comments: Int = 0,
    @SerialName("pagesCount") val pages: Int = 0,
    @SerialName("epsCount") val episodes: Int = 0,
    @SerialName("isFavourite") val isFavourite: Boolean = false,
    @SerialName("isLiked") val isLiked: Boolean = false,
    @SerialName("updated_at") val updatedAt: String? = null,
    val thumb: PicacgThumb? = null,
    @SerialName("_creator") val creator: PicacgCreator? = null,
)

@Serializable
internal data class PicacgComicsPage(
    val docs: List<PicacgComic> = emptyList(),
    val total: Int = 0,
    val limit: Int = 0,
    val page: Int = 0,
    val pages: Int = 0,
)

/** `data.comics` 这一层的包壳。 */
@Serializable
internal data class PicacgComicsData(val comics: PicacgComicsPage = PicacgComicsPage())

@Serializable
internal data class PicacgEp(val title: String = "")

@Serializable
internal data class PicacgEpsPage(
    val docs: List<PicacgEp> = emptyList(),
    val total: Int = 0,
    val page: Int = 0,
    val pages: Int = 0,
)

@Serializable
internal data class PicacgEpsData(val eps: PicacgEpsPage = PicacgEpsPage())

@Serializable
internal data class PicacgPageItem(val media: PicacgThumb = PicacgThumb())

@Serializable
internal data class PicacgPagesPage(
    val docs: List<PicacgPageItem> = emptyList(),
    val total: Int = 0,
    val page: Int = 0,
    val pages: Int = 0,
)

@Serializable
internal data class PicacgPagesData(val pages: PicacgPagesPage = PicacgPagesPage())

@Serializable
internal data class PicacgComicData(val comic: PicacgComic = PicacgComic())

@Serializable
internal data class PicacgRecommendationData(val comics: List<PicacgComic> = emptyList())

@Serializable
internal data class PicacgCategory(val title: String = "", val thumb: PicacgThumb? = null)

@Serializable
internal data class PicacgCategoriesData(val categories: List<PicacgCategory> = emptyList())

/** `POST /auth/sign-in` 的 data。 */
@Serializable
internal data class PicacgSignInData(val token: String = "")
