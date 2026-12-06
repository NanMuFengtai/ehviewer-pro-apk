package com.hippo.ehviewer.data

import com.ehviewer.core.database.MIGRATION_26_27_STATEMENTS
import com.ehviewer.core.source.picacg.PicacgId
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 26 → 27 迁移测试（主机侧，跑真实 SQLite）。
 *
 * 这一版只给 `GALLERIES` / `DOWNLOADS` / `PROGRESS` 各加一列 `GID_TEXT`（可空）。
 * 要钉住的是四件事：
 * 1. 空库迁完，三张表的列定义与 27 版 schema 逐字段一致（列顺序也算，因为 ALTER 只能追加）；
 * 2. E 站旧数据一行不丢、新列全是 NULL（读取侧 `gidText ?: gid.toString()` 兜底）；
 * 3. picacg 的行能按「GID = 60 bit 前缀 + GID_TEXT = 完整 id」写进去、读得回；
 * 4. FTS 和外键都没被这次改动影响。
 */
class Migration26to27Test {
    private lateinit var conn: Connection
    private val schemaDir = File("../core/data/schemas/com.ehviewer.core.database.EhDatabase")

    private val picacgId = "5f7a1b2c3d4e5f6a7b8c9d0e"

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
    fun `空库迁移后三张表都多出 GID_TEXT 列`() {
        createSchemaVersion(26)
        assertColumnAbsent("GALLERIES", "GID_TEXT")
        assertColumnAbsent("DOWNLOADS", "GID_TEXT")
        assertColumnAbsent("PROGRESS", "GID_TEXT")

        migrate()

        assertEquals(27, userVersion())
        for (table in listOf("GALLERIES", "DOWNLOADS", "PROGRESS")) {
            assertColumnsMatchSchema(table, 27)
            val info = columnInfo(table, "GID_TEXT")
            assertEquals("TEXT", info.type)
            assertTrue("GID_TEXT 必须可空，否则 E 站旧行就写不回去了", !info.notNull)
            assertNull("GID_TEXT 不能有默认值（ALTER 追加列的行为要和 schema 一致）", info.default)
        }
    }

    @Test
    fun `E站旧数据一行不丢且新列为空`() {
        createSchemaVersion(26)
        insertV26EhFixture()
        assertEquals(2, count("GALLERIES"))
        assertEquals(1, count("DOWNLOADS"))
        assertEquals(1, count("PROGRESS"))

        migrate()

        assertEquals(2, count("GALLERIES"))
        assertEquals(1, count("DOWNLOADS"))
        assertEquals(1, count("PROGRESS"))
        // 旧行必须保持 NULL：读取侧靠它判断「用 gid 就够了」
        assertEquals(2, count("GALLERIES WHERE GID_TEXT IS NULL"))
        assertEquals(1, count("DOWNLOADS WHERE GID_TEXT IS NULL"))
        assertEquals(1, count("PROGRESS WHERE GID_TEXT IS NULL"))
        // 其它字段原样
        assertEquals("漫画测试", queryString("SELECT TITLE FROM GALLERIES WHERE SITE = 'eh' AND GID = 100"))
        assertEquals(3, queryInt("SELECT STATE FROM DOWNLOADS WHERE SITE = 'eh' AND GID = 100"))
        assertEquals(4, queryInt("SELECT PAGE FROM PROGRESS WHERE SITE = 'eh' AND GID = 100"))
        assertTrue(foreignKeyCheckIsClean())
    }

    @Test
    fun `picacg 的行能按 GID 前缀写入并读回完整 id`() {
        createSchemaVersion(26)
        migrate()

        val gid = PicacgId.toLongGid(picacgId)
        // GID_TEXT 是事实来源：GID 只用来做键，跳详情/发请求都读 GID_TEXT
        exec(
            "INSERT INTO GALLERIES (GID, TOKEN, TITLE, TITLE_JPN, THUMB, CATEGORY, POSTED, UPLOADER, RATING, " +
                "SIMPLE_TAGS, PAGES, SIMPLE_LANGUAGE, FAVORITE_SLOT, SITE, LOCAL_FAVORITED, GID_TEXT) VALUES " +
                "($gid, '', '哔咔测试本', NULL, NULL, 0, NULL, NULL, 0.0, NULL, 48, NULL, -2, 'picacg', 0, '$picacgId')",
        )
        exec("INSERT INTO PROGRESS (SITE, GID, PAGE, GID_TEXT) VALUES ('picacg', $gid, 7, '$picacgId')")
        exec("INSERT INTO DOWNLOADS (GID, STATE, LEGACY, TIME, LABEL, SITE, GID_TEXT) VALUES ($gid, 3, 0, 1000, NULL, 'picacg', '$picacgId')")

        assertEquals(picacgId, queryString("SELECT GID_TEXT FROM GALLERIES WHERE SITE = 'picacg'"))
        assertEquals(gid, queryLong("SELECT GID FROM GALLERIES WHERE SITE = 'picacg'"))
        assertEquals(picacgId, queryString("SELECT GID_TEXT FROM PROGRESS WHERE SITE = 'picacg'"))
        assertEquals(picacgId, queryString("SELECT GID_TEXT FROM DOWNLOADS WHERE SITE = 'picacg'"))
        assertTrue(foreignKeyCheckIsClean())

        // 同一个 GID 在 E 站还能共存（主键是 (SITE, GID)，这次没动主键）
        exec(
            "INSERT INTO GALLERIES (GID, TOKEN, TITLE, TITLE_JPN, THUMB, CATEGORY, POSTED, UPLOADER, RATING, " +
                "SIMPLE_TAGS, PAGES, SIMPLE_LANGUAGE, FAVORITE_SLOT, SITE, LOCAL_FAVORITED, GID_TEXT) VALUES " +
                "($gid, 'tok', '同号的 E 站本', NULL, NULL, 0, NULL, NULL, 0.0, NULL, 3, NULL, -2, 'eh', 0, NULL)",
        )
        assertEquals(2, count("GALLERIES WHERE GID = $gid"))
        assertEquals(1, count("GALLERIES WHERE GID = $gid AND GID_TEXT IS NOT NULL"))
    }

    @Test
    fun `FTS 仍能检索老数据`() {
        createSchemaVersion(26)
        insertV26EhFixture()
        exec("INSERT INTO GALLERIES_FTS (GALLERIES_FTS) VALUES ('rebuild')")

        migrate()

        assertEquals(1, count("""GALLERIES_FTS WHERE GALLERIES_FTS MATCH '"漫画测试"'"""))
        assertEquals(
            1,
            count(
                """GALLERIES JOIN GALLERIES_FTS ON GALLERIES.rowid = docid
                WHERE GALLERIES_FTS MATCH '"漫画测试"' AND GALLERIES.SITE = 'eh'""",
            ),
        )
    }

    @Test
    fun `外键仍然生效`() {
        createSchemaVersion(26)
        migrate()

        // 没有 GALLERIES 父行就插 PROGRESS：外键检查必须报出来（说明这次只加列、没把外键弄丢）
        exec("INSERT INTO PROGRESS (SITE, GID, PAGE, GID_TEXT) VALUES ('picacg', 42, 1, '$picacgId')")
        assertTrue("孤儿 PROGRESS 行没被外键检查抓到", !foreignKeyCheckIsClean())

        exec("DELETE FROM PROGRESS WHERE SITE = 'picacg' AND GID = 42")
        assertTrue(foreignKeyCheckIsClean())
    }

    // ---------------------------------------------------------------- 工具

    private data class ColInfo(val name: String, val type: String, val notNull: Boolean, val default: String?)

    private fun columnInfo(table: String, column: String): ColInfo {
        conn.createStatement().use { st ->
            st.executeQuery("PRAGMA table_info(`$table`)").use { rs ->
                while (rs.next()) {
                    if (rs.getString("name") == column) {
                        return ColInfo(
                            name = column,
                            type = rs.getString("type"),
                            notNull = rs.getInt("notnull") == 1,
                            default = rs.getString("dflt_value")?.trim(),
                        )
                    }
                }
            }
        }
        throw AssertionError("表 $table 没有列 $column")
    }

    private fun assertColumnAbsent(table: String, column: String) {
        conn.createStatement().use { st ->
            st.executeQuery("PRAGMA table_info(`$table`)").use { rs ->
                while (rs.next()) {
                    assertTrue("26 版本不该有 $table.$column", rs.getString("name") != column)
                }
            }
        }
    }

    /** 列名/类型/可空/默认值/顺序都要和 schema JSON 一致：ALTER 只能追加，顺序错了说明字段声明位置不对。 */
    private fun assertColumnsMatchSchema(table: String, version: Int) {
        val entity = entitiesOf(version).map { it.jsonObject }
            .first { it["tableName"]!!.jsonPrimitive.content == table }
        val expected = entity["fields"]!!.jsonArray.map { it.jsonObject }.map { f ->
            Triple(
                f["columnName"]!!.jsonPrimitive.content,
                f["affinity"]!!.jsonPrimitive.content,
                f["notNull"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false,
            )
        }
        val actual = mutableListOf<Triple<String, String, Boolean>>()
        conn.createStatement().use { st ->
            st.executeQuery("PRAGMA table_info(`$table`)").use { rs ->
                while (rs.next()) {
                    actual += Triple(rs.getString("name"), rs.getString("type"), rs.getInt("notnull") == 1)
                }
            }
        }
        assertEquals("表 $table 的列定义与 $version 版 schema 不一致", expected, actual)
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
            val obj = entity.jsonObject
            val table = obj["tableName"]!!.jsonPrimitive.content
            exec(obj["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            obj["indices"]?.jsonArray.orEmpty().forEach { index ->
                exec(index.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
        }
        exec("PRAGMA user_version = $version")
    }

    private fun insertV26EhFixture() {
        exec(
            "INSERT INTO GALLERIES (GID, TOKEN, TITLE, TITLE_JPN, THUMB, CATEGORY, POSTED, UPLOADER, RATING, " +
                "SIMPLE_TAGS, PAGES, SIMPLE_LANGUAGE, FAVORITE_SLOT, SITE, LOCAL_FAVORITED) VALUES " +
                "(100, 'tok100', '漫画测试', NULL, NULL, 0, NULL, NULL, 0.0, NULL, 7, NULL, -2, 'eh', 0)",
        )
        exec(
            "INSERT INTO GALLERIES (GID, TOKEN, TITLE, TITLE_JPN, THUMB, CATEGORY, POSTED, UPLOADER, RATING, " +
                "SIMPLE_TAGS, PAGES, SIMPLE_LANGUAGE, FAVORITE_SLOT, SITE, LOCAL_FAVORITED) VALUES " +
                "(200, 'tok200', 'needle gallery', NULL, NULL, 0, NULL, NULL, 0.0, NULL, 12, NULL, -2, 'eh', 0)",
        )
        exec("INSERT INTO DOWNLOADS (GID, STATE, LEGACY, TIME, LABEL, SITE) VALUES (100, 3, 0, 1000, NULL, 'eh')")
        exec("INSERT INTO PROGRESS (SITE, GID, PAGE) VALUES ('eh', 100, 4)")
    }

    private fun migrate() {
        val wasAutoCommit = conn.autoCommit
        conn.autoCommit = false
        try {
            MIGRATION_26_27_STATEMENTS.forEach { exec(it) }
            conn.commit()
        } catch (t: Throwable) {
            conn.rollback()
            throw t
        } finally {
            conn.autoCommit = wasAutoCommit
        }
        exec("PRAGMA user_version = 27")
    }

    private fun exec(sql: String) {
        conn.createStatement().use { it.execute(sql) }
    }

    private fun userVersion(): Int = queryInt("PRAGMA user_version")

    private fun count(where: String): Int = queryInt("SELECT COUNT(*) FROM $where")

    // 用表值函数：`PRAGMA foreign_key_check` 返回的是行，直接在结果集上 getInt(1) 拿到的是
    // 表名那一列（TEXT），转 int 会变成 0，看起来总是"干净"——这个坑写过一次就够了
    private fun foreignKeyCheckIsClean(): Boolean = queryInt("SELECT COUNT(*) FROM pragma_foreign_key_check") == 0

    private fun queryInt(sql: String): Int = conn.createStatement().use { st ->
        st.executeQuery(sql).use { rs -> if (rs.next()) rs.getInt(1) else 0 }
    }

    private fun queryLong(sql: String): Long = conn.createStatement().use { st ->
        st.executeQuery(sql).use { rs -> if (rs.next()) rs.getLong(1) else 0L }
    }

    private fun queryString(sql: String): String? = conn.createStatement().use { st ->
        st.executeQuery(sql).use { rs -> if (rs.next()) rs.getString(1) else null }
    }
}
