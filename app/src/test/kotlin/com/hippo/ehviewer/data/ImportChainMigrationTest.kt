package com.hippo.ehviewer.data

import com.ehviewer.core.database.MIGRATION_23_24_STATEMENTS
import com.ehviewer.core.database.MIGRATION_24_25_STATEMENTS
import com.ehviewer.core.database.MIGRATION_25_26_STATEMENTS
import com.ehviewer.core.database.MIGRATION_26_27_STATEMENTS
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlinx.serialization.json.Json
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
 * 「旧版本导出的库，能不能整条链升到当前版本」——换包名之后最要紧的那条。
 *
 * 背景：新 App（HentaiWorld，包名 `com.nmft.hentaiworld.app`）与旧版
 * （`moe.tarsin.ehviewer.pro`）**数据目录不同**，老用户收藏/历史/下载/进度不会自动带过去，
 * 只能走「旧版导出 `eh.db` → 新版整库导入」。导入时 `DbImportGuard` 放行更旧的版本，
 * 之后由 Room 的迁移链把数据升上来。
 *
 * 这里验的是**手写那四条迁移连起来**能不能跑通（23→24→25→26→27），
 * 以及边界数据在这条路上不会被整库搞挂：
 * - 超长 `SIMPLE_TAGS`（那条 2MB 反斜杠的老坑）——迁移不该动它，清理是 App 启动时的事；
 * - `DOWNLOADS` / `DOWNLOAD_ARTISTS` 里的孤儿行——迁移用 `EXISTS` 过滤掉，不阻塞。
 *
 * 自动迁移（4→23）那一段不在这里测：它的 SQL 是 Room 编译期生成的，测试里拿不到。
 * 那一段由设备侧的真导入覆盖（Room 自己组链）。
 */
class ImportChainMigrationTest {
    private lateinit var conn: Connection

    private val schemaDir = File("../core/data/schemas/com.ehviewer.core.database.EhDatabase")

    /** 旧版 App 那一版 schema。挑 23 是因为它是「站点隔离」之前最后一版，用户手上最常见。 */
    private val fromVersion = 23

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
    fun `v23 库整条链升到 v27，四张表的数据都在`() {
        createSchemaVersion(fromVersion)
        insertLegacyFixture()
        assertEquals(fromVersion, userVersion())

        migrateToCurrent()

        assertEquals(27, userVersion())
        // 画廊：两本都在
        assertEquals(2, querySingleInt("SELECT COUNT(*) FROM GALLERIES"))
        // 下载：孤儿那本（GALLERIES 里没有）被过滤掉，只剩正经那本
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM DOWNLOADS"))
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM DOWNLOADS WHERE GID = 100"))
        // 历史 / 收藏 / 进度 / 目录 / 画师：跟下载那本走的都在
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM HISTORY"))
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM LOCAL_FAVORITES"))
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM PROGRESS"))
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM DOWNLOAD_DIRNAME"))
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM DOWNLOAD_ARTISTS"))
        // 旧数据全归 'eh'（v24 的站点隔离就是这么定的）
        assertEquals(2, querySingleInt("SELECT COUNT(*) FROM GALLERIES WHERE SITE = 'eh'"))
        // v24 及以前 `FAVORITE_SLOT = -1` 表示「只在本地收藏」、`-2` 才是「无」；
        // v25 把它拆成「LOCAL_FAVORITED=1 + LOCAL_FAVORITES 表一行 + 槽位归 -2」。
        // 夹具里 100 是 -1、200 是 -2，所以迁移后应该：100 有收藏行且槽位 -2，200 槽位 -2 且没收藏行。
        assertEquals(1, querySingleInt("SELECT LOCAL_FAVORITED FROM GALLERIES WHERE GID = 100"))
        assertEquals(-2, querySingleInt("SELECT FAVORITE_SLOT FROM GALLERIES WHERE GID = 100"))
        assertEquals(0, querySingleInt("SELECT LOCAL_FAVORITED FROM GALLERIES WHERE GID = 200"))
        assertEquals(-2, querySingleInt("SELECT FAVORITE_SLOT FROM GALLERIES WHERE GID = 200"))
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM DOWNLOADS WHERE SITE = 'eh'"))
    }

    @Test
    fun `超长 SIMPLE_TAGS 不阻塞迁移，内容原样保留`() {
        createSchemaVersion(fromVersion)
        insertLegacyFixture()
        val huge = "\\".repeat(2 * 1024 * 1024)
        // 必须走 prepared statement：2MB 拼进 SQL 文本会撞 SQLITE_TOOBIG（statement too long）
        conn.prepareStatement("UPDATE GALLERIES SET SIMPLE_TAGS = ? WHERE GID = 100").use { st ->
            st.setString(1, huge)
            st.execute()
        }

        migrateToCurrent()

        // 迁移不该去动它——清理是 App 启动时 resetOversizedSimpleTags 的事。
        // 这条断言的意义是「迁移路上不会因为一行 2MB 就整库失败」。
        val len = querySingleInt("SELECT LENGTH(SIMPLE_TAGS) FROM GALLERIES WHERE GID = 100")
        assertEquals(huge.length, len)
        assertEquals(27, userVersion())
    }

    @Test
    fun `孤儿子表行被过滤而不是让整个迁移失败`() {
        createSchemaVersion(fromVersion)
        insertLegacyFixture()
        // 再插两条子表孤儿：GALLERIES 里没有 GID 999
        exec("INSERT INTO DOWNLOAD_DIRNAME (GID, DIRNAME) VALUES (999, '999-孤儿')")
        exec("INSERT INTO DOWNLOAD_ARTISTS (GID, ARTIST) VALUES (999, '孤儿画师')")
        exec("INSERT INTO PROGRESS (GID, PAGE) VALUES (999, 3)")

        migrateToCurrent()

        assertEquals(27, userVersion())
        assertEquals(0, querySingleInt("SELECT COUNT(*) FROM DOWNLOAD_DIRNAME WHERE GID = 999"))
        assertEquals(0, querySingleInt("SELECT COUNT(*) FROM DOWNLOAD_ARTISTS WHERE GID = 999"))
        // PROGRESS 的外键指向 GALLERIES，孤儿同样清掉
        assertEquals(0, querySingleInt("SELECT COUNT(*) FROM PROGRESS WHERE GID = 999"))
        // 正经数据一条不少
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM DOWNLOAD_DIRNAME WHERE GID = 100"))
    }

    @Test
    fun `迁移后 schema 与 v27 完全一致`() {
        createSchemaVersion(fromVersion)
        insertLegacyFixture()
        migrateToCurrent()

        assertSchemaMatches(27)
        assertEquals("迁移后外键自检不该有违规行", 0, querySingleInt("PRAGMA foreign_key_check"))
    }

    // ---------- 造旧库 ----------

    private fun createSchemaVersion(version: Int) {
        entitiesOf(version).forEach { entity ->
            val obj = entity.jsonObject
            val table = obj["tableName"]!!.jsonPrimitive.content
            exec(obj["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            obj["indices"]?.jsonArray.orEmpty().forEach { idx ->
                exec(idx.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
        }
        exec("PRAGMA user_version = $version")
    }

    private fun insertLegacyFixture() {
        exec("INSERT INTO DOWNLOAD_LABELS (LABEL, POSITION, _id) VALUES ('默认', 0, NULL)")
        exec(
            "INSERT INTO GALLERIES VALUES (100, 'tok100', '漫画测试', NULL, 'thumb100', 1, '2026-01-01', 'up', 4.5, " +
                "'[\"language:chinese\"]', 7, 'ZH', -1)",
        )
        exec(
            "INSERT INTO GALLERIES VALUES (200, 'tok200', 'needle gallery', NULL, 'thumb200', 1, '2026-01-02', 'up', " +
                "4.0, NULL, 12, 'EN', -2)",
        )
        exec("INSERT INTO HISTORY (GID, TIME) VALUES (100, 1000)")
        exec("INSERT INTO LOCAL_FAVORITES (GID, TIME) VALUES (100, 1000)")
        exec("INSERT INTO PROGRESS (GID, PAGE) VALUES (100, 4)")
        // 正经那本
        exec("INSERT INTO DOWNLOADS (GID, STATE, LEGACY, TIME, LABEL) VALUES (100, 3, 0, 1000, '默认')")
        exec("INSERT INTO DOWNLOAD_DIRNAME (GID, DIRNAME) VALUES (100, '100-漫画测试')")
        exec("INSERT INTO DOWNLOAD_ARTISTS (GID, ARTIST) VALUES (100, '某画师')")
        // 孤儿那本：GALLERIES 里没有 999（老用户删过书、下载记录还在的常见情形）
        exec("INSERT INTO DOWNLOADS (GID, STATE, LEGACY, TIME, LABEL) VALUES (999, 2, 0, 2000, NULL)")
        exec("INSERT INTO GALLERIES_FTS (GALLERIES_FTS) VALUES ('rebuild')")
    }

    /** 手写那四条依次跑，模拟 Room 组链跑完 23 → 27。 */
    private fun migrateToCurrent() {
        val wasAutoCommit = conn.autoCommit
        conn.autoCommit = false
        try {
            listOf(
                MIGRATION_23_24_STATEMENTS to 24,
                MIGRATION_24_25_STATEMENTS to 25,
                MIGRATION_25_26_STATEMENTS to 26,
                MIGRATION_26_27_STATEMENTS to 27,
            ).forEach { (statements, to) ->
                statements.forEach { exec(it) }
                exec("PRAGMA user_version = $to")
            }
            conn.commit()
        } catch (t: Throwable) {
            conn.rollback()
            throw t
        } finally {
            conn.autoCommit = wasAutoCommit
        }
    }

    private fun entitiesOf(version: Int): kotlinx.serialization.json.JsonArray {
        val file = File(schemaDir, "$version.json")
        assertTrue("schema 文件不存在：${file.absolutePath}", file.isFile)
        return Json.parseToJsonElement(file.readText())
            .jsonObject.getValue("database").jsonObject
            .getValue("entities").jsonArray
    }

    private fun assertSchemaMatches(version: Int) {
        val expected = entitiesOf(version)
        expected.forEach { entity ->
            val obj = entity.jsonObject
            val table = obj["tableName"]!!.jsonPrimitive.content
            val actualSql = querySingleString("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?", table)
            assertNotNull("迁移后缺少表 $table", actualSql)
            if (!table.endsWith("_FTS")) {
                val expectedSql = obj["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)
                assertEquals("表 $table 的 DDL 与 v$version schema 不一致", normalize(expectedSql), normalize(actualSql!!))
            }
        }
    }

    /** Room 生成的 DDL 与 sqlite_master 里存的在空白/引号风格上会有差，比之前先抹平。 */
    private fun normalize(sql: String): String = sql
        .replace("\"", "")
        .replace("`", "")
        // schema json 里是 `CREATE TABLE IF NOT EXISTS`，sqlite_master 里存的是 `CREATE TABLE`
        .replace(Regex("(?i)IF NOT EXISTS\\s+"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun exec(sql: String) {
        conn.createStatement().use { it.execute(sql) }
    }

    private fun userVersion(): Int = querySingleInt("PRAGMA user_version")

    private fun querySingleInt(sql: String): Int = conn.createStatement().use { st ->
        st.executeQuery(sql).use { rs -> if (!rs.next()) 0 else rs.getInt(1) }
    }

    private fun querySingleInt(sql: String, arg: String): Int = conn.prepareStatement(sql).use { st ->
        st.setString(1, arg)
        st.executeQuery().use { rs -> if (!rs.next()) 0 else rs.getInt(1) }
    }

    private fun querySingleString(sql: String): String? = conn.createStatement().use { st ->
        st.executeQuery(sql).use { rs -> if (!rs.next()) null else rs.getString(1) }
    }

    private fun querySingleString(sql: String, arg: String): String? = conn.prepareStatement(sql).use { st ->
        st.setString(1, arg)
        st.executeQuery().use { rs -> if (!rs.next()) null else rs.getString(1) }
    }
}
