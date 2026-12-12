package com.hippo.ehviewer.db

import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ehviewer.core.database.model.DownloadEntity
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.database.model.DownloadLabel
import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.model.SiteKey
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.search.GalleryKey
import com.hippo.ehviewer.search.LocalMirror
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath
import org.junit.Test
import org.junit.runner.RunWith
import splitties.init.appCtx

/**
 * 数据库导出 / 导入 / 迁移失败的确定性入口。
 *
 * 为什么不走 UI：Advanced 页那三个入口都经过 SAF，`exportDatabase(uri)` 用的是
 * **OpenDocument**（选文件）而不是 OpenDocumentTree（选目录），模拟器上拉起的
 * `documentsui.picker.PickActivity` 里找不到「保存/输文件名」的入口，所以点不出结果。
 * 这里直接调 `EhDB.exportDB` / `EhDB.importDB`，和 UI 走的是同一对函数，只是不过 SAF。
 *
 * 导出落盘位置：`/sdcard/Android/data/<pkg>/files/db-export/`，`adb pull` 直接能拿。
 *
 * ```
 * R=moe.tarsin.ehviewer.pro.debug.test/androidx.test.runner.AndroidJUnitRunner
 * adb shell am instrument -w -e class com.hippo.ehviewer.db.DatabaseHarnessTest#exportDb $R
 * adb shell am instrument -w -e class com.hippo.ehviewer.db.DatabaseHarnessTest#counts $R
 * adb shell am instrument -w -e class com.hippo.ehviewer.db.DatabaseHarnessTest#importDb \
 *   -e path /sdcard/Android/data/<pkg>/files/db-export/backup-xxx.db $R
 * adb shell am instrument -w -e class com.hippo.ehviewer.db.DatabaseHarnessTest#makeFutureDb $R
 * ```
 */
@RunWith(AndroidJUnit4::class)
class DatabaseHarnessTest {
    private val tag = "DB-HARNESS"

    private fun arg(key: String): String? = InstrumentationRegistry.getArguments().getString(key)

    private val outDir: File
        get() = File(appCtx.getExternalFilesDir(null), "db-export").apply { mkdirs() }

    private val tables = listOf(
        "GALLERIES",
        "PROGRESS",
        "DOWNLOAD_LABELS",
        "HISTORY",
        "QUICK_SEARCH",
        "LOCAL_FAVORITES",
        "FILTER",
    )

    private fun readUserVersion(file: File): Int = runCatching {
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { it.version }
    }.getOrDefault(-1)

    private fun readCounts(file: File): Map<String, Int> = runCatching {
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            tables.associateWith { table ->
                runCatching {
                    raw.rawQuery("SELECT COUNT(*) FROM $table", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
                }.getOrDefault(0)
            }
        }
    }.getOrElse {
        Log.w(tag, "readCounts failed on ${file.name}: ${it.message}")
        emptyMap()
    }

    /** 线上库当前状态：schema 版本 + 各表行数。 */
    @Test
    fun counts() = runBlocking<Unit> {
        withContext<Unit>(Dispatchers.IO) {
            // 和 EhDB 里的 DB_NAME 保持一致（那是 private，测试拿不到）
            val dbFile = appCtx.getDatabasePath("eh.db")
            val counts = readCounts(dbFile)
            Log.i(
                tag,
                "COUNTS db=${dbFile.absolutePath} size=${dbFile.length()} " +
                    "userVersion=${readUserVersion(dbFile)} rows=${counts.values.sum()} detail=$counts",
            )
        }
    }

    /** 导出整库快照。`-e name my.db` 可指定文件名。 */
    @Test
    fun exportDb() = runBlocking<Unit> {
        withContext<Unit>(Dispatchers.IO) {
            val target = File(outDir, arg("name") ?: "backup-${System.currentTimeMillis()}.db")
            val version = EhDB.exportDB(target.absolutePath.toPath())
            val counts = readCounts(target)
            Log.i(
                tag,
                "EXPORT ok path=${target.absolutePath} size=${target.length()} " +
                    "userVersion=$version stamped=${readUserVersion(target)} " +
                    "rows=${counts.values.sum()} detail=$counts",
            )
        }
    }

    /** 从备份导入。`-e path <文件>`。导入会关库，之后进程要重开。 */
    @Test
    fun importDb() = runBlocking<Unit> {
        withContext<Unit>(Dispatchers.IO) {
            val path = arg("path") ?: error("需要 -e path <备份文件>")
            val source = File(path)
            check(source.isFile) { "备份文件不存在：$path" }
            val candidate = readCounts(source)
            Log.i(tag, "IMPORT candidate path=$path size=${source.length()} userVersion=${readUserVersion(source)} detail=$candidate")
            val result = EhDB.importDB(source.absolutePath.toPath())
            Log.i(tag, "IMPORT ok schema=${result.schemaVersion} rows=${result.rows} backup=${result.backupPath}")
            Log.i(tag, "IMPORT done: 库已关闭，重启进程后再跑 counts 核对")
        }
    }

    /**
     * 打一张表的内容（最多 50 行），排查「导入后行数对不上」这类问题用。
     *
     * 为什么不拉库回来读：`adb exec-out ... cat` 在 Windows 上会把二进制弄坏（读出来
     * `user_version=0`、没有表），`run-as ... cp` 又被 scoped storage 挡。直接让 App 读最省事。
     *
     * `-e table LOCAL_FAVORITES`
     */
    @Test
    fun dumpTable() = runBlocking<Unit> {
        withContext<Unit>(Dispatchers.IO) {
            val table = arg("table") ?: "LOCAL_FAVORITES"
            // 白名单：表名要拼进 SQL，不校验就等于开了个注入口子
            val allowed = setOf("LOCAL_FAVORITES", "GALLERIES", "PROGRESS", "DOWNLOADS", "HISTORY", "DOWNLOAD_DIRNAME")
            check(table in allowed) { "不支持的表：$table（可用：$allowed）" }
            val dbFile = appCtx.getDatabasePath("eh.db")
            SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
                raw.rawQuery("SELECT * FROM $table", null).use { c ->
                    val cols = c.columnNames
                    Log.i(tag, "TABLE $table rows=${c.count} cols=${cols.joinToString(",")}")
                    var n = 0
                    while (c.moveToNext() && n < 50) {
                        val values = cols.map { col ->
                            val i = c.getColumnIndex(col)
                            if (c.isNull(i)) "NULL" else c.getString(i)?.take(60)
                        }
                        Log.i(tag, "ROW $table #$n " + values.joinToString(" | "))
                        n += 1
                    }
                }
            }
        }
    }

    /**
     * 外键与完整性自检：`PRAGMA foreign_key_check` + `PRAGMA integrity_check`。
     *
     * 迁移验收的判据之一（「四表条数一致、版本到 v27、外键无违规」）。行数对得上但外键悬空，
     * 是孤儿行没被过滤的典型症状——比如 23→24 那次画师子表查错源表，行数一个字不差、外键全炸。
     * 所以这一条必须和行数分开看。
     */
    @Test
    fun foreignCheck() = runBlocking<Unit> {
        withContext<Unit>(Dispatchers.IO) {
            val dbFile = appCtx.getDatabasePath("eh.db")
            SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
                val violations = mutableListOf<String>()
                raw.rawQuery("PRAGMA foreign_key_check", null).use { c ->
                    var n = 0
                    while (c.moveToNext()) {
                        if (n < 20) {
                            violations += (0 until c.columnCount).joinToString("/") { i ->
                                if (c.isNull(i)) "NULL" else c.getString(i)
                            }
                        }
                        n += 1
                    }
                    Log.i(tag, "FKCHECK violations=$n sample=$violations")
                }
                raw.rawQuery("PRAGMA integrity_check", null).use { c ->
                    val msgs = mutableListOf<String>()
                    while (c.moveToNext()) msgs += c.getString(0)
                    Log.i(tag, "INTEGRITY result=${msgs.joinToString(";").take(200)}")
                }
                Log.i(tag, "FKCHECK userVersion=${readUserVersion(dbFile)} size=${dbFile.length()}")
            }
        }
    }

    /**
     * 造一份「来自更新版本」的备份（`user_version=99`），用来验迁移失败的恢复路径。
     *
     * 只改副本，不碰线上库。把它放进 `databases/` 覆盖、再冷启动即可。
     */
    @Test
    fun makeFutureDb() = runBlocking<Unit> {
        withContext<Unit>(Dispatchers.IO) {
            val target = File(outDir, arg("name") ?: "future-99.db")
            EhDB.exportDB(target.absolutePath.toPath())
            SQLiteDatabase.openDatabase(target.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
                raw.execSQL("PRAGMA user_version = 99")
            }
            Log.i(tag, "FUTURE ok path=${target.absolutePath} size=${target.length()} userVersion=${readUserVersion(target)}")
        }
    }

    /**
     * 往库里灌 [count] 本下载记录（只写库，不落真文件），给下载页的规模测试用。
     *
     * ```
     * adb shell am instrument -w -e class com.hippo.ehviewer.db.DatabaseHarnessTest#seedDownloads \
     *   -e count 100 -e label 默认 -e site eh $R
     * ```
     *
     * 筛选矩阵要验「标签 / 画师 / 站点」的交叉，所以 [sites] 和 [labels] 支持逗号分隔的多值，
     * 按序号轮转分布（`-e sites eh,hitomi -e labels 默认,标签A,标签B`）。单值写法保持兼容。
     *
     * 灌完要重启 App：`DownloadManager` 的 `allInfoList` 是进程启动时读一次的。
     */
    @Test
    fun seedDownloads() = runBlocking<Unit> {
        val count = arg("count")?.toIntOrNull() ?: 100
        // 给「指定这一本」留个口子：验搜索结果上的「已下载」标记时，用它给一个真实的 gid 造行
        val singleGid = arg("gid")?.toLongOrNull()
        if (singleGid != null) {
            seedOneDownload(singleGid, arg("site") ?: SiteKey.EH, arg("title") ?: "指定下载 $singleGid")
            Log.i(tag, "SEED one download gid=$singleGid site=${arg("site") ?: SiteKey.EH}")
            return@runBlocking
        }
        val sites = (arg("sites") ?: arg("site") ?: SiteKey.EH).split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val labels = (arg("labels") ?: arg("label") ?: "默认").split(',').map { it.trim() }.filter { it.isNotEmpty() }
        // 下载表的 LABEL 列有外键指向 DownloadLabel，标签必须先存在，否则整条 insert 被拒
        // （报错是 `FOREIGN KEY constraint failed`，看不出跟标签有关）
        val existingLabels = EhDB.getAllDownloadLabelList().map { it.label }.toSet()
        labels.forEachIndexed { index, label ->
            if (label !in existingLabels) {
                EhDB.addDownloadLabel(DownloadLabel(label = label, position = index))
            }
        }
        repeat(count) { i ->
            val gid = 990_000L + i
            val site = sites[i % sites.size]
            val label = labels[i % labels.size]
            val gallery = GalleryEntity(
                gid = gid,
                token = "seed$i",
                title = "规模测试 ${i + 1}",
                titleJpn = null,
                thumbKey = null,
                category = 1,
                posted = null,
                uploader = "画师${i % 7}",
                rating = 4.5f,
                simpleTags = listOf("标签${i % 5}", "标签${i % 3}"),
                pages = 20 + (i % 10),
                simpleLanguage = "CHINESE",
                favoriteSlot = -1,
                site = site,
            )
            EhDB.putGalleryInfo(gallery)
            EhDB.putDownloadInfo(
                DownloadInfo(
                    galleryInfo = gallery,
                    dirname = "seed-$gid",
                    downloadInfo = DownloadEntity(
                        gid = gid,
                        state = DownloadInfo.STATE_FINISH,
                        time = 1_796_600_000_000L + i * 1_000L,
                        label = label,
                        site = site,
                    ),
                ),
            )
        }
        Log.i("DB-HARNESS", "SEED downloads=$count sites=$sites labels=$labels")
    }

    /** 给一个指定 (site, gid) 造一条「已下载」记录（只写库，盘上没有文件）。 */
    private suspend fun seedOneDownload(gid: Long, site: String, title: String) {
        val existing = EhDB.getAllDownloadLabelList().map { it.label }.toSet()
        if ("默认" !in existing) EhDB.addDownloadLabel(DownloadLabel(label = "默认", position = 0))
        val gallery = GalleryEntity(
            gid = gid,
            token = "one$gid",
            title = title,
            titleJpn = null,
            thumbKey = null,
            category = 1,
            posted = null,
            uploader = null,
            rating = 4.0f,
            simpleTags = null,
            pages = 12,
            simpleLanguage = null,
            favoriteSlot = -2,
            site = site,
        )
        EhDB.putGalleryInfo(gallery)
        EhDB.putDownloadInfo(
            DownloadInfo(
                galleryInfo = gallery,
                dirname = "one-$gid",
                downloadInfo = DownloadEntity(
                    gid = gid,
                    state = DownloadInfo.STATE_FINISH,
                    time = System.currentTimeMillis(),
                    label = "默认",
                    site = site,
                ),
            ),
        )
    }

    /** 六个源各灌一本本地收藏（gid 995000+i），给「全部收藏」合并页的回归用。 */
    @Test
    fun seedFavorites() = runBlocking<Unit> {
        val sites = listOf(SiteKey.EH, SiteKey.NHENTAI, SiteKey.JM, SiteKey.HITOMI, SiteKey.HTMANGA, SiteKey.PICACG)
        sites.forEachIndexed { i, site ->
            val gid = 995_000L + i
            val gallery = GalleryEntity(
                gid = gid,
                token = "fav$i",
                title = "收藏回归 ${i + 1}·$site",
                titleJpn = null,
                thumbKey = null,
                category = 1,
                posted = null,
                uploader = "画师$i",
                rating = 4.0f,
                simpleTags = listOf("标签$i"),
                pages = 10 + i,
                simpleLanguage = "CHINESE",
                favoriteSlot = -2,
                site = site,
            )
            EhDB.putGalleryInfo(gallery)
            EhDB.putLocalFavorites(gallery)
        }
        Log.i(tag, "SEED favorites=${sites.size} sites=$sites")
    }

    /** 六个源各灌一条历史（gid 996000+i），给「历史」合并页的回归用。 */
    @Test
    fun seedHistory() = runBlocking<Unit> {
        val sites = listOf(SiteKey.EH, SiteKey.NHENTAI, SiteKey.JM, SiteKey.HITOMI, SiteKey.HTMANGA, SiteKey.PICACG)
        sites.forEachIndexed { i, site ->
            val gid = 996_000L + i
            val gallery = GalleryEntity(
                gid = gid,
                token = "his$i",
                title = "历史回归 ${i + 1}·$site",
                titleJpn = null,
                thumbKey = null,
                category = 1,
                posted = null,
                uploader = "画师$i",
                rating = 3.5f,
                simpleTags = null,
                pages = 20 + i,
                simpleLanguage = "CHINESE",
                favoriteSlot = -2,
                site = site,
            )
            EhDB.putHistoryInfo(gallery)
        }
        Log.i(tag, "SEED history=${sites.size} sites=$sites")
    }

    /** 临时排查：把 LOCAL_FAVORITES / DOWNLOADS 的真实内容和同一条 SQL 的结果都打出来。 */
    @Test
    fun probeLocalMirror() = runBlocking<Unit> {
        val dbFile = appCtx.getDatabasePath("eh.db")
        SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
            raw.rawQuery("SELECT SITE, GID FROM LOCAL_FAVORITES ORDER BY SITE", null).use { c ->
                while (c.moveToNext()) Log.i(tag, "PROBE fav ${c.getString(0)}:${c.getLong(1)}")
            }
            raw.rawQuery("SELECT COUNT(*) FROM DOWNLOADS", null).use { c ->
                if (c.moveToFirst()) Log.i(tag, "PROBE downloads=${c.getInt(0)}")
            }
            raw.rawQuery("SELECT GID FROM LOCAL_FAVORITES WHERE SITE = 'eh' AND GID IN (995000)", null).use { c ->
                Log.i(tag, "PROBE raw_sql rows=${c.count}")
            }
        }
        Log.i(tag, "PROBE ehdb_fav=" + EhDB.localFavoriteGids(SiteKey.EH, listOf(995_000, 996_000)))
        Log.i(tag, "PROBE ehdb_dl=" + EhDB.downloadedGids(SiteKey.EH, listOf(990_000, 990_001)))
        val rows = EhDB.unifiedHistoryRows(50)
        Log.i(tag, "PROBE unified_history rows=" + rows.size + " sites=" + rows.map { it.site }.distinct())
    }

    /**
     * 真机上验 [LocalMirror] 走 Room 的那条路（hostTest 只能用 JDBC 验 SQL，验不了 `db.query` 取列）。
     *
     * 前置：先跑 [seedFavorites]（gid 995000..995005）与 [seedDownloads]（gid 990000..）。
     */
    @Test
    fun localMirror() = runBlocking<Unit> {
        val keys = listOf(
            GalleryKey(SiteKey.EH, 995_000),
            GalleryKey(SiteKey.NHENTAI, 995_001),
            GalleryKey(SiteKey.EH, 990_000), // 只有下载、没收藏
            GalleryKey(SiteKey.HITOMI, 990_001),
            GalleryKey(SiteKey.EH, 123_456_789), // 库里没有
        )
        val result = LocalMirror.lookup(keys)
        result.forEach { (key, state) ->
            Log.i(tag, "MIRROR ${key.text} favorited=${state.favorited} downloaded=${state.downloaded}")
        }
    }

    /** 清掉 [seedDownloads] 灌的数据（同一段 gid 区间）。 */
    @Test
    fun clearSeeded() = runBlocking<Unit> {
        val count = arg("count")?.toIntOrNull() ?: 100
        val range = 990_000L until (990_000L + count)
        val seeded = EhDB.getAllDownloadInfo().filter { it.gid in range }
        EhDB.removeDownloadInfo(seeded)
        Log.i("DB-HARNESS", "CLEAR seeded=${seeded.size}")
    }
}
