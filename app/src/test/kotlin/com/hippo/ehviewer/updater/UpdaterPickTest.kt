package com.hippo.ehviewer.updater

import com.hippo.ehviewer.update.Updater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 检查更新的选取规则。
 *
 * 为什么要钉：1.0.42 上「检查更新」永远显示已是最新，因为走的是 GitHub 的
 * `/releases/latest`，而那个接口会排除所有 pre-release —— CI 每晚发的就是
 * `-preview`，于是用户永远收不到更新提示。
 */
class UpdaterPickTest {

    private fun asset(name: String) = Updater.ApiAsset(
        name = name,
        downloadUrl = "https://github.com/o/r/releases/download/v/$name",
        size = 1024,
    )

    private fun release(
        tag: String,
        publishedAt: String,
        assets: List<Updater.ApiAsset> = listOf(asset("HentaiWorld-universal.apk")),
        prerelease: Boolean = false,
        draft: Boolean = false,
    ) = Updater.ApiRelease(
        tag_name = tag,
        name = tag,
        body = "",
        publishedAt = publishedAt,
        assets = assets,
        prerelease = prerelease,
        draft = draft,
    )

    @Test
    fun newerPreviewBeatsOlderStable() {
        val stable = release("v1.0.41", "2026-12-10T08:00:00Z")
        val preview = release("v1.0.44-preview", "2026-12-11T10:00:00Z", prerelease = true)
        assertEquals("v1.0.44-preview", Updater.pickNewest(listOf(preview, stable))?.tag_name)
    }

    @Test
    fun draftsAreIgnored() {
        val published = release("v1.0.41", "2026-12-10T08:00:00Z")
        val draft = release("v1.0.45", "2026-12-11T10:00:00Z", draft = true)
        assertEquals("v1.0.41", Updater.pickNewest(listOf(draft, published))?.tag_name)
    }

    @Test
    fun releasesWithoutApkAreIgnored() {
        val withApk = release("v1.0.41", "2026-12-10T08:00:00Z")
        val notesOnly = release("v1.0.45", "2026-12-11T10:00:00Z", assets = listOf(asset("notes.txt")))
        assertEquals("v1.0.41", Updater.pickNewest(listOf(notesOnly, withApk))?.tag_name)
    }

    @Test
    fun universalApkWinsOverAbiSpecific() {
        val release = release(
            "v1.0.44",
            "2026-12-11T10:00:00Z",
            assets = listOf(
                asset("HentaiWorld-1.0.44-arm64-v8a.apk"),
                asset("HentaiWorld-1.0.44-universal.apk"),
                asset("HentaiWorld-1.0.44-x86_64.apk"),
            ),
        )
        assertEquals("HentaiWorld-1.0.44-universal.apk", Updater.pickApkAsset(release)?.name)
    }

    @Test
    fun emptyOrUselessListsReturnNull() {
        assertNull(Updater.pickNewest(emptyList()))
        assertNull(Updater.pickNewest(listOf(release("v1.0.44", "2026-12-11T10:00:00Z", draft = true))))
    }
}
