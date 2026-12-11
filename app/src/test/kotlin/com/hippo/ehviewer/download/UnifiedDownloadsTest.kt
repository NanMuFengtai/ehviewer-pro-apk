package com.hippo.ehviewer.download

import com.ehviewer.core.database.model.DownloadEntity
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.model.SiteKey
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 统一下载清单（只读聚合）的单元测试。
 *
 * 和 [com.hippo.ehviewer.history.UnifiedHistoryTest] 同一套思路：排序/过滤/去重是纯函数，
 * 扫盘（页数、目录大小）用**真的临时目录**，nhentai 用**真的清单文件**，
 * E 站那批用**真的 SQLite** 建 `DOWNLOADS` / `DOWNLOAD_DIRNAME` / `GALLERIES` 再组装。
 *
 * 注意：这里不验 `DownloadsDao.rows()` 那条 SQL（那是下载页原有的查询，已有测试与设备覆盖），
 * 夹具按列名取数后组装成 [DownloadInfo]，验的是**聚合层**：扫盘、映射、排序、过滤。
 */
class UnifiedDownloadsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private var conn: Connection? = null

    @After
    fun tearDown() {
        conn?.close()
    }

    // ---------- 合并规则 ----------

    @Test
    fun `按加入时间倒序，同一条只留最新`() {
        val entries = listOf(
            download(SiteKey.EH, "1", time = 1000),
            download(SiteKey.HITOMI, "2", time = 3000),
            download(SiteKey.EH, "1", time = 5000), // 同 key 重复，留新的
            download(SiteKey.PICACG, "3", time = 2000),
        )

        val merged = mergeDownloads(entries, sources = null)

        assertEquals(listOf("eh:1", "hitomi:2", "picacg:3"), merged.map { it.key })
        assertEquals(5000L, merged.first().addedAt)
        assertEquals(3, merged.size)
    }

    @Test
    fun `sources 过滤与空列表`() {
        val entries = listOf(
            download(SiteKey.EH, "1", time = 1),
            download(SiteKey.NHENTAI, "2", time = 2),
            download(SiteKey.PICACG, "3", time = 3),
        )

        assertEquals(
            listOf("picacg:3", "nhentai:2"),
            mergeDownloads(entries, setOf(SiteKey.PICACG, SiteKey.NHENTAI)).map { it.key },
        )
        assertTrue(mergeDownloads(emptyList(), null).isEmpty())
    }

    @Test
    fun `一个源读失败不影响其它源`() = runBlocking {
        val bad = object : UnifiedDownloadSource {
            override suspend fun entries(): List<UnifiedDownloadEntry> = error("清单坏了")
        }
        val good = object : UnifiedDownloadSource {
            override suspend fun entries(): List<UnifiedDownloadEntry> = listOf(download(SiteKey.EH, "1", time = 1))
        }

        assertEquals(listOf("eh:1"), UnifiedDownloads.allFrom(listOf(bad, good)).map { it.key })
    }

    // ---------- 扫盘 ----------

    @Test
    fun `页数只数页文件，目录大小累加全部文件`() {
        val root = File(tmp.root, "100-某本").apply { mkdirs() }
        write(root, "00000001.webp", 10)
        write(root, "00000002.jpg", 20)
        write(root, "pages.json", 5) // 清单不算页
        write(root, ".nomedia", 0)
        write(root, "notapage.png", 7) // 命名不对，不算页
        val chapter = File(root, "01").apply { mkdirs() }
        write(chapter, "00000001.jpg", 30)

        assertEquals(3, countPageFiles(root))
        // 大小算的是目录里全部内容（含 pages.json 与子目录），和 du 口径一致
        assertEquals(72L, dirSizeBytes(root))
    }

    @Test
    fun `目录不存在时页数 0、大小为 -1`() {
        val missing = File(tmp.root, "没有这个目录")
        assertEquals(0, countPageFiles(missing))
        assertEquals(-1L, dirSizeBytes(missing))
    }

    // ---------- nhentai（真清单文件 + 真目录） ----------

    @Test
    fun `nhentai 下载从清单与目录里读出来`() = runBlocking {
        val root = File(tmp.root, "downloads").apply { mkdirs() }
        val index = File(tmp.root, "nhentai/downloads.json").apply {
            parentFile.mkdirs()
            writeText(
                """[{"id":101,"detail":{"id":101,"title":{"english":"N 本","pretty":"N 本"},
                   "thumbnail":{"path":"galleries/101/thumb.webp"},"num_pages":4,"pages":[]},
                   "done":2,"total":4,"completed":false,"addedAt":5000},
                   {"id":202,"detail":{"id":202,"title":{"english":"N 完成","pretty":"N 完成"},
                   "thumbnail":{"path":""},"num_pages":3,"pages":[]},
                   "done":3,"total":3,"completed":true,"addedAt":6000}]""",
            )
        }
        // 101 只下了两页；202 已完成（按清单算总量）
        val dir101 = File(root, "101").apply { mkdirs() }
        write(dir101, "00000001.webp", 100)
        write(dir101, "00000002.webp", 100)
        val dir202 = File(root, "202").apply { mkdirs() }
        write(dir202, "00000001.webp", 50)
        write(dir202, "00000002.webp", 50)
        write(dir202, "00000003.webp", 50)

        val items = NhentaiDownloadSource(index, root).entries()

        assertEquals(2, items.size)
        assertEquals(SiteKey.NHENTAI, items[0].source)
        assertEquals("101", items[0].galleryId)
        assertEquals("N 本", items[0].title)
        assertEquals(2, items[0].downloadedPages)
        assertEquals(4, items[0].totalPages)
        assertEquals(200L, items[0].onDiskSizeBytes)
        assertEquals(0, items[0].state)
        assertEquals(DownloadInfo.STATE_FINISH, items[1].state)
        assertEquals(3, items[1].downloadedPages)
        assertEquals(150L, items[1].onDiskSizeBytes)
    }

    // ---------- 共用那套（真 SQLite + 真目录） ----------

    @Test
    fun `E 站与其它源从库里组装，页数与大小按盘上算`() = runBlocking {
        val db = tmp.newFile("eh.db")
        conn = DriverManager.getConnection("jdbc:sqlite:${db.absolutePath}").also { createSchema(it) }
        val c = conn!!

        insertGallery(c, SiteKey.EH, 100, "E 本", pages = 24)
        insertGallery(c, SiteKey.HITOMI, 200, "H 本", pages = 10)
        insertGallery(c, SiteKey.PICACG, 7, "P 本", pages = 6, gidText = "65f7a1b2c3d4e5f6a7b8c9d0")
        insertDownload(c, SiteKey.EH, 100, state = 3, time = 1000, dirname = "100-E本")
        insertDownload(c, SiteKey.HITOMI, 200, state = 2, time = 3000, dirname = "200-H本")
        insertDownload(c, SiteKey.PICACG, 7, state = 0, time = 2000, dirname = "7-P本", gidText = "65f7a1b2c3d4e5f6a7b8c9d0")

        val downloadRoot = File(tmp.root, "download").apply { mkdirs() }
        // E 站：24 页里下了 18 页
        File(downloadRoot, "100-E本").apply { mkdirs() }.let { dir ->
            (1..18).forEach { write(dir, "%08d.jpg".format(it), 10) }
            write(dir, "pages.json", 3)
        }
        // hitomi：一话目录里 4 页
        File(downloadRoot, "200-H本/01").apply { mkdirs() }.let { dir ->
            (1..4).forEach { write(dir, "%08d.webp".format(it), 20) }
        }
        // 哔咔：目录不存在（记录在、文件被清了）→ 页数 0、大小 -1

        val infos = readDownloadInfos(c).map { row ->
            downloadInfo(
                site = row.site,
                gid = row.gid,
                title = row.title,
                pages = row.pages,
                state = row.state,
                time = row.time,
                dirname = row.dirname,
                gidText = row.gidText,
            )
        }

        val source = SharedDownloadSource(
            infos = { infos },
            dirOf = { info -> info.dirname?.let { File(downloadRoot, it) } },
        )
        val items = source.entries()

        assertEquals(3, items.size)
        // 这一层不改顺序（按库里的 TIME 倒序出来的），排序是 mergeDownloads 的事，下一个用例管
        val eh = items.single { it.source == SiteKey.EH }
        assertEquals(18, eh.downloadedPages)
        assertEquals(24, eh.totalPages)
        assertEquals(183L, eh.onDiskSizeBytes) // 18×10 + pages.json 3

        val hitomi = items.single { it.source == SiteKey.HITOMI }
        assertEquals(4, hitomi.downloadedPages)
        assertEquals(2, hitomi.state)
        assertEquals(80L, hitomi.onDiskSizeBytes) // 4×20，都放在话目录 01/ 里

        // 哔咔：库里有记录、盘上没有目录
        val picacg = items.single { it.source == SiteKey.PICACG }
        assertEquals("65f7a1b2c3d4e5f6a7b8c9d0", picacg.galleryId)
        assertEquals(0, picacg.downloadedPages)
        assertEquals(-1L, picacg.onDiskSizeBytes)
    }

    // ---------- 夹具工具 ----------

    private data class Row(
        val site: String,
        val gid: Long,
        val gidText: String?,
        val state: Int,
        val time: Long,
        val dirname: String?,
        val title: String?,
        val pages: Int,
    )

    private fun download(source: String, id: String, time: Long) = UnifiedDownloadEntry(
        source = source,
        siteIndex = 0,
        galleryId = id,
        gid = id.toLongOrNull() ?: 0,
        title = "测试 $id",
        downloadedPages = 1,
        totalPages = 2,
        state = 0,
        onDiskSizeBytes = -1,
        addedAt = time,
    )

    private fun downloadInfo(
        site: String,
        gid: Long,
        title: String?,
        pages: Int,
        state: Int,
        time: Long,
        dirname: String?,
        gidText: String?,
    ) = DownloadInfo(
        galleryInfo = GalleryEntity(
            gid = gid,
            token = "tok",
            title = title,
            titleJpn = null,
            thumbKey = null,
            category = 1,
            posted = null,
            uploader = null,
            rating = 4.5f,
            simpleTags = null,
            pages = pages,
            simpleLanguage = null,
            favoriteSlot = -2,
            site = site,
            localFavorited = false,
            gidText = gidText,
        ),
        dirname = dirname,
        downloadInfo = DownloadEntity(gid = gid, state = state, time = time, site = site, gidText = gidText),
    )

    private fun write(dir: File, name: String, size: Int) {
        File(dir, name).writeBytes(ByteArray(size))
    }

    private fun createSchema(c: Connection) {
        val schema = File("../core/data/schemas/com.ehviewer.core.database.EhDatabase/27.json")
        val wanted = setOf("GALLERIES", "DOWNLOADS", "DOWNLOAD_DIRNAME")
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

    private fun insertGallery(c: Connection, site: String, gid: Long, title: String, pages: Int, gidText: String? = null) {
        c.prepareStatement(
            """INSERT INTO GALLERIES (GID, TOKEN, TITLE, TITLE_JPN, THUMB, CATEGORY, POSTED, UPLOADER,
               RATING, SIMPLE_TAGS, PAGES, SIMPLE_LANGUAGE, FAVORITE_SLOT, SITE, LOCAL_FAVORITED, GID_TEXT)
               VALUES (?, 'tok', ?, NULL, NULL, 1, NULL, NULL, 4.5, NULL, ?, NULL, -2, ?, 0, ?)""",
        ).use {
            it.setLong(1, gid)
            it.setString(2, title)
            it.setInt(3, pages)
            it.setString(4, site)
            it.setString(5, gidText)
            it.executeUpdate()
        }
    }

    private fun insertDownload(
        c: Connection,
        site: String,
        gid: Long,
        state: Int,
        time: Long,
        dirname: String,
        gidText: String? = null,
    ) {
        c.prepareStatement(
            "INSERT INTO DOWNLOADS (GID, STATE, LEGACY, TIME, LABEL, SITE, GID_TEXT) VALUES (?, ?, 0, ?, NULL, ?, ?)",
        ).use {
            it.setLong(1, gid)
            it.setInt(2, state)
            it.setLong(3, time)
            it.setString(4, site)
            it.setString(5, gidText)
            it.executeUpdate()
        }
        c.prepareStatement("INSERT INTO DOWNLOAD_DIRNAME (SITE, GID, DIRNAME) VALUES (?, ?, ?)").use {
            it.setString(1, site)
            it.setLong(2, gid)
            it.setString(3, dirname)
            it.executeUpdate()
        }
    }

    /** 按列名取 `DOWNLOADS` + `DOWNLOAD_DIRNAME` + `GALLERIES`，组装成夹具行（不抄生产那条 SQL）。 */
    private fun readDownloadInfos(c: Connection): List<Row> {
        val rows = mutableListOf<Row>()
        c.createStatement().use { st ->
            st.executeQuery(
                """SELECT D.SITE AS SITE, D.GID AS GID, D.GID_TEXT AS GID_TEXT, D.STATE AS STATE, D.TIME AS TIME,
                   DN.DIRNAME AS DIRNAME, G.TITLE AS TITLE, IFNULL(G.PAGES, 0) AS PAGES
                   FROM DOWNLOADS D
                   LEFT JOIN DOWNLOAD_DIRNAME DN ON DN.SITE = D.SITE AND DN.GID = D.GID
                   LEFT JOIN GALLERIES G ON G.SITE = D.SITE AND G.GID = D.GID
                   ORDER BY D.TIME DESC""",
            ).use { rs ->
                while (rs.next()) {
                    rows += Row(
                        site = rs.getString("SITE"),
                        gid = rs.getLong("GID"),
                        gidText = rs.getString("GID_TEXT"),
                        state = rs.getInt("STATE"),
                        time = rs.getLong("TIME"),
                        dirname = rs.getString("DIRNAME"),
                        title = rs.getString("TITLE"),
                        pages = rs.getInt("PAGES"),
                    )
                }
            }
        }
        return rows
    }
}
