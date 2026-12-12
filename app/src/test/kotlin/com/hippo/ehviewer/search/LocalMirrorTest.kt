package com.hippo.ehviewer.search

import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.model.SiteKey
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 跨源搜索结果的本地标记（[LocalMirror]）。
 *
 * 验三层：
 * 1. **分组与组装**：空输入、混合站点、同 id 不同站不串味、非法 key 丢弃、一个站点查失败不影响别的；
 * 2. **SQL**：`LOCAL_FAVORITES` / `DOWNLOADS` 的批量查询用生产同一条 SQL 前缀 + 同一个占位符函数，
 *    在真实 SQLite 夹具（DDL 取自 `core/data/schemas/…/27.json`）上跑；
 * 3. **观察流**：订阅即出一次、信号来了重查、结果没变不重复发。
 */
class LocalMirrorTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private var conn: Connection? = null

    @After
    fun tearDown() {
        conn?.close()
    }

    // ---------- 分组与组装 ----------

    @Test
    fun `空输入直接返回空表，不发查询`() = runBlocking {
        var queried = 0
        val result = LocalMirror.lookupFrom(emptyList()) { _, _ ->
            queried++
            emptySet<Long>() to emptySet()
        }

        assertTrue(result.isEmpty())
        assertEquals(0, queried)
    }

    @Test
    fun `同 id 不同站不串味`() = runBlocking {
        val keys = listOf(
            GalleryKey(SiteKey.EH, 100),
            GalleryKey(SiteKey.HITOMI, 100),
            GalleryKey(SiteKey.EH, 200),
        )
        // E 站 100 收藏了、hitomi 100 下载过；两个 100 必须各算各的
        val result = LocalMirror.lookupFrom(keys) { site, gids ->
            assertEquals(gids.distinct(), gids) // 分组内已去重
            when (site) {
                SiteKey.EH -> setOf(100L) to emptySet<Long>()
                SiteKey.HITOMI -> emptySet<Long>() to setOf(100L)
                else -> emptySet<Long>() to emptySet<Long>()
            }
        }

        assertEquals(LocalMirrorState(favorited = true, downloaded = false), result[GalleryKey(SiteKey.EH, 100)])
        assertEquals(LocalMirrorState(favorited = false, downloaded = true), result[GalleryKey(SiteKey.HITOMI, 100)])
        assertEquals(LocalMirrorState(), result[GalleryKey(SiteKey.EH, 200)])
        assertEquals(3, result.size)
    }

    @Test
    fun `非法 gid 与重复 key 都按一条处理`() {
        val grouped = groupBySite(
            listOf(
                GalleryKey(SiteKey.EH, 0),
                GalleryKey(SiteKey.EH, -5),
                GalleryKey(SiteKey.EH, 7),
                GalleryKey(SiteKey.EH, 7),
                GalleryKey(SiteKey.JM, 7),
            ),
        )

        assertEquals(listOf(7L), grouped[SiteKey.EH])
        assertEquals(listOf(7L), grouped[SiteKey.JM])
        assertEquals(2, grouped.size)
    }

    @Test
    fun `一个站点查询失败只让那几本没标记`() = runBlocking {
        val keys = listOf(GalleryKey(SiteKey.EH, 1), GalleryKey(SiteKey.JM, 2))
        val result = LocalMirror.lookupFrom(keys) { site, _ ->
            if (site == SiteKey.EH) error("库锁了")
            emptySet<Long>() to setOf(2L)
        }

        assertEquals(LocalMirrorState(), result[GalleryKey(SiteKey.EH, 1)])
        assertEquals(LocalMirrorState(downloaded = true), result[GalleryKey(SiteKey.JM, 2)])
    }

    @Test
    fun `keyOf 按源解析 id，格式不对返回 null`() {
        assertEquals(GalleryKey(SiteKey.EH, 123456), LocalMirror.keyOf(SiteKey.EH, " 123456 "))
        assertEquals("nhentai:42", LocalMirror.keyOf(SiteKey.NHENTAI, "42")?.text)

        // 哔咔：24 位 ObjectId 要按前 15 位转 gid，和下载/收藏表的口径一致
        val picacg = LocalMirror.keyOf(SiteKey.PICACG, "65f7a1b2c3d4e5f6a7b8c9d0")
        val id = "65f7a1b2c3d4e5f6a7b8c9d0"
        val expected = id.substring(0, 15).toLong(16) // 和 PicacgId.GID_HEX_LENGTH 一个口径
        assertEquals(expected, picacg?.gid)
        assertEquals(SiteKey.PICACG, picacg?.site)

        assertNull(LocalMirror.keyOf(SiteKey.EH, "不是数字"))
        assertNull(LocalMirror.keyOf(SiteKey.PICACG, "65f7"))
        assertNull(LocalMirror.keyOf(SiteKey.EH, "0"))
        assertNull(LocalMirror.keyOf(SiteKey.EH, ""))
    }

    // ---------- 真实 SQLite ----------

    @Test
    fun `批量 SQL 在真实库上查收藏与下载`() = runBlocking {
        val db = tmp.newFile("eh.db")
        conn = DriverManager.getConnection("jdbc:sqlite:${db.absolutePath}").also { createSchema(it) }
        val c = conn!!

        // E 站：100 收藏、200 没收藏但有下载、300 下载记录失效
        insertFavorite(c, SiteKey.EH, 100)
        insertDownload(c, SiteKey.EH, 200, state = DownloadInfo.STATE_FINISH)
        insertDownload(c, SiteKey.EH, 300, state = DownloadInfo.STATE_INVALID)
        // hitomi：100 收藏（和 E 站同号，不能互相认领）
        insertFavorite(c, SiteKey.HITOMI, 100)

        val keys = listOf(
            GalleryKey(SiteKey.EH, 100),
            GalleryKey(SiteKey.EH, 200),
            GalleryKey(SiteKey.EH, 300),
            GalleryKey(SiteKey.EH, 999),
            GalleryKey(SiteKey.HITOMI, 100),
        )
        val result = LocalMirror.lookupFrom(keys) { site, gids ->
            jdbcFavorites(c, site, gids) to jdbcDownloads(c, site, gids)
        }

        assertEquals(LocalMirrorState(favorited = true), result[GalleryKey(SiteKey.EH, 100)])
        assertEquals(LocalMirrorState(downloaded = true), result[GalleryKey(SiteKey.EH, 200)])
        // 失效下载不算「已下载」
        assertEquals(LocalMirrorState(), result[GalleryKey(SiteKey.EH, 300)])
        // 库里没有：false/false，不抛
        assertEquals(LocalMirrorState(), result[GalleryKey(SiteKey.EH, 999)])
        // 同号另一站：只有它自己的收藏
        assertEquals(LocalMirrorState(favorited = true), result[GalleryKey(SiteKey.HITOMI, 100)])
    }

    @Test
    fun `大批量按分片查，跨片结果都要在`() = runBlocking {
        val db = tmp.newFile("eh.db")
        conn = DriverManager.getConnection("jdbc:sqlite:${db.absolutePath}").also { createSchema(it) }
        val c = conn!!

        // 600 个 key：SQLite 老版本一条语句最多 999 个参数，分片是 500，最后一片要有 100 个
        val gids = (1L..600L).toList()
        insertFavorite(c, SiteKey.EH, 1)
        insertFavorite(c, SiteKey.EH, 500) // 正好跨片边界
        insertFavorite(c, SiteKey.EH, 600)

        val hits = gids.chunked(500).flatMapTo(mutableSetOf()) { chunk -> jdbcFavorites(c, SiteKey.EH, chunk) }

        assertEquals(setOf(1L, 500L, 600L), hits)
    }

    // ---------- 观察流 ----------

    @Test
    fun `订阅先出一次，信号变化后重查，结果相同不重复发`() = runBlocking {
        val signals = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        var version = 0
        val calls = mutableListOf<Int>()

        val flow = LocalMirror.observeFrom(
            keys = listOf(GalleryKey(SiteKey.EH, 1)),
            signals = signals,
        ) { keys ->
            calls += version
            // 第一次没收藏，第二次收藏了，第三次又回到同一状态（模拟下载状态抖回）
            when (version) {
                1 -> keys.associateWith { LocalMirrorState(favorited = true) }
                else -> keys.associateWith { LocalMirrorState() }
            }
        }

        val emissions = mutableListOf<Map<GalleryKey, LocalMirrorState>>()
        val job = CoroutineScope(Dispatchers.Default).launch {
            flow.take(2).toList(emissions)
        }
        delay(200)
        version = 1
        signals.emit(Unit)
        delay(200)
        version = 2
        signals.emit(Unit) // 结果和第一次相同，distinctUntilChanged 应该吞掉
        delay(200)
        job.cancel()

        assertEquals(2, emissions.size) // 初始 + 收藏变了
        assertFalse(emissions[0].values.first().favorited)
        assertTrue(emissions[1].values.first().favorited)
        assertEquals(listOf(0, 1), calls) // 第三次相等没再发（再查了但被去重，这里只断言发出的次数）
    }

    // ---------- 夹具 ----------

    private fun createSchema(c: Connection) {
        val schema = File("../core/data/schemas/com.ehviewer.core.database.EhDatabase/27.json")
        val wanted = setOf("LOCAL_FAVORITES", "DOWNLOADS")
        val entities = kotlinx.serialization.json.Json.parseToJsonElement(schema.readText())
            .jsonObject["database"]!!.jsonObject["entities"]!!.jsonArray
        entities.forEach { entity ->
            val obj = entity.jsonObject
            val table = obj["tableName"]!!.jsonPrimitive.content
            if (table !in wanted) return@forEach
            c.createStatement().use {
                it.execute(obj["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
            obj["indices"]?.jsonArray.orEmpty().forEach { idx ->
                c.createStatement().use {
                    it.execute(idx.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                }
            }
        }
    }

    private fun insertFavorite(c: Connection, site: String, gid: Long) {
        c.prepareStatement("INSERT INTO LOCAL_FAVORITES (SITE, GID, TIME) VALUES (?, ?, 1000)").use {
            it.setString(1, site)
            it.setLong(2, gid)
            it.executeUpdate()
        }
    }

    private fun insertDownload(c: Connection, site: String, gid: Long, state: Int) {
        c.prepareStatement(
            "INSERT INTO DOWNLOADS (GID, STATE, LEGACY, TIME, LABEL, SITE, GID_TEXT) VALUES (?, ?, 0, 1000, NULL, ?, NULL)",
        ).use {
            it.setLong(1, gid)
            it.setInt(2, state)
            it.setString(3, site)
            it.executeUpdate()
        }
    }

    /** 跑生产那条前缀 + 生产那个占位符函数，值全部走参数。 */
    private fun jdbcFavorites(c: Connection, site: String, gids: List<Long>): Set<Long> {
        val sql = LOCAL_FAVORITE_GIDS_SQL + inPlaceholders(gids.size) + ")"
        c.prepareStatement(sql).use { ps ->
            ps.setString(1, site)
            gids.forEachIndexed { index, gid -> ps.setLong(index + 2, gid) }
            ps.executeQuery().use { rs ->
                return buildSet { while (rs.next()) add(rs.getLong(1)) }
            }
        }
    }

    private fun jdbcDownloads(c: Connection, site: String, gids: List<Long>): Set<Long> {
        val sql = DOWNLOADED_GIDS_SQL + inPlaceholders(gids.size) + ")"
        c.prepareStatement(sql).use { ps ->
            ps.setString(1, site)
            gids.forEachIndexed { index, gid -> ps.setLong(index + 2, gid) }
            ps.executeQuery().use { rs ->
                return buildSet {
                    while (rs.next()) {
                        if (countsAsDownloaded(rs.getInt(2))) add(rs.getLong(1))
                    }
                }
            }
        }
    }
}
