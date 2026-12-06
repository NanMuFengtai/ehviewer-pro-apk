package com.hippo.ehviewer.ui.screen.related

import com.ehviewer.core.model.GalleryTag
import com.ehviewer.core.model.GalleryTagGroup
import com.ehviewer.core.model.PowerStatus
import com.ehviewer.core.model.TagNamespace
import com.ehviewer.core.model.VoteStatus
import com.hippo.ehviewer.nhentai.NhentaiApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelatedGalleriesTest {
    private fun tag(text: String) = GalleryTag(text, PowerStatus.Solid, VoteStatus.None)

    private fun group(namespace: TagNamespace, vararg texts: String) = GalleryTagGroup(namespace, texts.map(::tag))

    private fun ntag(type: String, name: String, count: Long = 100, id: Long = name.hashCode().toLong()) = NhentaiApi.Tag(id = id, type = type, name = name, count = count)

    // ---------- E 站搜索词 ----------

    @Test
    fun artistComesFirstThenFirstTagGroup() {
        val terms = ehRelatedSearchTerms(
            listOf(
                group(TagNamespace.Language, "chinese"),
                group(TagNamespace.Female, "sole female", "glasses"),
                group(TagNamespace.Artist, "fei"),
            ),
        )
        assertEquals(listOf("artist:fei", "female:sole female"), terms)
    }

    @Test
    fun cosplayerCountsAsArtist() {
        val terms = ehRelatedSearchTerms(
            listOf(group(TagNamespace.Cosplayer, "someone")),
        )
        assertEquals(listOf("cosplayer:someone"), terms)
    }

    @Test
    fun metadataOnlyGroupsGiveNoTerms() {
        val terms = ehRelatedSearchTerms(
            listOf(
                group(TagNamespace.Language, "chinese"),
                group(TagNamespace.Other, "scanmark"),
            ),
        )
        assertTrue(terms.isEmpty())
    }

    @Test
    fun emptyTagGroupsGiveNoTerms() {
        assertTrue(ehRelatedSearchTerms(emptyList()).isEmpty())
        assertTrue(ehRelatedSearchTerms(listOf(group(TagNamespace.Artist))).isEmpty())
    }

    @Test
    fun onlyOneTermWhenNoArtist() {
        assertEquals(
            listOf("female:big breasts"),
            ehRelatedSearchTerms(listOf(group(TagNamespace.Female, "big breasts"))),
        )
    }

    // ---------- nhentai 标签 ----------

    @Test
    fun nhentaiPrefersArtistTag() {
        val picked = nhentaiRelatedTag(
            listOf(
                ntag("tag", "sole female", count = 100000),
                ntag("artist", "fei", count = 10),
            ),
        )
        assertEquals("fei", picked?.name)
    }

    @Test
    fun nhentaiFallsBackToMostPopulousTag() {
        val picked = nhentaiRelatedTag(
            listOf(
                ntag("tag", "rare", count = 5),
                ntag("tag", "popular", count = 900),
                ntag("language", "chinese", count = 50000),
            ),
        )
        assertEquals("popular", picked?.name)
    }

    @Test
    fun nhentaiWithoutTagsGivesNothing() {
        assertNull(nhentaiRelatedTag(emptyList()))
        assertNull(nhentaiRelatedTag(listOf(ntag("language", "chinese", 1))))
    }

    // ---------- 合并 / 去重 / 排除当前本 ----------

    private fun refs(vararg ids: Long) = ids.map { RelatedRef(it, "t$it") }

    @Test
    fun currentGalleryIsExcluded() {
        val picked = selectRelatedCandidates(
            currentId = 3,
            batches = listOf(refs(1, 2, 3, 4)),
        )
        assertEquals(listOf(1L, 2L, 4L), picked.map { it.id })
    }

    @Test
    fun duplicatesAcrossBatchesKeepFirstOccurrence() {
        val picked = selectRelatedCandidates(
            currentId = 9,
            batches = listOf(
                listOf(RelatedRef(1, "first"), RelatedRef(2, "second")),
                listOf(RelatedRef(2, "dupe"), RelatedRef(1, "dupe"), RelatedRef(3, "third")),
            ),
        )
        assertEquals(listOf(1L, 2L, 3L), picked.map { it.id })
        assertEquals("first", picked.first().title)
    }

    @Test
    fun limitCutsOffExtraCandidates() {
        val picked = selectRelatedCandidates(
            currentId = 0,
            batches = listOf(refs(1, 2, 3, 4, 5)),
            limit = 3,
        )
        assertEquals(listOf(1L, 2L, 3L), picked.map { it.id })
    }

    @Test
    fun nothingLeftWhenAllCandidatesAreTheCurrentGallery() {
        assertTrue(selectRelatedCandidates(currentId = 1, batches = listOf(refs(1, 1))).isEmpty())
        assertTrue(selectRelatedCandidates(currentId = 1, batches = emptyList()).isEmpty())
    }

    // ---------- 缓存 ----------

    @Test
    fun successIsCachedWithinTenMinutes() {
        var now = 1_000_000L
        val cache = RelatedCache<String>(now = { now })
        cache.putSuccess("eh:1", listOf("a"))
        assertEquals(listOf("a"), cache.get("eh:1"))
        now += 10 * 60_000L
        assertEquals(listOf("a"), cache.get("eh:1"))
    }

    @Test
    fun successExpiresAfterTenMinutes() {
        var now = 1_000_000L
        val cache = RelatedCache<String>(now = { now })
        cache.putSuccess("eh:1", listOf("a"))
        now += 10 * 60_000L + 1
        assertNull(cache.get("eh:1"))
    }

    @Test
    fun failureHidesSectionWithoutHammering() {
        var now = 1_000_000L
        val cache = RelatedCache<String>(now = { now })
        cache.putFailure("eh:1")
        // 失败后 30 秒内不再请求，直接当「没有」
        assertEquals(emptyList<String>(), cache.get("eh:1"))
        now += 30_000L + 1
        // 过了 30 秒放行，下次进详情页会重试
        assertNull(cache.get("eh:1"))
    }

    @Test
    fun failureReplacesStaleSuccess() {
        var now = 1_000_000L
        val cache = RelatedCache<String>(now = { now })
        cache.putSuccess("eh:1", listOf("a"))
        cache.putFailure("eh:1")
        assertEquals(emptyList<String>(), cache.get("eh:1"))
    }

    @Test
    fun keysAreIndependentPerGallery() {
        val cache = RelatedCache<String>()
        cache.putSuccess("eh:1", listOf("a"))
        cache.putSuccess("nhentai:2", listOf("b"))
        assertEquals(listOf("a"), cache.get("eh:1"))
        assertEquals(listOf("b"), cache.get("nhentai:2"))
        assertNull(cache.get("eh:3"))
        assertEquals(2, cache.size)
    }
}
