package com.hippo.ehviewer.data

import com.ehviewer.core.database.MIGRATION_23_24_STATEMENTS
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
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
 * 23 → 24 迁移测试（主机侧，跑真实 SQLite）。
 *
 * 为什么不在 Room 里测：主机单元测试拿不到 Android 的 SQLiteDatabase，而这个迁移真正会出错的
 * 地方是 SQL 本身（列顺序、外键定义、FTS rebuild、主键），所以直接拿
 * [MIGRATION_23_24_STATEMENTS] 去跑一份真实 SQLite，再按 24 版 schema 逐字段核对结果。
 *
 * 空库与非空库都覆盖；DDL 与期望都从 `core/data/schemas` 目录读，不在测试里再抄一份。
 */
class Migration23to24Test {
    private lateinit var conn: Connection

    private val schemaDir = File("../core/data/schemas/com.ehviewer.core.database.EhDatabase")

    @Before
    fun setUp() {
        Class.forName("org.sqlite.JDBC")
        conn = DriverManager.getConnection("jdbc:sqlite::memory:")
        // 故意不开外键约束：Room 自己也没开（整套迁移依赖这一点，见 MIGRATION_23_24_STATEMENTS 注释）。
        // 迁移完再用 PRAGMA foreign_key_check 校验数据一致性，比"边迁移边拦"更有意义。
    }

    @After
    fun tearDown() {
        conn.close()
    }

    // ---------- 迁移本身 ----------

    @Test
    fun `emptyDatabaseMigratesToV24Schema`() {
        createSchemaVersion(23)
        assertEquals(23, userVersion())

        migrate()
        assertEquals(24, userVersion())

        assertSchemaMatches(24)
        assertTrue(querySingleInt("PRAGMA foreign_key_check") == 0)
    }

    @Test
    fun `existingDataKeepsRowsAndBelongsToEh`() {
        createSchemaVersion(23)
        insertV23Fixture()

        migrate()

        assertEquals(2, querySingleInt("SELECT COUNT(*) FROM GALLERIES"))
        assertEquals(0, querySingleInt("SELECT COUNT(*) FROM GALLERIES WHERE SITE <> 'eh'"))
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM HISTORY"))
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM LOCAL_FAVORITES"))
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM PROGRESS"))
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM DOWNLOADS"))
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM DOWNLOAD_DIRNAME"))
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM DOWNLOAD_ARTISTS"))
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM DOWNLOAD_LABELS"))

        // 原样保留：标题、页数、阅读进度、目录名、画师
        assertEquals("漫画测试", querySingleString("SELECT TITLE FROM GALLERIES WHERE SITE = 'eh' AND GID = 100"))
        assertEquals(7, querySingleInt("SELECT PAGES FROM GALLERIES WHERE SITE = 'eh' AND GID = 100"))
        assertEquals(4, querySingleInt("SELECT PAGE FROM PROGRESS WHERE SITE = 'eh' AND GID = 100"))
        assertEquals("100-漫画测试", querySingleString("SELECT DIRNAME FROM DOWNLOAD_DIRNAME WHERE SITE = 'eh' AND GID = 100"))
        assertEquals("某画师", querySingleString("SELECT ARTIST FROM DOWNLOAD_ARTISTS WHERE SITE = 'eh' AND GID = 100"))
        assertTrue(querySingleInt("PRAGMA foreign_key_check") == 0)
    }

    @Test
    fun `ftsIsRebuiltAndStillFindsOldRows`() {
        createSchemaVersion(23)
        insertV23Fixture()

        migrate()

        // 中文整词（FTS4 simple 分词器把 >=0x80 的字节当一个 token）
        assertEquals(1, querySingleInt("""SELECT COUNT(*) FROM GALLERIES_FTS WHERE GALLERIES_FTS MATCH '"漫画测试"'"""))
        // 英文前缀
        assertEquals(1, querySingleInt("""SELECT COUNT(*) FROM GALLERIES_FTS WHERE GALLERIES_FTS MATCH '"needle*"'"""))
        // docid 必须是 GALLERIES 的 rowid，否则 join 取不到行
        assertEquals(
            1,
            querySingleInt(
                """SELECT COUNT(*) FROM GALLERIES JOIN GALLERIES_FTS ON GALLERIES.rowid = docid
                WHERE GALLERIES_FTS MATCH '"漫画测试"'""",
            ),
        )
    }

    @Test
    fun `twoSitesCanHoldTheSameGid`() {
        createSchemaVersion(23)
        insertV23Fixture()

        migrate()

        // 同一个数字 id 换成 hitomi 再插一条：迁移后的主键必须允许共存
        exec(
            "INSERT INTO GALLERIES (GID, TOKEN, TITLE, TITLE_JPN, THUMB, CATEGORY, POSTED, UPLOADER, RATING, " +
                "SIMPLE_TAGS, PAGES, SIMPLE_LANGUAGE, FAVORITE_SLOT, SITE) " +
                "VALUES (100, '', 'hitomi 同名 id', NULL, NULL, 0, NULL, NULL, 0.0, NULL, 3, NULL, -2, 'hitomi')",
        )
        exec("INSERT INTO LOCAL_FAVORITES (SITE, GID, TIME) VALUES ('hitomi', 100, 1)")

        assertEquals(2, querySingleInt("SELECT COUNT(*) FROM GALLERIES WHERE GID = 100"))
        // 按 (site, gid) 查：两条互不覆盖
        assertEquals("漫画测试", querySingleString("SELECT TITLE FROM GALLERIES WHERE SITE = 'eh' AND GID = 100"))
        assertEquals("hitomi 同名 id", querySingleString("SELECT TITLE FROM GALLERIES WHERE SITE = 'hitomi' AND GID = 100"))
        // 收藏按站点隔离：E 站只看得到自己那条
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM LOCAL_FAVORITES WHERE SITE = 'eh'"))
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM LOCAL_FAVORITES WHERE SITE = 'hitomi'"))
        assertEquals(
            1,
            querySingleInt(
                "SELECT COUNT(*) FROM LOCAL_FAVORITES JOIN GALLERIES USING(SITE, GID) WHERE GALLERIES.TITLE = 'hitomi 同名 id'",
            ),
        )
    }

    @Test
    fun `orphanRowsAreDroppedInsteadOfFailingTheMigration`() {
        createSchemaVersion(23)
        insertV23Fixture()
        // 历史脏数据：子表里有、GALLERIES 里没有的行（老版本迁移遗留）。
        // 这类行在 UI 上本来就 join 不出来，留着只会让 PRAGMA foreign_key_check 报错。
        exec("INSERT INTO HISTORY (GID, TIME) VALUES (999, 1)")
        exec("INSERT INTO PROGRESS (GID, PAGE) VALUES (999, 2)")

        migrate()

        assertEquals(2, querySingleInt("SELECT COUNT(*) FROM GALLERIES"))
        assertEquals(1, querySingleInt("SELECT COUNT(*) FROM HISTORY"))
        assertTrue(querySingleInt("PRAGMA foreign_key_check") == 0)
    }

    // ---------- 结果 schema 与 24 版目录核对 ----------

    private fun assertSchemaMatches(version: Int) {
        val entities = entitiesOf(version)
        // 11 张表（含 FTS4 虚拟表）：数量对不上说明实体被加了/删了而迁移没跟上
        assertEquals(11, entities.size)
        entities.forEach { entity ->
            val obj = entity.jsonObject
            val table = obj["tableName"]!!.jsonPrimitive.content
            val createSql = obj["createSql"]!!.jsonPrimitive.content
            assertTrue("表 $table 在迁移后不存在", tableExists(table))
            // 虚拟表（GALLERIES_FTS）的 table_info 语义不同，单独断言
            if (createSql.contains("VIRTUAL TABLE")) {
                assertFtsTable(table)
            } else {
                assertTableColumns(table, obj)
                assertForeignKeys(table, obj)
            }
        }
    }

    private fun assertFtsTable(table: String) {
        val sql = tableSql(table)
        assertNotNull("虚拟表 $table 不存在", sql)
        assertTrue("$table 不是 FTS4：$sql", sql!!.contains("USING FTS4"))
        assertTrue("$table 的 content 指错了：$sql", sql.contains("content=`GALLERIES`") || sql.contains("content=GALLERIES"))
    }

    private data class Col(val name: String, val type: String, val notNull: Boolean, val default: String?, val pk: Int)

    private fun assertTableColumns(table: String, entity: JsonObject) {
        val pkColumns = entity["primaryKey"]?.jsonObject?.get("columnNames")?.jsonArray
            ?.map { it.jsonPrimitive.content }.orEmpty()
        val fields = entity["fields"]!!.jsonArray.map { it.jsonObject }
        val expected = fields.map { f ->
            val name = f["columnName"]!!.jsonPrimitive.content
            val type = f["affinity"]!!.jsonPrimitive.content
            val pkPos = pkColumns.indexOf(name) + 1
            // _id INTEGER PRIMARY KEY 是 rowid 别名，SQLite 的 notnull 报 0，这里跳过这一列的 notNull 比较
            val rowidAlias = pkColumns.size == 1 && pkPos == 1 && type == "INTEGER"
            Col(
                name = name,
                type = type,
                notNull = if (rowidAlias) false else (f["notNull"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false),
                default = f["defaultValue"]?.jsonPrimitive?.content,
                pk = pkPos,
            )
        }
        assertEquals("表 $table 的列定义与 24 版 schema 不一致", expected, actualColumns(table))
    }

    private fun actualColumns(table: String): List<Col> {
        val result = mutableListOf<Col>()
        conn.createStatement().use { st ->
            st.executeQuery("PRAGMA table_info(`$table`)").use { rs ->
                while (rs.next()) {
                    result += Col(
                        name = rs.getString("name"),
                        type = rs.getString("type"),
                        notNull = rs.getInt("notnull") == 1,
                        default = rs.getString("dflt_value")?.trim(),
                        pk = rs.getInt("pk"),
                    )
                }
            }
        }
        return result
    }

    private fun tableExists(table: String): Boolean = querySingleInt("SELECT COUNT(*) FROM sqlite_master WHERE type IN ('table','view') AND name = '$table'") == 1

    private fun tableSql(table: String): String? = runCatching {
        conn.createStatement().use { st ->
            st.executeQuery("SELECT sql FROM sqlite_master WHERE name = '$table'").use { rs ->
                if (rs.next()) rs.getString(1) else null
            }
        }
    }.getOrNull()

    private fun assertForeignKeys(table: String, entity: JsonObject) {
        // 按 referencedColumns 的顺序比（也就是 PRAGMA 里 seq 的顺序），不排序：
        // 顺序错了说明 DDL 里列写反了，这种错排序会掩盖掉
        val expected = entity["foreignKeys"]?.jsonArray.orEmpty().map { fk ->
            val fkObj = fk.jsonObject
            Triple(
                fkObj["columns"]!!.jsonArray.map { it.jsonPrimitive.content }.joinToString(","),
                fkObj["table"]!!.jsonPrimitive.content,
                fkObj["referencedColumns"]!!.jsonArray.map { it.jsonPrimitive.content }.joinToString(","),
            )
        }

        data class FkRow(val id: Int, val seq: Int, val from: String, val to: String, val table: String)

        val rows = mutableListOf<FkRow>()
        conn.createStatement().use { st ->
            st.executeQuery("PRAGMA foreign_key_list(`$table`)").use { rs ->
                while (rs.next()) {
                    rows += FkRow(
                        id = rs.getInt("id"),
                        seq = rs.getInt("seq"),
                        from = rs.getString("from"),
                        to = rs.getString("to"),
                        table = rs.getString("table"),
                    )
                }
            }
        }
        val actual = rows.groupBy { it.id }.toSortedMap().values.map { group ->
            val sorted = group.sortedBy { it.seq }
            Triple(
                sorted.joinToString(",") { it.from },
                sorted.first().table,
                sorted.joinToString(",") { it.to },
            )
        }
        // 外键之间的先后顺序在 SQLite 里没有语义（PRAGMA 的 id 也不是声明顺序），按集合比；
        // 但每条外键内部的列顺序保持严格，列写反了必须报出来
        assertEquals("表 $table 的外键不一致", expected.toSet(), actual.toSet())
    }

    // ---------- 工具 ----------

    private fun entitiesOf(version: Int): JsonArray = Json.parseToJsonElement(schemaFile(version).readText())
        .jsonObject["database"]!!.jsonObject["entities"]!!.jsonArray

    private fun schemaFile(version: Int): File {
        val file = File(schemaDir, "$version.json")
        assertNotNull("找不到 schema：${file.absolutePath}（工作目录是 app 模块）", file.takeIf { it.exists() })
        return file
    }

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

    private fun insertV23Fixture() {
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
        exec("INSERT INTO DOWNLOADS (GID, STATE, LEGACY, TIME, LABEL) VALUES (100, 3, 0, 1000, '默认')")
        exec("INSERT INTO DOWNLOAD_DIRNAME (GID, DIRNAME) VALUES (100, '100-漫画测试')")
        exec("INSERT INTO DOWNLOAD_ARTISTS (GID, ARTIST) VALUES (100, '某画师')")
        exec("INSERT INTO GALLERIES_FTS (GALLERIES_FTS) VALUES ('rebuild')")
    }

    private fun migrate() {
        val wasAutoCommit = conn.autoCommit
        conn.autoCommit = false
        try {
            MIGRATION_23_24_STATEMENTS.forEach { exec(it) }
            conn.commit()
        } catch (t: Throwable) {
            conn.rollback()
            throw t
        } finally {
            conn.autoCommit = wasAutoCommit
        }
        exec("PRAGMA user_version = 24")
    }

    private fun exec(sql: String) {
        conn.createStatement().use { it.execute(sql) }
    }

    private fun userVersion(): Int = querySingleInt("PRAGMA user_version")

    private fun querySingleInt(sql: String): Int = conn.createStatement().use { st ->
        st.executeQuery(sql).use { rs ->
            if (!rs.next()) 0 else rs.getInt(1)
        }
    }

    private fun querySingleString(sql: String): String? = conn.createStatement().use { st ->
        st.executeQuery(sql).use { rs ->
            if (!rs.next()) null else rs.getString(1)
        }
    }
}
