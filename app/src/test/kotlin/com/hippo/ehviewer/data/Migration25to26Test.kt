package com.hippo.ehviewer.data

import com.ehviewer.core.database.MIGRATION_25_26_STATEMENTS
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
import org.junit.Before
import org.junit.Test

/** 25 → 26：只加一张导出任务表，重点确认列定义和 Room 的 26 版 schema 一致。 */
class Migration25to26Test {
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
    fun `迁移后建出导出任务表且列与 schema 一致`() {
        createSchemaVersion(25)
        assertEquals(0, queryInt("SELECT COUNT(*) FROM sqlite_master WHERE name = 'EXPORT_JOB'"))

        migrate()

        val expected = entitiesOf(26).map { it.jsonObject }
            .first { it["tableName"]!!.jsonPrimitive.content == "EXPORT_JOB" }
        val expectedColumns = expected["fields"]!!.jsonArray.map { it.jsonObject }.map { f ->
            Triple(
                f["columnName"]!!.jsonPrimitive.content,
                f["affinity"]!!.jsonPrimitive.content,
                f["notNull"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false,
            )
        }
        val actual = mutableListOf<Triple<String, String, Boolean>>()
        conn.createStatement().use { st ->
            st.executeQuery("PRAGMA table_info(`EXPORT_JOB`)").use { rs ->
                while (rs.next()) {
                    actual += Triple(rs.getString("name"), rs.getString("type"), rs.getInt("notnull") == 1)
                }
            }
        }
        assertEquals(expectedColumns, actual)
    }

    @Test
    fun `迁移不影响已有数据`() {
        createSchemaVersion(25)
        exec(
            "INSERT INTO GALLERIES (GID, TOKEN, TITLE, TITLE_JPN, THUMB, CATEGORY, POSTED, UPLOADER, RATING, " +
                "SIMPLE_TAGS, PAGES, SIMPLE_LANGUAGE, FAVORITE_SLOT, SITE, LOCAL_FAVORITED) VALUES " +
                "(1, 'tok', '标题', NULL, NULL, 0, NULL, NULL, 0.0, NULL, 3, NULL, -2, 'eh', 1)",
        )
        migrate()
        assertEquals(1, queryInt("SELECT COUNT(*) FROM GALLERIES"))
        assertEquals(1, queryInt("SELECT LOCAL_FAVORITED FROM GALLERIES WHERE GID = 1"))
    }

    private fun migrate() {
        val wasAutoCommit = conn.autoCommit
        conn.autoCommit = false
        try {
            MIGRATION_25_26_STATEMENTS.forEach { exec(it) }
            conn.commit()
        } catch (t: Throwable) {
            conn.rollback()
            throw t
        } finally {
            conn.autoCommit = wasAutoCommit
        }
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

    private fun exec(sql: String) {
        conn.createStatement().use { it.execute(sql) }
    }

    private fun queryInt(sql: String): Int = conn.createStatement().use { st ->
        st.executeQuery(sql).use { rs -> if (rs.next()) rs.getInt(1) else 0 }
    }
}
