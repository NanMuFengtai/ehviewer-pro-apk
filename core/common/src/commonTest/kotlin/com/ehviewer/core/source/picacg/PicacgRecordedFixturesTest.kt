package com.ehviewer.core.source.picacg

import com.ehviewer.core.source.SourceId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 录制夹具 → core 契约的回归测试。
 *
 * 夹具在 `core/common/src/commonTest/resources/picacg/`：
 * - 没账号时是 `record.py --sample` 写的**样本**（`manifest.source = sample-fake`），
 *   只保证形状对、能跑通映射；
 * - 账号到位后 `record.py` 真录会覆盖成真实响应（`manifest.source = recorded`）。
 *
 * 不管哪种来源，这个测试都要求：每个响应都能被 DTO 解析、能映射成 `SourceGallery`
 * / `SourceGalleryDetail`。账号没到、夹具也没有时整组跳过并打印原因。
 *
 * 为什么要它：手写夹具和真实响应一旦形状不同（比如 `data.comics` 在推荐接口里是
 * 数组、在列表接口里是分页对象），界面上表现成「解析失败」或者空列表，很难查。
 */
internal class PicacgRecordedFixturesTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Test
    fun recordedFixturesAreParseable() {
        val manifest = manifest() ?: return skip("manifest.json")
        assertTrue(
            manifest.source == SOURCE_RECORDED || manifest.source == SOURCE_SAMPLE,
            "manifest.source 只能是 $SOURCE_RECORDED 或 $SOURCE_SAMPLE，实际是「${manifest.source}」",
        )
        assertTrue(manifest.fixtures.isNotEmpty(), "manifest.fixtures 是空的")
        for (fixture in manifest.fixtures) {
            assertTrue(fixture.file.isNotBlank(), "manifest 里有一条没有 file 字段：$fixture")
            assertTrue(fixture.path.isNotBlank(), "manifest 里 ${fixture.file} 没有 path")
            assertNotNull(picacgFixtureText(fixture.file), "manifest 里列了 ${fixture.file}，但文件不在")
        }
    }

    @Test
    fun signInFixture() {
        manifest() ?: return skip("manifest.json")
        val envelope = envelope<PicacgSignInData>("sign-in.json")
        assertEquals(200, envelope.code, "登录响应 code 不是 200")
        val token = envelope.data?.token.orEmpty()
        assertTrue(token.isNotBlank(), "登录响应里没有 token")
        // 真实 JWT 是三段 base64，脱敏后不该长这样
        assertFalse(token.startsWith("eyJ"), "sign-in.json 里的 token 看着是原始 JWT，录制脚本的脱敏没生效")
    }

    @Test
    fun categoriesAndListsMapToGalleries() {
        val manifest = manifest() ?: return skip("manifest.json")
        val categories = envelope<PicacgCategoriesData>("categories.json").data?.categories.orEmpty()
        assertTrue(categories.isNotEmpty(), "分类是空的")
        assertTrue(categories.all { it.title.isNotBlank() }, "分类里有空标题")

        for (file in LIST_FIXTURES) {
            val page = envelope<PicacgComicsData>(file).data?.comics
            assertNotNull(page, "$file 里没有 data.comics")
            assertTrue(page.docs.isNotEmpty(), "$file 里一本都没有（搜索词「${manifest.searchKeyword}」）")
            for (comic in page.docs) {
                val gallery = PicacgMapper.gallery(comic)
                assertEquals(SourceId.PICACG, gallery.source)
                assertTrue(gallery.id.isNotBlank(), "$file 里有一条没有 _id")
                assertTrue(gallery.title.isNotBlank(), "$file 里 ${comic.id} 没有标题")
                assertNotNull(gallery.cover, "$file 里 ${comic.id} 拼不出封面 URL（fileServer/path 缺一段）")
                assertTrue(gallery.pageCount >= 0)
            }
        }
    }

    @Test
    fun detailFoldsIntoContract() {
        manifest() ?: return skip("manifest.json")
        val comic = envelope<PicacgComicData>("comic.json").data?.comic
        assertNotNull(comic, "comic.json 里没有 data.comic")
        val eps = envelope<PicacgEpsData>("eps.json").data?.eps
        assertNotNull(eps, "eps.json 里没有 data.eps")
        val pages = envelope<PicacgPagesData>("pages.json").data?.pages
        assertNotNull(pages, "pages.json 里没有 data.pages")
        assertTrue(eps.docs.isNotEmpty(), "章节是空的")
        assertTrue(pages.docs.isNotEmpty(), "页表是空的")

        val chapters = PicacgMapper.episodes(eps.docs.map { it.title })
        assertEquals(eps.docs.size, chapters.size)
        assertEquals((1..chapters.size).map { it.toString() }, chapters.map { it.id }, "章节 id 必须是 1..n 的 order")
        assertEquals(chapters.indices.toList(), chapters.map { it.index })

        val thumbs = pages.docs.map { it.media }
        val detail = PicacgMapper.detail(comic, thumbs, chapters)
        assertEquals(comic.id, detail.gallery.id)
        assertEquals(comic.title, detail.gallery.title)
        assertEquals(chapters.size, detail.chapters.size)
        assertEquals(thumbs.size, detail.pages.size, "有页拼不出 URL，说明 media.fileServer/path 形状变了")
        assertTrue(detail.pages.all { it.urls.single().startsWith("https://") }, "图片地址不是 https")
        assertTrue(detail.pages.map { it.urls.single() }.toSet().size == detail.pages.size, "页地址有重复")
    }

    @Test
    fun relatedLeaderboardRandomMap() {
        manifest() ?: return skip("manifest.json")
        for (file in COMIC_LIST_FIXTURES) {
            val comics = envelope<PicacgRecommendationData>(file).data?.comics.orEmpty()
            assertTrue(comics.isNotEmpty(), "$file 里 data.comics 是空的")
            assertTrue(comics.all { it.id.isNotBlank() && it.title.isNotBlank() }, "$file 里有不完整的条目")
            assertTrue(comics.all { PicacgMapper.gallery(it).source == SourceId.PICACG })
        }
    }

    @Test
    fun imageUrlAndCacheKey() {
        manifest() ?: return skip("manifest.json")
        val comic = envelope<PicacgComicData>("comic.json").data?.comic
        val url = PicacgMapper.cover(assertNotNull(comic, "comic.json 里没有 data.comic"))?.urls?.single()
        assertNotNull(url, "详情里那本拼不出封面 URL")
        assertTrue(url.startsWith("https://"))
        assertFalse(url.contains("//static/"), "拼接出现了双斜杠：$url")

        val original = PicacgMapper.imageCacheKey(url, "original")
        val low = PicacgMapper.imageCacheKey(url, "low")
        assertTrue(original != low, "画质必须进缓存 key，否则换档位会命中旧图")

        // 缺一段就返回 null，别拼出半截地址把 Coil 喂坏
        assertEquals(null, PicacgMapper.staticUrl(null))
        assertEquals(null, PicacgMapper.staticUrl(PicacgThumb(fileServer = "", path = "a.jpg")))
        assertEquals(null, PicacgMapper.staticUrl(PicacgThumb(fileServer = "https://x.invalid", path = "")))
    }

    // ---------------------------------------------------------------- 工具

    private fun manifest(): PicacgRecordManifest? {
        val text = picacgFixtureText("manifest.json") ?: return null
        return runCatching { json.decodeFromString<PicacgRecordManifest>(text) }
            .getOrElse { e -> throw AssertionError("manifest.json 解析失败：${e.message}") }
    }

    private inline fun <reified T> envelope(file: String): PicacgEnvelope<T> {
        val text = picacgFixtureText(file) ?: throw AssertionError("夹具缺失：$file（先跑 tools/picacg-record/record.py）")
        return runCatching { json.decodeFromString<PicacgEnvelope<T>>(text) }
            .getOrElse { e -> throw AssertionError("$file 解析失败：${e.message}") }
    }

    private fun skip(what: String) {
        println("picacg 夹具未录制（缺 $what），跳过。账号到位后跑：python tools/picacg-record/record.py")
    }

    private companion object {
        const val SOURCE_RECORDED = "recorded"
        const val SOURCE_SAMPLE = "sample-fake"

        val LIST_FIXTURES = listOf("comics-latest.json", "comics-category.json", "comics-search.json")
        val COMIC_LIST_FIXTURES = listOf("recommendation.json", "leaderboard.json", "random.json")
    }
}

/** `record.py` 写的 manifest.json。 */
@Serializable
internal data class PicacgRecordManifest(
    val recordedAt: String = "",
    val source: String = "",
    val appVersion: String = "",
    val comicId: String = "",
    val chapterCount: Int = 0,
    val searchKeyword: String = "",
    val fixtures: List<PicacgRecordFixture> = emptyList(),
    val sanitize: PicacgRecordSanitize = PicacgRecordSanitize(),
    val note: String = "",
)

@Serializable
internal data class PicacgRecordFixture(
    val file: String = "",
    val method: String = "",
    val path: String = "",
    val note: String = "",
)

@Serializable
internal data class PicacgRecordSanitize(
    val keys: List<String> = emptyList(),
    val imageParams: List<String> = emptyList(),
    val replacements: Int = 0,
)
