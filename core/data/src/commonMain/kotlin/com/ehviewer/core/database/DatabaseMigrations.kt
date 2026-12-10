package com.ehviewer.core.database

import androidx.room.DeleteColumn
import androidx.room.DeleteTable
import androidx.room.RenameColumn
import androidx.room.RenameTable
import androidx.room.migration.AutoMigrationSpec
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.ehviewer.core.model.GalleryInfo.Companion.NOT_FAVORITED

class Schema4to5 : AutoMigrationSpec {
    override fun onPostMigrate(connection: SQLiteConnection) {
        val needMigrationTables = arrayOf(
            "DOWNLOADS",
            "HISTORY",
            "LOCAL_FAVORITES",
        )
        val prefixToRemove = arrayOf(
            "https://ehgt.org/",
            "https://s.exhentai.org/t/",
            "https://exhentai.org/t/",
        )
        needMigrationTables.forEach { table ->
            prefixToRemove.forEach { prefix ->
                connection.execSQL("UPDATE $table SET thumb = SUBSTR(thumb ,LENGTH('$prefix') + 1) WHERE thumb LIKE '$prefix%'")
            }
        }
    }
}

@DeleteTable(tableName = "BOOKMARKS")
class Schema6to7 : AutoMigrationSpec

@RenameColumn(tableName = "HISTORY", fromColumnName = "MODE", toColumnName = "FAVORITE_SLOT")
class Schema9to10 : AutoMigrationSpec {
    override fun onPostMigrate(connection: SQLiteConnection) {
        connection.execSQL("UPDATE HISTORY SET FAVORITE_SLOT = FAVORITE_SLOT - 2")
    }
}

class Schema10to11 : AutoMigrationSpec {
    override fun onPostMigrate(connection: SQLiteConnection) {
        val needMigrationTables = arrayOf(
            "QUICK_SEARCH",
            "DOWNLOAD_LABELS",
            "DOWNLOADS",
        )
        needMigrationTables.forEach { table ->
            // TODO: Rewrite this with row_number() when min sdk is 30 (SQLite 3.28.0)
            connection.execSQL("UPDATE $table SET POSITION = (SELECT COUNT(*) FROM $table T WHERE T.TIME < $table.TIME)")
        }
    }
}

@DeleteColumn(tableName = "QUICK_SEARCH", columnName = "TIME")
@DeleteColumn(tableName = "DOWNLOAD_LABELS", columnName = "TIME")
class Schema11to12 : AutoMigrationSpec

class Schema12to13 : AutoMigrationSpec {
    override fun onPostMigrate(connection: SQLiteConnection) {
        val needMigrationTables = arrayOf(
            "HISTORY",
            "DOWNLOADS",
            "LOCAL_FAVORITES",
        )
        needMigrationTables.forEachIndexed { index, table ->
            connection.execSQL(
                "INSERT OR IGNORE INTO GALLERIES " +
                    "SELECT GID, TOKEN, TITLE, TITLE_JPN, THUMB, CATEGORY, POSTED, UPLOADER, RATING, SIMPLE_LANGUAGE, " +
                    "${if (index == 0) "FAVORITE_SLOT" else NOT_FAVORITED} FROM $table",
            )
        }
    }
}

@DeleteColumn(tableName = "HISTORY", columnName = "TOKEN")
@DeleteColumn(tableName = "HISTORY", columnName = "TITLE")
@DeleteColumn(tableName = "HISTORY", columnName = "TITLE_JPN")
@DeleteColumn(tableName = "HISTORY", columnName = "THUMB")
@DeleteColumn(tableName = "HISTORY", columnName = "CATEGORY")
@DeleteColumn(tableName = "HISTORY", columnName = "POSTED")
@DeleteColumn(tableName = "HISTORY", columnName = "UPLOADER")
@DeleteColumn(tableName = "HISTORY", columnName = "RATING")
@DeleteColumn(tableName = "HISTORY", columnName = "SIMPLE_LANGUAGE")
@DeleteColumn(tableName = "HISTORY", columnName = "FAVORITE_SLOT")
@DeleteColumn(tableName = "LOCAL_FAVORITES", columnName = "TOKEN")
@DeleteColumn(tableName = "LOCAL_FAVORITES", columnName = "TITLE")
@DeleteColumn(tableName = "LOCAL_FAVORITES", columnName = "TITLE_JPN")
@DeleteColumn(tableName = "LOCAL_FAVORITES", columnName = "THUMB")
@DeleteColumn(tableName = "LOCAL_FAVORITES", columnName = "CATEGORY")
@DeleteColumn(tableName = "LOCAL_FAVORITES", columnName = "POSTED")
@DeleteColumn(tableName = "LOCAL_FAVORITES", columnName = "UPLOADER")
@DeleteColumn(tableName = "LOCAL_FAVORITES", columnName = "RATING")
@DeleteColumn(tableName = "LOCAL_FAVORITES", columnName = "SIMPLE_LANGUAGE")
@DeleteColumn(tableName = "DOWNLOADS", columnName = "TOKEN")
@DeleteColumn(tableName = "DOWNLOADS", columnName = "TITLE")
@DeleteColumn(tableName = "DOWNLOADS", columnName = "TITLE_JPN")
@DeleteColumn(tableName = "DOWNLOADS", columnName = "THUMB")
@DeleteColumn(tableName = "DOWNLOADS", columnName = "CATEGORY")
@DeleteColumn(tableName = "DOWNLOADS", columnName = "POSTED")
@DeleteColumn(tableName = "DOWNLOADS", columnName = "UPLOADER")
@DeleteColumn(tableName = "DOWNLOADS", columnName = "RATING")
@DeleteColumn(tableName = "DOWNLOADS", columnName = "SIMPLE_LANGUAGE")
class Schema13to14 : AutoMigrationSpec

class Schema17to18 : Migration(17, 18) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE IF NOT EXISTS `_new_GALLERIES` (`GID` INTEGER NOT NULL, `TOKEN` TEXT NOT NULL, `TITLE` TEXT, `TITLE_JPN` TEXT, `THUMB` TEXT, `CATEGORY` INTEGER NOT NULL, `POSTED` TEXT, `UPLOADER` TEXT, `RATING` REAL NOT NULL, `SIMPLE_LANGUAGE` TEXT, `FAVORITE_SLOT` INTEGER NOT NULL, PRIMARY KEY(`GID`))")
        connection.execSQL("INSERT INTO `_new_GALLERIES` (`GID`,`TOKEN`,`TITLE`,`TITLE_JPN`,`THUMB`,`CATEGORY`,`POSTED`,`UPLOADER`,`RATING`,`SIMPLE_LANGUAGE`,`FAVORITE_SLOT`) SELECT `GID`,`TOKEN`,`TITLE`,`TITLE_JPN`,`THUMB`,`CATEGORY`,`POSTED`,`UPLOADER`,`RATING`,`SIMPLE_LANGUAGE`,`FAVORITE_SLOT` FROM `GALLERIES` WHERE `TOKEN` IS NOT NULL")
        connection.execSQL("DROP TABLE `GALLERIES`")
        connection.execSQL("ALTER TABLE `_new_GALLERIES` RENAME TO `GALLERIES`")
    }
}

@RenameColumn(tableName = "DOWNLOADS", fromColumnName = "POSITION", toColumnName = "TIME")
class Schema18to19 : AutoMigrationSpec

class Schema20to21 : AutoMigrationSpec {
    override fun onPostMigrate(connection: SQLiteConnection) {
        connection.execSQL("INSERT INTO GalleryFts(GalleryFts) VALUES('rebuild')")
    }
}

// Virtual tables can't be altered, so we use rename to recreate it
@RenameTable(fromTableName = "GalleryFts", toTableName = "GALLERIES_FTS")
class Schema21to22 : AutoMigrationSpec

/**
 * 23 → 24：给所有业务表加站点列，主键从 `GID` 改成 `(SITE, GID)`。
 *
 * 旧数据全部归 E 站（[com.ehviewer.core.model.SiteKey.EH]）。
 * 语句拆到 [MIGRATION_23_24_STATEMENTS] 里，是为了让主机测试能拿同一个列表去跑真实 SQLite 断言，
 * 而不是在测试里再抄一份 DDL（抄一份就等于没测）。
 *
 * DDL 必须和 Room 依据实体生成的 24 版 schema 逐字一致，否则打开库时 schema 校验直接失败。
 */
class Schema23to24 : Migration(23, 24) {
    override fun migrate(connection: SQLiteConnection) {
        MIGRATION_23_24_STATEMENTS.forEach { connection.execSQL(it) }
    }
}

/**
 * 23 → 24 的逐条 SQL。
 *
 * 故意是 public：迁移测试要拿它去跑真实 SQLite（不能测一份、跑另一份），
 * 将来的 WebDAV 导入/降级工具也用得上。生产路径只有 [Schema23to24] 会执行它。
 */
val MIGRATION_23_24_STATEMENTS: List<String> = buildList {
    // 这里不需要 PRAGMA foreign_keys = OFF：Room 只在 onOpen 里执行 `PRAGMA foreign_keys = ON`
    // （见生成的 EhDatabase_Impl.onOpen），迁移阶段外键本来就是关的，所以重建表不会撞约束。
    // 之所以还要过滤孤儿行，是为了让迁移后的 `PRAGMA foreign_key_check` 干净——
    // 外键一开，脏数据会在下一次写操作时冒出来。

    // 1) 先建新表（DDL 照抄 24 版 schema，Room 会逐字段校验）
    add(
        "CREATE TABLE IF NOT EXISTS `_new_GALLERIES` (`GID` INTEGER NOT NULL, `TOKEN` TEXT NOT NULL, " +
            "`TITLE` TEXT, `TITLE_JPN` TEXT, `THUMB` TEXT, `CATEGORY` INTEGER NOT NULL, `POSTED` TEXT, " +
            "`UPLOADER` TEXT, `RATING` REAL NOT NULL, `SIMPLE_TAGS` TEXT, `PAGES` INTEGER NOT NULL DEFAULT 0, " +
            "`SIMPLE_LANGUAGE` TEXT, `FAVORITE_SLOT` INTEGER NOT NULL, `SITE` TEXT NOT NULL, PRIMARY KEY(`SITE`, `GID`))",
    )
    add(
        "CREATE TABLE IF NOT EXISTS `_new_HISTORY` (`SITE` TEXT NOT NULL, `GID` INTEGER NOT NULL, `TIME` INTEGER NOT NULL, " +
            "PRIMARY KEY(`SITE`, `GID`), FOREIGN KEY(`SITE`, `GID`) REFERENCES `GALLERIES`(`SITE`, `GID`) " +
            "ON UPDATE NO ACTION ON DELETE NO ACTION )",
    )
    add(
        "CREATE TABLE IF NOT EXISTS `_new_LOCAL_FAVORITES` (`SITE` TEXT NOT NULL, `GID` INTEGER NOT NULL, `TIME` INTEGER NOT NULL, " +
            "PRIMARY KEY(`SITE`, `GID`), FOREIGN KEY(`SITE`, `GID`) REFERENCES `GALLERIES`(`SITE`, `GID`) " +
            "ON UPDATE NO ACTION ON DELETE NO ACTION )",
    )
    add(
        "CREATE TABLE IF NOT EXISTS `_new_PROGRESS` (`SITE` TEXT NOT NULL, `GID` INTEGER NOT NULL, `PAGE` INTEGER NOT NULL, " +
            "PRIMARY KEY(`SITE`, `GID`), FOREIGN KEY(`SITE`, `GID`) REFERENCES `GALLERIES`(`SITE`, `GID`) " +
            "ON UPDATE NO ACTION ON DELETE CASCADE )",
    )
    add(
        "CREATE TABLE IF NOT EXISTS `_new_DOWNLOADS` (`GID` INTEGER NOT NULL, `STATE` INTEGER NOT NULL, " +
            "`LEGACY` INTEGER NOT NULL, `TIME` INTEGER NOT NULL, `LABEL` TEXT, `SITE` TEXT NOT NULL, " +
            "PRIMARY KEY(`SITE`, `GID`), FOREIGN KEY(`SITE`, `GID`) REFERENCES `GALLERIES`(`SITE`, `GID`) " +
            "ON UPDATE NO ACTION ON DELETE NO ACTION , FOREIGN KEY(`LABEL`) REFERENCES `DOWNLOAD_LABELS`(`LABEL`) " +
            "ON UPDATE CASCADE ON DELETE SET NULL )",
    )
    add(
        "CREATE TABLE IF NOT EXISTS `_new_DOWNLOAD_DIRNAME` (`SITE` TEXT NOT NULL, `GID` INTEGER NOT NULL, " +
            "`DIRNAME` TEXT NOT NULL, PRIMARY KEY(`SITE`, `GID`))",
    )
    add(
        "CREATE TABLE IF NOT EXISTS `_new_DOWNLOAD_ARTISTS` (`SITE` TEXT NOT NULL, `GID` INTEGER NOT NULL, " +
            "`ARTIST` TEXT NOT NULL, PRIMARY KEY(`SITE`, `GID`, `ARTIST`), FOREIGN KEY(`SITE`, `GID`) " +
            "REFERENCES `DOWNLOADS`(`SITE`, `GID`) ON UPDATE NO ACTION ON DELETE CASCADE )",
    )

    // 2) 搬数据，旧数据全部归 E 站。
    //    子表用 EXISTS 过滤孤儿行：历史上 Schema17to18 丢过 TOKEN 为空的画廊，
    //    留着孤儿会在提交时撞外键、把整个迁移搞失败（用户就卡在启动页了）。
    add(
        "INSERT INTO `_new_GALLERIES` (`GID`, `TOKEN`, `TITLE`, `TITLE_JPN`, `THUMB`, `CATEGORY`, `POSTED`, " +
            "`UPLOADER`, `RATING`, `SIMPLE_TAGS`, `PAGES`, `SIMPLE_LANGUAGE`, `FAVORITE_SLOT`, `SITE`) " +
            "SELECT `GID`, `TOKEN`, `TITLE`, `TITLE_JPN`, `THUMB`, `CATEGORY`, `POSTED`, `UPLOADER`, `RATING`, " +
            "`SIMPLE_TAGS`, `PAGES`, `SIMPLE_LANGUAGE`, `FAVORITE_SLOT`, 'eh' FROM `GALLERIES`",
    )
    add(
        "INSERT INTO `_new_HISTORY` (`SITE`, `GID`, `TIME`) " +
            "SELECT 'eh', `GID`, `TIME` FROM `HISTORY` " +
            "WHERE EXISTS (SELECT 1 FROM `GALLERIES` WHERE `GALLERIES`.`GID` = `HISTORY`.`GID`)",
    )
    add(
        "INSERT INTO `_new_LOCAL_FAVORITES` (`SITE`, `GID`, `TIME`) " +
            "SELECT 'eh', `GID`, `TIME` FROM `LOCAL_FAVORITES` " +
            "WHERE EXISTS (SELECT 1 FROM `GALLERIES` WHERE `GALLERIES`.`GID` = `LOCAL_FAVORITES`.`GID`)",
    )
    add(
        "INSERT INTO `_new_PROGRESS` (`SITE`, `GID`, `PAGE`) " +
            "SELECT 'eh', `GID`, `PAGE` FROM `PROGRESS` " +
            "WHERE EXISTS (SELECT 1 FROM `GALLERIES` WHERE `GALLERIES`.`GID` = `PROGRESS`.`GID`)",
    )
    add(
        "INSERT INTO `_new_DOWNLOADS` (`GID`, `STATE`, `LEGACY`, `TIME`, `LABEL`, `SITE`) " +
            "SELECT `GID`, `STATE`, `LEGACY`, `TIME`, `LABEL`, 'eh' FROM `DOWNLOADS` " +
            "WHERE EXISTS (SELECT 1 FROM `GALLERIES` WHERE `GALLERIES`.`GID` = `DOWNLOADS`.`GID`)",
    )
    add(
        "INSERT INTO `_new_DOWNLOAD_DIRNAME` (`SITE`, `GID`, `DIRNAME`) " +
            "SELECT 'eh', `GID`, `DIRNAME` FROM `DOWNLOAD_DIRNAME` " +
            "WHERE EXISTS (SELECT 1 FROM `GALLERIES` WHERE `GALLERIES`.`GID` = `DOWNLOAD_DIRNAME`.`GID`)",
    )
    add(
        // 这里必须查 `_new_DOWNLOADS`，不能查 `DOWNLOADS`：
        // 旧 `DOWNLOADS` 里还有孤儿（书被删了、下载记录还在），照它过滤等于没过滤——
        // 孤儿画师行会跟着迁进新表，迁移结束后 `PRAGMA foreign_key_check` 直接报违规。
        // `_new_DOWNLOADS` 是上一条已经按 GALLERIES 过滤过的结果，以它为准才对。
        "INSERT INTO `_new_DOWNLOAD_ARTISTS` (`SITE`, `GID`, `ARTIST`) " +
            "SELECT 'eh', `GID`, `ARTIST` FROM `DOWNLOAD_ARTISTS` " +
            "WHERE EXISTS (SELECT 1 FROM `_new_DOWNLOADS` WHERE `_new_DOWNLOADS`.`GID` = `DOWNLOAD_ARTISTS`.`GID`)",
    )

    // 3) 先删子表再删父表，然后改名（顺序照抄已有的 Schema17to18，Room 迁移里这个套路是验证过的）
    add("DROP TABLE `DOWNLOAD_ARTISTS`")
    add("DROP TABLE `DOWNLOADS`")
    add("DROP TABLE `DOWNLOAD_DIRNAME`")
    add("DROP TABLE `PROGRESS`")
    add("DROP TABLE `LOCAL_FAVORITES`")
    add("DROP TABLE `HISTORY`")
    add("DROP TABLE `GALLERIES`")

    add("ALTER TABLE `_new_GALLERIES` RENAME TO `GALLERIES`")
    add("ALTER TABLE `_new_HISTORY` RENAME TO `HISTORY`")
    add("ALTER TABLE `_new_LOCAL_FAVORITES` RENAME TO `LOCAL_FAVORITES`")
    add("ALTER TABLE `_new_PROGRESS` RENAME TO `PROGRESS`")
    add("ALTER TABLE `_new_DOWNLOADS` RENAME TO `DOWNLOADS`")
    add("ALTER TABLE `_new_DOWNLOAD_DIRNAME` RENAME TO `DOWNLOAD_DIRNAME`")
    add("ALTER TABLE `_new_DOWNLOAD_ARTISTS` RENAME TO `DOWNLOAD_ARTISTS`")

    // 4) 索引（漏一个 Room 打开库时就报 schema 不一致）
    add("CREATE INDEX IF NOT EXISTS `index_DOWNLOADS_LABEL` ON `DOWNLOADS` (`LABEL`)")

    // 5) 全文索引必须重建：主键换了，GALLERIES 的 rowid 全变了，
    //    FTS4 外部内容表按 docid 对 rowid，不 rebuild 会出现「搜不到任何东西且不报错」。
    add("DROP TABLE `GALLERIES_FTS`")
    add(
        "CREATE VIRTUAL TABLE IF NOT EXISTS `GALLERIES_FTS` USING FTS4(`TITLE` TEXT NOT NULL, " +
            "`TITLE_JPN` TEXT NOT NULL, `SIMPLE_TAGS` TEXT, content=`GALLERIES`)",
    )
    add("INSERT INTO `GALLERIES_FTS`(`GALLERIES_FTS`) VALUES('rebuild')")
}

/**
 * 24 → 25：把「本地收藏」从 `FAVORITE_SLOT` 里拆出来。
 *
 * 24 版以前 `-1` 兼表「只在本地收藏」，于是「本地也收了、网络夹 3 也收了」存不下来，
 * 收藏互转（本地 ↔ 网络）根本没法做。25 版之后：
 * - `FAVORITE_SLOT` 只表示网络收藏夹：`-2` 无、`0..9` 夹号，不再出现 `-1`
 * - 本地收藏看 `GALLERIES.LOCAL_FAVORITED`（镜像列）与 `LOCAL_FAVORITES` 表（真相，带时间）
 *
 * 迁移里要顺手修两种脏数据：
 * 1. 槽位是 `-1` 但本地表里没有行（理论上不该有，历史 bug 或手工改库会产生）→ 补一行
 * 2. 本地表里有行但槽位是 `-1` → 补标记后把槽位归成 `-2`
 */
class Schema24to25 : Migration(24, 25) {
    override fun migrate(connection: SQLiteConnection) {
        MIGRATION_24_25_STATEMENTS.forEach { connection.execSQL(it) }
    }
}

/** 同 [MIGRATION_23_24_STATEMENTS]：public 是为了让主机测试跑同一份 SQL。 */
val MIGRATION_24_25_STATEMENTS: List<String> = listOf(
    "ALTER TABLE `GALLERIES` ADD COLUMN `LOCAL_FAVORITED` INTEGER NOT NULL DEFAULT 0",
    // 槽位 -1 的补上本地收藏行（时间记为 0：迁移时确实不知道当初什么时候收藏的）
    "INSERT OR IGNORE INTO `LOCAL_FAVORITES` (`SITE`, `GID`, `TIME`) " +
        "SELECT `SITE`, `GID`, 0 FROM `GALLERIES` WHERE `FAVORITE_SLOT` = -1",
    // 本地表里有行的，标记置 1
    "UPDATE `GALLERIES` SET `LOCAL_FAVORITED` = 1 WHERE EXISTS (" +
        "SELECT 1 FROM `LOCAL_FAVORITES` " +
        "WHERE `LOCAL_FAVORITES`.`SITE` = `GALLERIES`.`SITE` " +
        "AND `LOCAL_FAVORITES`.`GID` = `GALLERIES`.`GID`)",
    // 槽位里的本地哨兵归零成「没有网络收藏」
    "UPDATE `GALLERIES` SET `FAVORITE_SLOT` = -2 WHERE `FAVORITE_SLOT` = -1",
)

/**
 * 25 → 26：加批量导出的任务表。
 *
 * 只建表、不动老数据，所以语句就一条；队列状态整体存 JSON，条目生命周期短，不值得拆表。
 */
class Schema25to26 : Migration(25, 26) {
    override fun migrate(connection: SQLiteConnection) {
        MIGRATION_25_26_STATEMENTS.forEach { connection.execSQL(it) }
    }
}

/** 同 [MIGRATION_23_24_STATEMENTS]：public 是为了让主机测试跑同一份 SQL。 */
val MIGRATION_25_26_STATEMENTS: List<String> = listOf(
    "CREATE TABLE IF NOT EXISTS `EXPORT_JOB` (`_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
        "`TARGET_URI` TEXT NOT NULL, `POLICY` INTEGER NOT NULL, `STATE` INTEGER NOT NULL, " +
        "`ITEMS_JSON` TEXT NOT NULL, `CREATED_AT` INTEGER NOT NULL, `UPDATED_AT` INTEGER NOT NULL)",
)

/**
 * 26 → 27：给 `GALLERIES` / `DOWNLOADS` / `PROGRESS` 各加一列 `GID_TEXT`（可空）。
 *
 * 起因：picacg 的 id 是 24 位十六进制（Mongo ObjectId），装不进 `(SITE, GID: Long)` 主键。
 * 方案是「`GID` = 前 15 位十六进制（60 bit），`GID_TEXT` = 完整 id」，主键、外键、进度都不动。
 *
 * 三张表都加，是因为下载条目和阅读进度也要能表达「这一行属于哪本 picacg 书」：
 * - `GALLERIES`：元数据（下载页跳详情要读它）；
 * - `DOWNLOADS`：下载条目（picacg 一本一任务）；
 * - `PROGRESS`：阅读进度（按 (site, gid) 记，完整 id 放 GID_TEXT 便于反查）。
 *
 * E 站旧数据一行不动：新列可空，旧行是 NULL，读取侧 `gidText ?: gid.toString()` 兜底。
 * 只 `ALTER TABLE ADD COLUMN`，不重建表、不碰 FTS、不碰外键。
 */
class Schema26to27 : Migration(26, 27) {
    override fun migrate(connection: SQLiteConnection) {
        MIGRATION_26_27_STATEMENTS.forEach { connection.execSQL(it) }
    }
}

/** 同 [MIGRATION_23_24_STATEMENTS]：public 是为了让主机测试跑同一份 SQL。 */
val MIGRATION_26_27_STATEMENTS: List<String> = listOf(
    "ALTER TABLE `GALLERIES` ADD COLUMN `GID_TEXT` TEXT",
    "ALTER TABLE `DOWNLOADS` ADD COLUMN `GID_TEXT` TEXT",
    "ALTER TABLE `PROGRESS` ADD COLUMN `GID_TEXT` TEXT",
)
