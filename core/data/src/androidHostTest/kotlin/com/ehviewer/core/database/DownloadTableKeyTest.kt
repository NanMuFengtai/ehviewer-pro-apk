package com.ehviewer.core.database

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 下载相关表的**主键必须是 (SITE, GID)** —— 这条约束直接读 Room 导出的 schema json 断言，
 * 不靠人肉看代码。
 *
 * 为什么需要它：三个站的画廊 id 都是纯数字，单主键必然撞号。历史上 v23 及以前
 * `DOWNLOADS` 就是 `GID` 单列主键（v24 的「站点隔离 M0」才改成复合），
 * 改回去的话 E 站 gid=123 和 hitomi gid=123 会互相覆盖——而且**不会报错**，
 * 只是下载页少一本、进度串站。这类回归用编译器和 Room 校验都拦不住
 * （Room 只校验实体与 schema 是否一致，不校验「这个主键设计合不合理」）。
 *
 * 另一个容易误读的点：`DownloadInfo` 里那段注释说的是
 * 「Room 的 `@Relation` 只支持**单列**关联」，不是「主键是单列」。
 * `loadDownloadInfo()` 正是因为 @Relation 的这个限制才改成「扁平行 + 按 (site, gid) 手工组装」。
 * 主键本身一直是复合的。
 *
 * 对应 v27 的 schema：`core/data/schemas/com.ehviewer.core.database.EhDatabase/27.json`
 */
class DownloadTableKeyTest {
    private val root: File by lazy {
        // Gradle 跑 androidHostTest 时工作目录是模块目录（core/data）；
        // 从仓库根跑 IDE 时是仓库根。两条都认。
        listOf(File("schemas"), File("core/data/schemas")).firstOrNull { it.isDirectory }
            ?: error("找不到 schemas 目录：${File(".").absolutePath}")
    }

    private val db: JsonObject by lazy {
        val f = File(root, "com.ehviewer.core.database.EhDatabase/27.json")
        check(f.isFile) { "schema 文件不存在：${f.absolutePath}" }
        Json.parseToJsonElement(f.readText())
            .jsonObject.getValue("database").jsonObject
    }

    private fun entity(name: String): JsonObject {
        val entities = db.getValue("entities").jsonArray
        return entities.map { it.jsonObject }
            .firstOrNull { it.getValue("tableName").jsonPrimitive.content == name }
            ?: error("schema 里没有表 $name")
    }

    private fun primaryKeyOf(table: String): List<String> = entity(table).getValue("primaryKey").jsonObject
        .getValue("columnNames").jsonArray.map { it.jsonPrimitive.content }

    private fun foreignKeysOf(table: String): List<Pair<String, Pair<List<String>, List<String>>>> = (entity(table)["foreignKeys"] as? JsonArray).orEmpty().map { fk ->
        val o = fk.jsonObject
        val table2 = o.getValue("table").jsonPrimitive.content
        val parent = o.getValue("referencedColumns").jsonArray.map { it.jsonPrimitive.content }
        val child = o.getValue("columns").jsonArray.map { it.jsonPrimitive.content }
        table2 to (parent to child)
    }

    @Test
    fun primaryKeysAreSiteAndGid() {
        assertEquals(listOf("SITE", "GID"), primaryKeyOf("DOWNLOADS"), "DOWNLOADS 主键")
        assertEquals(listOf("SITE", "GID"), primaryKeyOf("DOWNLOAD_DIRNAME"), "DOWNLOAD_DIRNAME 主键")
        assertEquals(listOf("SITE", "GID"), primaryKeyOf("PROGRESS"), "PROGRESS 主键")
        // 画师是「一本多个」的集合表，列多一维 ARTIST 才对
        assertEquals(listOf("SITE", "GID", "ARTIST"), primaryKeyOf("DOWNLOAD_ARTISTS"), "DOWNLOAD_ARTISTS 主键")
        // 被引用的父表同样得是复合主键，否则子表的复合外键无处可指
        assertEquals(listOf("SITE", "GID"), primaryKeyOf("GALLERIES"), "GALLERIES 主键")
    }

    @Test
    fun foreignKeysUseSiteAndGid() {
        val fks = foreignKeysOf("DOWNLOADS")
        val toGallery = fks.firstOrNull { it.first == "GALLERIES" }
            ?: error("DOWNLOADS 缺少指向 GALLERIES 的外键")
        assertEquals(listOf("SITE", "GID"), toGallery.second.first, "父列必须是 (SITE, GID)")
        assertEquals(listOf("SITE", "GID"), toGallery.second.second, "子列必须是 (SITE, GID)")

        // 画师表挂在下载表上，外键同样是复合的
        val artistFk = foreignKeysOf("DOWNLOAD_ARTISTS").firstOrNull { it.first == "DOWNLOADS" }
            ?: error("DOWNLOAD_ARTISTS 缺少指向 DOWNLOADS 的外键")
        assertEquals(listOf("SITE", "GID"), artistFk.second.first)
        assertEquals(listOf("SITE", "GID"), artistFk.second.second)
    }

    @Test
    fun downloadsCarriesGidTextColumn() {
        // v27 加的：picacg 的完整 id 超出 60 bit，Long 装不下，真实 id 放这一列。
        // 主键仍是 (SITE, GID) 的数字前缀——两者必须同时存在，别把 GID_TEXT 当成新主键。
        val cols = entity("DOWNLOADS").getValue("fields").jsonArray
            .map { it.jsonObject.getValue("columnName").jsonPrimitive.content }
        assertEquals(true, "GID_TEXT" in cols, "DOWNLOADS 应有 GID_TEXT 列，实际列：$cols")
    }
}
