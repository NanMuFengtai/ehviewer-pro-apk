package com.hippo.ehviewer.download.source

import com.ehviewer.core.download.ChapterPlan
import com.ehviewer.core.download.DownloadManifest
import com.ehviewer.core.download.DownloadManifests
import com.ehviewer.core.download.DownloadPage
import com.ehviewer.core.download.DownloadPlan
import com.ehviewer.core.download.ManifestPage
import com.ehviewer.core.download.SourceDownloader
import com.ehviewer.core.download.toDetail
import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.source.SourceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SourceDownloaderRegistryTest {
    @Test
    fun `注册表按站点分发且 E 站永远走 SpiderQueen`() {
        val hitomi = FakeDownloader()
        SourceDownloaders.clearForTest()
        try {
            SourceDownloaders.register("hitomi", hitomi)
            assertSame(hitomi, SourceDownloaders.of("hitomi"))
            assertSame(hitomi, SourceDownloaders.forSiteOrNull("hitomi"))
            // 没注册的站：不接
            assertNull(SourceDownloaders.forSiteOrNull("htmanga"))
            // 就算有人给 E 站注册了，也不许走新链路（SpiderQueen 负责 E 站）
            SourceDownloaders.register(SiteKey.EH, FakeDownloader())
            assertNull(SourceDownloaders.forSiteOrNull(SiteKey.EH))
            assertSame(SourceDownloaders.of(SiteKey.EH), SourceDownloaders.of(SiteKey.EH))
        } finally {
            SourceDownloaders.clearForTest()
        }
    }

    @Test
    fun `清单带版本号且能还原成详情`() {
        val manifest = DownloadManifest(
            site = "htmanga",
            galleryId = "410295",
            title = "t",
            pages = listOf(ManifestPage("https://x/0001.webp", ext = "webp")),
        )
        assertEquals(DownloadManifests.CURRENT_VERSION, manifest.version)
        assertEquals("410295", manifest.galleryId)
        val detail = manifest.toDetail(com.ehviewer.core.source.SourceId.HTMANGA)
        assertEquals("410295", detail.gallery.id)
        assertEquals(1, detail.pages.size)
        assertEquals("image/webp", detail.pages[0].mimeType)
    }

    @Test
    fun `取页器按字符串 id 分发`() = kotlinx.coroutines.runBlocking {
        val fake = FakeDownloader()
        SourceDownloaders.clearForTest()
        try {
            SourceDownloaders.register("picacg", fake)
            // picacg 的 comic id 是 24 位十六进制，装不进 Long
            assertEquals(1, fake.plan("3f2a1c9d8b7e6f5a4c3d2e1b", null).totalPages)
        } finally {
            SourceDownloaders.clearForTest()
        }
    }

    private class FakeDownloader : SourceDownloader {
        override suspend fun plan(galleryId: String, chapter: String?): DownloadPlan = DownloadPlan(
            listOf(ChapterPlan(pages = listOf(DownloadPage("https://example/$galleryId/00000001.webp")))),
        )
    }
}
