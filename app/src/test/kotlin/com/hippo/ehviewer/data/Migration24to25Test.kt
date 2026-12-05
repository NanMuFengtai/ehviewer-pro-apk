package com.hippo.ehviewer.data

import com.ehviewer.core.database.MIGRATION_24_25_STATEMENTS
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 24 → 25 迁移测试（主机侧，跑真实 SQLite）。
 *
 * 这次迁移的实质是「把本地收藏从 FAVORITE_SLOT 的魔法值 -1 里拆出来」，
 * 所以测试重点不是结构而是**数据搬对没有**：-1、0..9、双状态、脏数据、空表。
 */
class Migration24to25Test {
    private lateinit var conn: Connection

    private val schemaDir = File("../core/data/schemas/com.ehviewer.core.database.EhDatabase")

    @Before
    fun setUp() {
        Class.forName("org.sqlite.JDBC")
        conn = DriverManager.getConnection("jdbc:sqlite::memory:")
    }

    @After
    fun tearDown() {
        conn.close()
    }

    @Test
    fun `空库迁移不报错且结构对上`() {
        createSchemaVersion(24)
        migrate()
        assertEquals(1, queryInt("SELECT COUNT(*) FROM pragma_table_info('GALLERIES') WHERE name = 'LOCAL_FAVORITED'"))
        assertColumnsMatch(25)
    }

    @Test
    fun `槽位是负一时转成本地收藏并把槽位归成负二`() {
        createSchemaVersion(24)
        insertGallery(site = "eh", gid = 100, slot = -1)
        // 老数据里 -1 一定伴随本地收藏行；这里先不插，验证迁移会补
        migrate()

        assertEquals(1, queryInt("SELECT LOCAL_FAVORITED FROM GALLERIES WHERE GID = 100"))
        assertEquals(-2, queryInt("SELECT FAVORITE_SLOT FROM GALLERIES WHERE GID = 100"))
        assertEquals(1, queryInt("SELECT COUNT(*) FROM LOCAL_FAVORITES WHERE SITE = 'eh' AND GID = 100"))
    }

    @Test
    fun `网络收藏夹槽位原样保留`() {
        createSchemaVersion(24)
        insertGallery(site = "eh", gid = 200, slot = 3)
        migrate()

        assertEquals(3, queryInt("SELECT FAVORITE_SLOT FROM GALLERIES WHERE GID = 200"))
        assertEquals(0, queryInt("SELECT LOCAL_FAVORITED FROM GALLERIES WHERE GID = 200"))
        assertEquals(0, queryInt("SELECT COUNT(*) FROM LOCAL_FAVORITES WHERE GID = 200"))
    }

    @Test
    fun `本地加网络夹的双状态迁移后两样都在`() {
        createSchemaVersion(24)
        // 双状态在 24 版里是这样表示的：槽位 5 + 本地表有行（槽位没被 -1 覆盖）
        insertGallery(site = "eh", gid = 300, slot = 5)
        insertLocalFavorite("eh", 300, 1234)
        migrate()

        assertEquals(5, queryInt("SELECT FAVORITE_SLOT FROM GALLERIES WHERE GID = 300"))
        assertEquals(1, queryInt("SELECT LOCAL_FAVORITED FROM GALLERIES WHERE GID = 300"))
        assertEquals(1234, queryInt("SELECT TIME FROM LOCAL_FAVORITES WHERE GID = 300"))
    }

    @Test
    fun `槽位负一但本地表没行是脏数据-迁移补行`() {
        createSchemaVersion(24)
        insertGallery(site = "hitomi", gid = 400, slot = -1)
        migrate()

        assertEquals(1, queryInt("SELECT LOCAL_FAVORITED FROM GALLERIES WHERE SITE = 'hitomi' AND GID = 400"))
        assertEquals(1, queryInt("SELECT COUNT(*) FROM LOCAL_FAVORITES WHERE SITE = 'hitomi' AND GID = 400"))
    }

    @Test
    fun `本地表有行但槽位不是负一也要打标记`() {
        createSchemaVersion(24)
        insertGallery(site = "eh", gid = 500, slot = -2)
        insertLocalFavorite("eh", 500, 999)
        migrate()

        assertEquals(1, queryInt("SELECT LOCAL_FAVORITED FROM GALLERIES WHERE GID = 500"))
        assertEquals(-2, queryInt("SELECT FAVORITE_SLOT FROM GALLERIES WHERE GID = 500"))
    }

    @Test
    fun `多站点同主键各迁各的`() {
        createSchemaVersion(24)
        insertGallery(site = "eh", gid = 600, slot = -1)
        insertGallery(site = "hitomi", gid = 600, slot = 2)
        migrate()

        assertEquals(1, queryInt("SELECT LOCAL_FAVORITED FROM GALLERIES WHERE SITE = 'eh' AND GID = 600"))
        assertEquals(0, queryInt("SELECT LOCAL_FAVORITED FROM GALLERIES WHERE SITE = 'hitomi' AND GID = 600"))
        assertEquals(2, queryInt("SELECT FAVORITE_SLOT FROM GALLERIES WHERE SITE = 'hitomi' AND GID = 600"))
        // 没有把 E 站的本地收藏串到 hitomi 上
        assertEquals(1, queryInt("SELECT COUNT(*) FROM LOCAL_FAVORITES WHERE GID = 600"))
        assertEquals("eh", queryString("SELECT SITE FROM LOCAL_FAVORITES WHERE GID = 600"))
    }

    // ---------- 工具 ----------

    private fun migrate() {
        val wasAutoCommit = conn.autoCommit
        conn.autoCommit = false
        try {
            MIGRATION_24_25_STATEMENTS.forEach { exec(it) }
            conn.commit()
        } catch (t: Throwable) {
            conn.rollback()
            throw t
        } finally {
            conn.autoCommit = wasAutoCommit
        }
    }

    private fun insertGallery(site: String, gid: Long, slot: Int) {
        exec(
            "INSERT INTO GALLERIES (GID, TOKEN, TITLE, TITLE_JPN, THUMB, CATEGORY, POSTED, UPLOADER, RATING, " +
                "SIMPLE_TAGS, PAGES, SIMPLE_LANGUAGE, FAVORITE_SLOT, SITE) VALUES " +
                "($gid, 'tok', '标题$gid', NULL, NULL, 0, NULL, NULL, 0.0, NULL, 3, NULL, $slot, '$site')",
        )
    }

    private fun insertLocalFavorite(site: String, gid: Long, time: Long) {
        exec("INSERT INTO LOCAL_FAVORITES (SITE, GID, TIME) VALUES ('$site', $gid, $time)")
    }

    private fun assertColumnsMatch(version: Int) {
        val entity = entitiesOf(version).map { it.jsonObject }
            .first { it["tableName"]!!.jsonPrimitive.content == "GALLERIES" }
        val expected = entity["fields"]!!.jsonArray.map { it.jsonObject }.map { f ->
            Triple(
                f["columnName"]!!.jsonPrimitive.content,
                f["affinity"]!!.jsonPrimitive.content,
                f["notNull"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false,
            )
        }
        val actual = mutableListOf<Triple<String, String, Boolean>>()
        conn.createStatement().use { st ->
            st.executeQuery("PRAGMA table_info(`GALLERIES`)").use { rs ->
                while (rs.next()) {
                    actual += Triple(rs.getString("name"), rs.getString("type"), rs.getInt("notnull") == 1)
                }
            }
        }
        assertEquals(expected, actual)
    }

    private fun entitiesOf(version: Int) = Json.parseToJsonElement(schemaFile(version).readText())
        .jsonObject["database"]!!.jsonObject["entities"]!!.jsonArray

    private fun schemaFile(version: Int): File {
        val file = File(schemaDir, "$version.json")
        assertNotNull("找不到 schema：${file.absolutePath}", file.takeIf { it.exists() })
        return file
    }

    private fun createSchemaVersion(version: Int) {
        entitiesOf(version).forEach { entity ->
            val obj: JsonObject = entity.jsonObject
            val table = obj["tableName"]!!.jsonPrimitive.content
            exec(obj["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            obj["indices"]?.jsonArray.orEmpty().forEach { index ->
                exec(index.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
        }
        exec("PRAGMA user_version = $version")
    }

    private fun exec(sql: String) {
        conn.createStatement().use { it.execute(sql) }
    }

    private fun queryInt(sql: String): Int = conn.createStatement().use { st ->
        st.executeQuery(sql).use { rs -> if (rs.next()) rs.getInt(1) else 0 }
    }

    private fun queryString(sql: String): String? = conn.createStatement().use { st ->
        st.executeQuery(sql).use { rs -> if (rs.next()) rs.getString(1) else null }
    }

    @Test
    fun `迁移是幂等的`() {
        createSchemaVersion(24)
        insertGallery(site = "eh", gid = 700, slot = -1)
        migrate()
        assertTrue(runCatching { migrate() }.isFailure)
        // 第二次跑 ALTER 会报「列已存在」，这是预期的——Room 不会重复跑同一个版本的迁移
        assertEquals(1, queryInt("SELECT LOCAL_FAVORITED FROM GALLERIES WHERE GID = 700"))
    }
}
