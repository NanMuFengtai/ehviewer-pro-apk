package com.hippo.ehviewer

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ehviewer.core.database.EhDatabase
import com.ehviewer.core.database.model.DownloadArtist
import com.ehviewer.core.database.model.DownloadDirname
import com.ehviewer.core.database.model.DownloadEntity
import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.database.model.HistoryInfo
import com.ehviewer.core.database.model.LocalFavoriteInfo
import com.ehviewer.core.database.model.ProgressInfo
import com.ehviewer.core.database.model.artists
import com.ehviewer.core.model.SiteKey
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 站点隔离（SITE, GID）的设备侧测试。
 *
 * 需要真机/模拟器：Room 在主机单元测试里跑不起来（没有 Android 的 SQLiteDatabase）。
 * 迁移本身在主机侧由 `app/src/test/.../Migration23to24Test` 覆盖，这里只验证 DAO 查询的站点隔离语义。
 *
 * 跑：`gradlew :app:connectedDebugAndroidTest --tests com.hippo.ehviewer.SiteIsolationTest`
 */
@RunWith(AndroidJUnit4::class)
class SiteIsolationTest {
    private lateinit var context: Context
    private lateinit var db: EhDatabase

    private val gid = 4242L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder<EhDatabase>(context).setDriver(AndroidSQLiteDriver()).build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun gallery(site: String, title: String, pages: Int = 3) = GalleryEntity(
        gid = gid,
        token = "tok-$site",
        title = title,
        titleJpn = null,
        thumbKey = "thumb-$site",
        category = 1,
        posted = "2026-01-01",
        uploader = "uploader-$site",
        rating = 4f,
        simpleTags = listOf("language:chinese"),
        pages = pages,
        simpleLanguage = "ZH",
        favoriteSlot = -2,
        site = site,
    )

    @Test
    fun sameGidOnTwoSitesStaysSeparate() = runBlocking {
        val eh = gallery(SiteKey.EH, "E 站的书")
        val hitomi = gallery(SiteKey.HITOMI, "hitomi 的同 id 书")
        db.galleryDao().upsert(eh)
        db.galleryDao().upsert(hitomi)

        // 同一个数字 id 在库里必须是两行，且各自取回自己那条
        assertEquals(2, db.galleryDao().list().count { it.gid == gid })
        assertEquals("E 站的书", db.galleryDao().load(SiteKey.EH, gid)?.title)
        assertEquals("hitomi 的同 id 书", db.galleryDao().load(SiteKey.HITOMI, gid)?.title)

        // 按站点更新页数不能互相污染
        db.galleryDao().updatePageCount(SiteKey.HITOMI, gid, 99)
        assertEquals(3, db.galleryDao().load(SiteKey.EH, gid)?.pages)
        assertEquals(99, db.galleryDao().load(SiteKey.HITOMI, gid)?.pages)

        // 删一个站不影响另一个
        db.galleryDao().deleteByKey(SiteKey.HITOMI, gid)
        assertNotNull(db.galleryDao().load(SiteKey.EH, gid))
        assertEquals(null, db.galleryDao().load(SiteKey.HITOMI, gid))
    }

    @Test
    fun historyAndLocalFavoritesFilterBySite() = runBlocking {
        db.galleryDao().upsert(gallery(SiteKey.EH, "E 站历史"))
        db.galleryDao().upsert(gallery(SiteKey.HITOMI, "hitomi 历史"))
        db.historyDao().upsert(HistoryInfo(site = SiteKey.EH, gid = gid, time = 1))
        db.historyDao().upsert(HistoryInfo(site = SiteKey.HITOMI, gid = gid, time = 2))
        db.localFavoritesDao().upsert(LocalFavoriteInfo(site = SiteKey.EH, gid = gid, time = 1))

        assertEquals(listOf("E 站历史"), titles(db.historyDao().joinListLazy(SiteKey.EH)))
        assertEquals(listOf("hitomi 历史"), titles(db.historyDao().joinListLazy(SiteKey.HITOMI)))
        assertEquals(listOf("E 站历史"), titles(db.localFavoritesDao().joinListLazy(SiteKey.EH)))
        assertTrue(titles(db.localFavoritesDao().joinListLazy(SiteKey.HITOMI)).isEmpty())

        // 收藏存在性也按站点判
        assertTrue(db.localFavoritesDao().contains(SiteKey.EH, gid))
        assertTrue(!db.localFavoritesDao().contains(SiteKey.HITOMI, gid))

        // 删除只删自己站点那行
        db.localFavoritesDao().deleteByKey(SiteKey.EH, gid)
        assertTrue(!db.localFavoritesDao().contains(SiteKey.EH, gid))

        // 阅读进度同样隔离
        db.progressDao().upsert(ProgressInfo(site = SiteKey.EH, gid = gid, page = 5))
        db.progressDao().upsert(ProgressInfo(site = SiteKey.HITOMI, gid = gid, page = 9))
        assertEquals(5, db.progressDao().getPage(SiteKey.EH, gid))
        assertEquals(9, db.progressDao().getPage(SiteKey.HITOMI, gid))
    }

    @Test
    fun ftsSearchIsSiteScoped() = runBlocking {
        db.galleryDao().upsert(gallery(SiteKey.EH, "needle in eh"))
        db.galleryDao().upsert(gallery(SiteKey.HITOMI, "needle in hitomi"))
        db.historyDao().upsert(HistoryInfo(site = SiteKey.EH, gid = gid, time = 1))
        db.historyDao().upsert(HistoryInfo(site = SiteKey.HITOMI, gid = gid, time = 2))

        val needle = gallerySearchExpression("needle")
        assertEquals(listOf("needle in eh"), titles(db.historyDao().joinListLazy(SiteKey.EH, needle)))
        assertEquals(listOf("needle in hitomi"), titles(db.historyDao().joinListLazy(SiteKey.HITOMI, needle)))
    }

    @Test
    fun downloadsResolveGalleryBySite() = runBlocking {
        db.galleryDao().upsert(gallery(SiteKey.EH, "E 站下载"))
        db.galleryDao().upsert(gallery(SiteKey.HITOMI, "hitomi 下载"))
        db.downloadsDao().upsert(DownloadEntity(gid = gid, state = 3, site = SiteKey.EH))
        db.downloadsDao().upsert(DownloadEntity(gid = gid, state = 3, site = SiteKey.HITOMI))
        db.downloadDirnameDao().upsert(DownloadDirname(site = SiteKey.EH, gid = gid, dirname = "eh-dir"))
        db.downloadDirnameDao().upsert(DownloadDirname(site = SiteKey.HITOMI, gid = gid, dirname = "hitomi-dir"))
        db.downloadArtistDao().insertOrIgnore(
            listOf(
                DownloadArtist(site = SiteKey.EH, gid = gid, artist = "eh artist"),
                DownloadArtist(site = SiteKey.HITOMI, gid = gid, artist = "hitomi artist"),
            ),
        )

        val infos = db.loadDownloadInfo().associateBy { it.site }
        assertEquals(setOf(SiteKey.EH, SiteKey.HITOMI), infos.keys)
        assertEquals("E 站下载", infos.getValue(SiteKey.EH).title)
        assertEquals("hitomi 下载", infos.getValue(SiteKey.HITOMI).title)
        assertEquals("eh-dir", infos.getValue(SiteKey.EH).dirname)
        assertEquals("hitomi-dir", infos.getValue(SiteKey.HITOMI).dirname)
        assertEquals(listOf("eh artist"), infos.getValue(SiteKey.EH).artists)
        assertEquals(listOf("hitomi artist"), infos.getValue(SiteKey.HITOMI).artists)
    }

    private suspend fun titles(source: PagingSource<Int, GalleryEntity>): List<String> {
        val result = source.load(PagingSource.LoadParams.Refresh(key = null, loadSize = 20, placeholdersEnabled = false))
        return (result as PagingSource.LoadResult.Page).data.mapNotNull { it.title }
    }
}
