/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hippo.ehviewer

import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import androidx.room.execSQL
import androidx.room.immediateTransaction
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteStatement
import arrow.fx.coroutines.resource
import arrow.fx.coroutines.resourceScope
import com.ehviewer.core.data.model.asEntity
import com.ehviewer.core.data.model.mergedGidText
import com.ehviewer.core.database.DbImportGuard
import com.ehviewer.core.database.EhDatabase
import com.ehviewer.core.database.Schema17to18
import com.ehviewer.core.database.Schema23to24
import com.ehviewer.core.database.Schema24to25
import com.ehviewer.core.database.Schema25to26
import com.ehviewer.core.database.Schema26to27
import com.ehviewer.core.database.getDatabasePath
import com.ehviewer.core.database.model.DownloadArtist
import com.ehviewer.core.database.model.DownloadDirname
import com.ehviewer.core.database.model.DownloadEntity
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.database.model.DownloadLabel
import com.ehviewer.core.database.model.ExportJobEntity
import com.ehviewer.core.database.model.Filter
import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.database.model.HistoryInfo
import com.ehviewer.core.database.model.LocalFavoriteInfo
import com.ehviewer.core.database.model.ProgressInfo
import com.ehviewer.core.database.model.QuickSearch
import com.ehviewer.core.database.roomDb
import com.ehviewer.core.files.SystemFileSystem
import com.ehviewer.core.files.delete
import com.ehviewer.core.files.sendTo
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.history.EH_HISTORY_SQL
import com.hippo.ehviewer.history.UnifiedHistoryRow
import com.hippo.ehviewer.search.DOWNLOADED_GIDS_SQL
import com.hippo.ehviewer.search.LOCAL_FAVORITE_GIDS_SQL
import com.hippo.ehviewer.search.countsAsDownloaded
import com.hippo.ehviewer.search.inPlaceholders
import com.hippo.ehviewer.util.AppLog
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okio.Path
import okio.Path.Companion.toPath
import splitties.init.appCtx

/** 批量查询一次最多带多少个 gid：SQLite 老版本一条语句最多 999 个参数，留出余量。 */
private const val GID_QUERY_CHUNK = 500

/** 批量查询的一行：gid，必要时带下载状态（收藏表没有这列，给 0）。 */
private data class GidRow(val gid: Long, val state: Int)

/**
 * 读可空文本列。
 *
 * androidx.sqlite 的 `getText` **不接受 NULL**（会抛 `NullPointerException: getString(...) must not be null`），
 * 和 Android 老 Cursor 的 `getString` 行为不一样——LEFT JOIN 出来的 `TITLE` / `TOKEN` / `GID_TEXT`
 * 完全可能是 NULL，必须先用 `isNull` 挡一下。
 */
private fun SQLiteStatement.textOrNull(index: Int): String? = if (isNull(index)) null else getText(index)

object EhDB {
    private const val DB_NAME = "eh.db"

    /** 迁移前的备份目录（filesDir 下，不占用户可见空间）。 */
    private const val BACKUP_DIR = "migration-backup"

    /**
     * 本 App 支持的 schema 版本。
     *
     * 跟 `EhDatabase.version` 必须同步改；启动成功后会拿真实版本比一次，不一致就报错日志，
     * 免得改版本号时漏了这一处、导出的库被自己判成「来自更新版本」。
     */
    internal const val SCHEMA_VERSION = 27

    /** 迁移失败时尽力做出的一份单文件副本，用户可以从设置页导出后导回来。 */
    const val RECOVERED_DB = "recovered.db"

    private val db: EhDatabase by lazy { openDatabase() }

    /**
     * 迁移失败时的现场。
     *
     * 不做「失败就崩在启动页」：先尽力把旧库整份备份，再把无法升级的库文件挪进备份目录、
     * 用空库顶上。这样 App 还能启动，用户可以在「高级设置 → 导入数据库」里把备份导回来，
     * 日志里也能看到真正的原因。真丢了数据也不是无解——备份就在底下。
     */
    @Volatile
    var migrationFailure: MigrationFailure? = null
        private set

    data class MigrationFailure(val message: String, val backupDir: String)

    private fun openDatabase(): EhDatabase {
        val backup = backupBeforeMigration()
        return try {
            val opened = openMigrated()
            // 自检：常量跟真实版本对不上，说明改版本号时漏了这一处（导出/导入的版本闸门会跟着错）
            val actual = runCatching { opened.openHelper.readableDatabase.version }.getOrDefault(-1)
            when {
                actual < 0 -> logcat(TAG) { "schema 版本读取不可用，按常量 $SCHEMA_VERSION 处理" }
                actual != SCHEMA_VERSION -> logcat(TAG) { "Schema version mismatch: db=$actual, EhDB.SCHEMA_VERSION=$SCHEMA_VERSION" }
            }
            opened
        } catch (t: Throwable) {
            val dir = quarantineUnmigratableDatabase(t, backup)
            migrationFailure = MigrationFailure(
                message = t.message ?: t.javaClass.simpleName,
                backupDir = dir,
            )
            logcat(TAG) { "Database migration failed: ${t.message}; backup at $dir" }
            val fresh = openMigrated()
            // 空库也要把版本常量对齐（Room 会按 @Database(version) 建表）
            logcat(TAG) { "Continuing with a fresh database; recover the old one from the backup above" }
            fresh
        }
    }

    /**
     * 建实例并**真正打开一次**。
     *
     * Room 的迁移是懒的：`databaseBuilder().build()` 不碰文件，迁移要等第一次真正取连接才跑。
     * 以前直接 `build()` 就 return，迁移异常落到第一个业务查询上，`catch` 根本接不住——
     * 用户看到的是启动就崩，备份/隔离/空库顶上那套从来没执行过。
     *
     * 主线程不做这一下（Room 自己也禁止主线程写入），留给原来的懒行为，避免把
     * 「主线程访问」误判成「迁移失败」去隔离一个没问题的库。
     */
    private fun openMigrated(): EhDatabase {
        val opened = roomDb<EhDatabase>(DB_NAME) {
            addMigrations(Schema17to18(), Schema23to24(), Schema24to25(), Schema25to26(), Schema26to27())
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runBlocking { opened.useWriterConnection { writer -> writer.immediateTransaction { } } }
        }
        return opened
    }

    /**
     * 迁移前把当前库整份拷走。
     *
     * 顺序很重要：先 `PRAGMA wal_checkpoint(FULL)` 把 WAL 里的新数据并回主文件，再拷 `.db`，
     * 否则备份出来的是「少最后一截」的库。拷不动就跳过——备份失败不能挡住 App 启动。
     */
    private fun backupBeforeMigration(): String? {
        val dbFile = getDatabasePath(DB_NAME).toFile()
        if (!dbFile.exists()) return null
        val version = readUserVersion(dbFile)
        // 只有「确实需要升级」才备份：最新版本、空库都不折腾。
        // 以前写死 > 23 才跳过，等于 24/25/26 的库升级失败时没有迁移前备份（只能靠 quarantine 的现场）
        if (version < 1 || version >= SCHEMA_VERSION) return null
        return runCatching {
            checkpointWal(dbFile)
            val root = File(appCtx.filesDir, BACKUP_DIR)
            if (!root.isDirectory) root.mkdirs()
            val target = File(root, "v$version-${System.currentTimeMillis()}")
            if (!target.isDirectory) target.mkdirs()
            dbFile.copyTo(File(target, DB_NAME), overwrite = true)
            // WAL/SHM 一起拷：恢复时三个文件要在同一个目录里，单拷主文件会丢最后几次提交
            File("${dbFile.path}-wal").takeIf { it.exists() }?.copyTo(File(target, "$DB_NAME-wal"), overwrite = true)
            File("${dbFile.path}-shm").takeIf { it.exists() }?.copyTo(File(target, "$DB_NAME-shm"), overwrite = true)
            // 只留最近两份，别把用户存储吃满
            root.listFiles()?.sortedByDescending { it.name }?.drop(2)?.forEach { it.deleteRecursively() }
            target.absolutePath
        }.onFailure {
            logcat(TAG) { "Pre-migration backup failed: ${it.message}" }
        }.getOrNull()
    }

    private fun readUserVersion(dbFile: File): Int = runCatching {
        SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("PRAGMA user_version", null).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
        }
    }.getOrDefault(0)

    private fun checkpointWal(dbFile: File) {
        runCatching {
            SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { it.moveToFirst() }
            }
        }.onFailure { logcat(TAG) { "wal_checkpoint failed: ${it.message}" } }
    }

    /** 把升级不了的库挪进备份目录（保留现场），返回目录路径。 */
    private fun quarantineUnmigratableDatabase(t: Throwable, backup: String?): String {
        val dir = backup?.let(::File) ?: File(appCtx.filesDir, BACKUP_DIR).apply { mkdirs() }
        val stamp = File(dir, "failed-${System.currentTimeMillis()}")
        return runCatching {
            stamp.mkdirs()
            val dbFile = getDatabasePath(DB_NAME).toFile()
            val moved = File(stamp, DB_NAME)
            dbFile.takeIf { it.exists() }?.renameTo(moved)
            File("${dbFile.path}-wal").takeIf { it.exists() }?.renameTo(File(stamp, "$DB_NAME-wal"))
            File("${dbFile.path}-shm").takeIf { it.exists() }?.renameTo(File(stamp, "$DB_NAME-shm"))
            // 再尽力做一份「单文件、带 user_version」的副本：设置页可以用 SAF 把它导出后导回来。
            // 原库坏到 VACUUM 都做不出来时就跳过，原始 db/wal/shm 仍在目录里。
            runCatching {
                val recovered = File(stamp, RECOVERED_DB)
                SQLiteDatabase.openDatabase(moved.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
                    raw.execSQL("VACUUM INTO '${recovered.absolutePath.replace("'", "''")}'")
                }
                recovered.length()
            }.onFailure { logcat(TAG) { "recovered.db failed: ${it.message}" } }
            stamp.absolutePath
        }.getOrElse {
            logcat(TAG) { "Quarantine failed: ${it.message}; original due to ${t.message}" }
            dir.absolutePath
        }
    }

    private const val TAG = "EhDB"

    /**
     * 写画廊元数据。
     *
     * `LOCAL_FAVORITED` 是本地收藏的镜像列，而网络列表拿回来的快照永远带 `false`——
     * 直接 upsert 会把已有的本地收藏标记抹掉。所以写之前把库里那一列读回来盖上。
     */
    suspend fun putGalleryInfo(galleryInfo: GalleryEntity) {
        val dao = db.galleryDao()
        dao.load(galleryInfo.site, galleryInfo.gid)?.let { existing ->
            galleryInfo.localFavorited = existing.localFavorited
            // 快照不带 gidText（历史/收藏/同步的旧 payload），不能把库里 picacg 的完整 id 洗成 NULL
            galleryInfo.gidText = mergedGidText(galleryInfo.gidText, existing.gidText)
        }
        dao.upsert(galleryInfo)
    }

    private suspend fun deleteGalleryInfo(galleryInfo: GalleryEntity) {
        runCatching { db.galleryDao().delete(galleryInfo) }
    }

    /**
     * 仅 androidTest：改一本的标题，用来在设备上造「两台设备改了同一本」的并发场景。
     *
     * 走 DAO / 同一个 Room 连接池。**不要**为了测试另开一个 Room 实例——同一进程里两个实例
     * 会互相看到对方的数据，读出来的东西不可信（§5.6 就是被这个坑住的）。
     *
     * @return 实际更新的行数
     */
    @androidx.annotation.VisibleForTesting
    internal suspend fun testSetGalleryTitle(site: String, gid: Long, title: String): Int {
        val dao = db.galleryDao()
        val entity = dao.load(site, gid) ?: return 0
        entity.title = title
        dao.upsert(entity)
        return 1
    }

    /**
     * 仅 androidTest：读一本的当前值（同步落库之后「我这台最终读到什么」）。
     *
     * @return `title|category|pages|favSlot|localFav`，不存在返回 null
     */
    @androidx.annotation.VisibleForTesting
    internal suspend fun testReadGallery(site: String, gid: Long): String? {
        val e = db.galleryDao().load(site, gid) ?: return null
        return "${e.title}|${e.category}|${e.pages}|${e.favoriteSlot}|${e.localFavorited}"
    }

    /**
     * 仅 androidTest：灌 N 本「确定存在」的书，各带一条本地收藏。
     *
     * 为什么需要：S01「首同步有推送」断言 `pushed > 0`。这件事**依赖设备上刚好有数据**——
     * 本地模拟器上有 113 条历史/收藏所以过，CI 上是全新安装的空库，推出来是 0 条，
     * 于是 S01 连带 S06 一起红（`pushed=0 / maxSeq=0 / 远端日志 0 字节`）。
     * 那是环境依赖，不是断言写错了；补一个确定性的前置，让脚本在任何干净设备上都能跑。
     *
     * 写两张表：`GALLERIES`（书本身）+ `LOCAL_FAVORITES`（收藏，同步真正要推的东西）。
     *
     * @return 实际写入的条数
     */
    @androidx.annotation.VisibleForTesting
    internal suspend fun testSeedGalleries(count: Int, site: String, gidBase: Long): Int {
        val dao = db.galleryDao()
        repeat(count) { i ->
            val gid = gidBase + i
            dao.upsert(
                GalleryEntity(
                    gid = gid,
                    token = "seed-$gid",
                    title = "e2e-$gid",
                    titleJpn = null,
                    thumbKey = "seed-thumb-$gid",
                    category = 1,
                    posted = "2026-01-01",
                    uploader = "seed",
                    rating = 4f,
                    simpleTags = listOf("language:chinese"),
                    pages = 10 + i,
                    simpleLanguage = "ZH",
                    favoriteSlot = -2,
                    site = site,
                ),
            )
            db.localFavoritesDao().upsert(LocalFavoriteInfo(site = site, gid = gid, time = 1_000L + i))
        }
        return count
    }

    suspend fun updateGalleryInfo(galleryInfoList: List<GalleryEntity>) {
        val dao = db.galleryDao()
        galleryInfoList.forEach { galleryInfo ->
            dao.load(galleryInfo.site, galleryInfo.gid)?.let { existing ->
                galleryInfo.localFavorited = existing.localFavorited
            }
        }
        dao.update(galleryInfoList)
    }

    suspend fun updateGalleryPageCount(site: String, gid: Long, pages: Int) = db.galleryDao().updatePageCount(site, gid, pages)

    fun getReadProgressFlow(site: String, gid: Long) = db.progressDao().getPageFlow(site, gid)
    suspend fun getReadProgress(site: String, gid: Long) = db.progressDao().getPage(site, gid)
    suspend fun putReadProgress(site: String, gid: Long, page: Int) = db.progressDao().upsert(ProgressInfo(site = site, gid = gid, page = page))
    suspend fun clearProgressInfo() = db.progressDao().deleteAll()

    suspend fun getAllDownloadInfo() = db.loadDownloadInfo().onEach { it.settleTransientState() }

    suspend fun updateDownloadInfo(downloadInfo: Collection<DownloadInfo>) {
        val dao = db.downloadsDao()
        dao.update(downloadInfo.map(DownloadInfo::downloadInfo))
    }

    suspend fun updateDownloadStates(downloads: List<DownloadEntity>) {
        if (downloads.isNotEmpty()) db.downloadsDao().update(downloads)
    }

    suspend fun putDownloadInfo(downloadInfo: DownloadInfo) {
        putGalleryInfo(downloadInfo.galleryInfo)
        try {
            db.downloadsDao().upsert(downloadInfo.downloadInfo)
        } catch (e: Exception) {
            // `DOWNLOADS` 有两条外键，但 SQLite 对两条报的是**同一句话**
            // `FOREIGN KEY constraint failed`，看不出是哪条：
            //   LABEL        → DOWNLOAD_LABELS  标签不在标签列表里
            //   (SITE, GID)  → GALLERIES        书不在库里
            // 书虫灌多站点 + 多标签数据时就踩在这里，第一反应怀疑成了主键。
            // 只做诊断、不自动补标签：悄悄建一个没人点过的标签会污染标签列表，
            // 而且真出问题时反而看不出是哪条数据坏了。给一句能定位的错更好。
            val label = downloadInfo.label
            val hint = if (!label.isNullOrEmpty() && getAllDownloadLabelList().none { it.label == label }) {
                "下载记录的标签「$label」不在标签列表里（写下载行之前先建标签）"
            } else {
                "下载记录的所属画廊 (${downloadInfo.site}:${downloadInfo.gid}) 不在库中"
            }
            throw IllegalStateException("$hint。原始错误：${e.message}", e)
        }
    }

    suspend fun importDownloadWithArtists(info: DownloadInfo) = db.importDownloadWithArtists(info)

    suspend fun removeDownloadInfo(downloadInfo: DownloadInfo) {
        val dao = db.downloadsDao()
        dao.delete(downloadInfo.downloadInfo)
        deleteGalleryInfo(downloadInfo.galleryInfo)
    }

    suspend fun randomLocalFav(site: String) = db.localFavoritesDao().random(site)

    suspend fun removeDownloadInfo(downloadInfo: List<DownloadInfo>) {
        if (downloadInfo.isEmpty()) return
        db.downloadsDao().delete(downloadInfo.map(DownloadInfo::downloadInfo))
        downloadInfo.forEach { deleteGalleryInfo(it.galleryInfo) }
    }

    suspend fun getDownloadDirname(site: String, gid: Long): String? {
        val dao = db.downloadDirnameDao()
        val raw = dao.load(site, gid)
        return raw?.dirname
    }

    suspend fun putDownloadDirname(site: String, gid: Long, dirname: String) {
        val dao = db.downloadDirnameDao()
        dao.upsert(DownloadDirname(site = site, gid = gid, dirname = dirname))
    }

    suspend fun removeDownloadDirname(site: String, gid: Long) {
        val dao = db.downloadDirnameDao()
        dao.deleteByKey(site, gid)
    }

    private suspend fun importDownloadDirname(downloadDirnameList: List<DownloadDirname>) {
        val dao = db.downloadDirnameDao()
        dao.insertOrIgnore(downloadDirnameList)
    }

    val downloadsCountByLabel
        get() = db.downloadsDao().countByLabel()

    val downloadsCountByArtist
        get() = db.downloadsDao().countByArtist()

    suspend fun getAllDownloadLabelList() = db.downloadLabelDao().list()

    suspend fun addDownloadLabel(raw: DownloadLabel): DownloadLabel {
        // Reset id
        raw.id = null
        val dao = db.downloadLabelDao()
        raw.id = dao.insert(raw)
        return raw
    }

    suspend fun updateDownloadLabel(raw: DownloadLabel) {
        val dao = db.downloadLabelDao()
        dao.update(raw)
    }

    suspend fun updateDownloadLabel(downloadLabels: List<DownloadLabel>) {
        val dao = db.downloadLabelDao()
        dao.update(downloadLabels)
    }

    suspend fun removeDownloadLabel(raw: DownloadLabel) {
        val dao = db.downloadLabelDao()
        dao.delete(raw)
        dao.fill(raw.position)
    }

    suspend fun searchDownloadLabel(keyword: String, limit: Int) = db.downloadLabelDao().search("%$keyword%", limit)

    suspend fun putDownloadArtist(site: String, gid: Long, artists: List<DownloadArtist>) {
        if (artists.isNotEmpty()) {
            val dao = db.downloadArtistDao()
            dao.deleteByGid(site, gid)
            dao.insertOrIgnore(artists)
        }
    }

    suspend fun removeLocalFavorites(galleryInfo: GalleryInfo) {
        db.localFavoritesDao().deleteByKey(galleryInfo.site, galleryInfo.gid)
        db.galleryDao().markLocalFavorited(galleryInfo.site, galleryInfo.gid, false)
        galleryInfo.localFavorited = false
        deleteGalleryInfo(galleryInfo.asEntity())
    }

    suspend fun removeLocalFavorites(galleryInfoList: Collection<GalleryInfo>) {
        galleryInfoList.forEach {
            removeLocalFavorites(it)
        }
    }

    suspend fun containLocalFavorites(site: String, gid: Long): Boolean {
        val dao = db.localFavoritesDao()
        return dao.contains(site, gid)
    }

    /**
     * 收藏双写用：本地收藏按时间倒序分页（只读）。
     *
     * EH 的「站内收藏」就是这张表，`SourceFavorites` 的 EH 实现直接读它，
     * 所以这里不新开表、不改结构，只把「按站点取一页 GALLERIES 行」这件事收在一处。
     * `offset` / `limit` 由调用方算（页码换算不属于数据层）。
     */
    suspend fun localFavoritesPage(site: String, limit: Int, offset: Int): List<GalleryEntity> {
        if (limit <= 0) return emptyList()
        val rows = db.localFavoritesDao().list()
            .filter { it.site == site }
            .sortedByDescending { it.time }
            .drop(offset)
            .take(limit)
        if (rows.isEmpty()) return emptyList()
        val byGid = db.galleryDao().listByGids(site, rows.map { it.gid }).associateBy { it.gid }
        // 按收藏时间排序，而不是按 DAO 返回顺序
        return rows.mapNotNull { byGid[it.gid] }
    }

    /** picacg 的完整 id 存在 `GALLERIES.GID_TEXT`；调用方没带 `extra` 时用它兜底。 */
    suspend fun gidTextOf(site: String, gid: Long): String? = db.galleryDao().loadGidText(site, gid)

    /**
     * 收藏双写：任意源的书也在本机留一份收藏。
     *
     * 站内收藏由各源自己的接口负责（nhentai/picacg/禁漫/Room FAVORITES），
     * 这里只保证「本机有一份」——站内掉了本地还在，合并收藏页也才有东西可列。
     */
    suspend fun mirrorLocalFavorite(
        site: String,
        gid: Long,
        gidText: String?,
        title: String,
        thumbKey: String?,
    ) {
        val dao = db.galleryDao()
        val existing = dao.load(site, gid)
        if (existing == null) {
            val entity = GalleryEntity(
                gid = gid,
                token = "",
                title = title,
                titleJpn = null,
                thumbKey = thumbKey,
                category = 0,
                posted = null,
                uploader = null,
                rating = 0f,
                simpleTags = null,
                pages = 0,
                simpleLanguage = null,
                favoriteSlot = -2,
                site = site,
            )
            entity.gidText = gidText
            dao.insertOrIgnore(listOf(entity))
        }
        db.localFavoritesDao().upsert(LocalFavoriteInfo(site = site, gid = gid))
        dao.markLocalFavorited(site, gid, true)
    }

    /** 取消收藏时的本地镜像清理：只动本地，站内由调用方先处理。 */
    suspend fun unmirrorLocalFavorite(site: String, gid: Long) {
        db.localFavoritesDao().deleteByKey(site, gid)
        db.galleryDao().markLocalFavorited(site, gid, false)
    }

    /**
     * 合并收藏页用：本地收藏全站条目，按收藏时间倒序。
     *
     * 按站点分组批量取（别逐条 load，那是 N+1），再按时间排回去。
     */
    suspend fun localFavoritesAll(): List<GalleryEntity> {
        val rows = db.localFavoritesDao().list()
        if (rows.isEmpty()) return emptyList()
        val byKey = rows.groupBy { it.site }.flatMap { (site, list) ->
            val entities = db.galleryDao().listByGids(site, list.map { it.gid }).associateBy { it.gid }
            list.mapNotNull { row -> entities[row.gid]?.let { row.time to it } }
        }
        return byKey.sortedByDescending { it.first }.map { it.second }
    }

    suspend fun putLocalFavorites(galleryInfo: GalleryInfo) {
        putGalleryInfo(galleryInfo.asEntity())
        db.localFavoritesDao().upsert(LocalFavoriteInfo(site = galleryInfo.site, gid = galleryInfo.gid))
        db.galleryDao().markLocalFavorited(galleryInfo.site, galleryInfo.gid, true)
        galleryInfo.localFavorited = true
    }

    suspend fun putLocalFavorites(galleryInfoList: Collection<GalleryInfo>) {
        galleryInfoList.forEach {
            putLocalFavorites(it)
        }
    }

    private suspend fun importLocalFavorites(localFavorites: List<LocalFavoriteInfo>) {
        db.localFavoritesDao().insertOrIgnore(localFavorites)
        localFavorites.forEach { db.galleryDao().markLocalFavorited(it.site, it.gid, true) }
    }

    suspend fun getAllQuickSearch() = db.quickSearchDao().list()

    suspend fun insertQuickSearch(quickSearch: QuickSearch) {
        val dao = db.quickSearchDao()
        quickSearch.id = dao.insert(quickSearch)
    }

    private suspend fun importQuickSearch(quickSearchList: List<QuickSearch>) {
        val dao = db.quickSearchDao()
        dao.insert(quickSearchList)
    }

    suspend fun deleteQuickSearch(quickSearch: QuickSearch) {
        val dao = db.quickSearchDao()
        dao.delete(quickSearch)
        dao.fill(quickSearch.position)
    }

    suspend fun updateQuickSearch(quickSearchList: List<QuickSearch>) {
        val dao = db.quickSearchDao()
        dao.update(quickSearchList)
    }

    fun historyLazyList(site: String) = db.historyDao().joinListLazy(site)

    /**
     * 批量查「这些 gid 里哪些在本机收藏里」。只读，给跨源搜索结果的标记用。
     *
     * 为什么按站点分批查而不是一次全表扫：搜索结果一页就几十条，分批 `IN` 走的是
     * `(SITE, GID)` 复合主键的索引；全表扫在收藏上千条时反而更慢。
     * 返回的是**命中集合**，调用方拿不到的就是没收藏。
     */
    suspend fun localFavoriteGids(site: String, gids: List<Long>): Set<Long> = withContext(Dispatchers.IO) {
        if (gids.isEmpty()) return@withContext emptySet()
        gids.chunked(GID_QUERY_CHUNK).flatMapTo(mutableSetOf()) { chunk ->
            queryGidRows(LOCAL_FAVORITE_GIDS_SQL, site, chunk, readState = false).mapTo(mutableSetOf()) { it.gid }
        }
    }

    /**
     * 批量查「这些 gid 里哪些已经下载过」。
     *
     * 下载失败会留下 `STATE_INVALID` 的记录，那种不算「已下载」（点进去是空的）；
     * 判定口径在 [countsAsDownloaded]，和下载页显示的状态用同一个常量。
     */
    suspend fun downloadedGids(site: String, gids: List<Long>): Set<Long> = withContext(Dispatchers.IO) {
        if (gids.isEmpty()) return@withContext emptySet()
        gids.chunked(GID_QUERY_CHUNK).flatMapTo(mutableSetOf()) { chunk ->
            queryGidRows(DOWNLOADED_GIDS_SQL, site, chunk, readState = true)
                .filter { countsAsDownloaded(it.state) }
                .mapTo(mutableSetOf()) { it.gid }
        }
    }

    /**
     * 跑一条 `SELECT GID[, STATE] ... WHERE SITE = ? AND GID IN (?,?,…)`。
     *
     * 用 KMP 的 `useReaderConnection`，不走 `db.query`——本项目 Room 是
     * `setDriver(AndroidSQLiteDriver())` 建的，`db.query(sql, args)` 在真机上会抛
     * "Cannot return a SupportSQLiteOpenHelper since no ... Factory was configured"。
     * 没有 STATE 列的那条（收藏）返回 state = 0，调用方不用管。
     */
    private suspend fun queryGidRows(
        sqlPrefix: String,
        site: String,
        gids: List<Long>,
        readState: Boolean,
    ): List<GidRow> {
        val sql = sqlPrefix + inPlaceholders(gids.size) + ")"
        return db.useReaderConnection { tx ->
            tx.usePrepared(sql) { stmt ->
                stmt.bindText(1, site)
                gids.forEachIndexed { index, gid -> stmt.bindLong(index + 2, gid) }
                buildList {
                    while (stmt.step()) {
                        add(GidRow(gid = stmt.getLong(0), state = if (readState) stmt.getLong(1).toInt() else 0))
                    }
                }
            }
        }
    }

    /**
     * 统一历史（只读聚合）用的一次性查询：`HISTORY + GALLERIES + PROGRESS` 一次 JOIN 取回。
     *
     * 为什么不走 DAO：要的列跨三张表，Room 的 `@Relation` 只支持单列关联，多站点同 gid
     * 会配错（和 `loadDownloadInfo` 一个原因）。这里直接跑 [EH_HISTORY_SQL]，
     * 那条 SQL 在 hostTest 里用同一个常量在真实 SQLite 夹具上验过。
     *
     * 只读，不改表结构；合并页分页靠 [limit]，调用方按 `offset + limit` 要。
     */
    suspend fun unifiedHistoryRows(limit: Int): List<UnifiedHistoryRow> = withContext(Dispatchers.IO) {
        // 注意：这里必须走 KMP 的 SQLiteConnection（useReaderConnection），
        // 不能用 `db.query(sql, args)` —— 那个重载要 SupportSQLiteOpenHelper，
        // 而本项目的 Room 是 setDriver(AndroidSQLiteDriver()) 建的，真机上会抛
        // "Cannot return a SupportSQLiteOpenHelper since no ... Factory was configured"。
        db.useReaderConnection { tx ->
            tx.usePrepared(EH_HISTORY_SQL) { stmt ->
                stmt.bindLong(1, limit.toLong())
                buildList {
                    while (stmt.step()) {
                        add(
                            UnifiedHistoryRow(
                                // 读列是 0 基（androidx.sqlite 的口径），绑参数才是 1 基——这里别搞反
                                site = stmt.textOrNull(0) ?: SiteKey.EH,
                                gid = stmt.getLong(1),
                                time = stmt.getLong(2),
                                page = stmt.getLong(3).toInt(),
                                pages = stmt.getLong(4).toInt(),
                                title = stmt.textOrNull(5),
                                token = stmt.textOrNull(6),
                                thumb = stmt.textOrNull(7),
                                gidText = stmt.textOrNull(8),
                            ),
                        )
                    }
                }
            }
        }
    }

    fun searchHistory(site: String, keyword: String) = db.historyDao().joinListLazy(site, gallerySearchExpression(keyword))

    fun localFavLazyList(site: String) = db.localFavoritesDao().joinListLazy(site)

    /** 本地收藏总数；[site] 为 null 时统计所有站点。 */
    fun localFavCount(site: String? = null): Flow<Int> = if (site == null) {
        db.localFavoritesDao().count()
    } else {
        db.localFavoritesDao().count(site)
    }

    fun searchLocalFav(site: String, keyword: String) = db.localFavoritesDao().joinListLazy(site, gallerySearchExpression(keyword))

    suspend fun putHistoryInfo(galleryInfo: GalleryInfo) {
        putGalleryInfo(galleryInfo.asEntity())
        db.historyDao().upsert(HistoryInfo(site = galleryInfo.site, gid = galleryInfo.gid))
    }

    suspend fun updateFavoriteSlot(site: String, gid: Long, slot: Int) {
        val dao = db.galleryDao()
        dao.load(site, gid)?.let {
            it.favoriteSlot = slot
            dao.update(it)
        }
    }

    private suspend fun importHistoryInfo(historyInfoList: List<HistoryInfo>) {
        val dao = db.historyDao()
        dao.insertOrIgnore(historyInfoList)
    }

    suspend fun deleteHistoryInfo(galleryInfo: GalleryEntity) {
        val dao = db.historyDao()
        dao.deleteByKey(galleryInfo.site, galleryInfo.gid)
        deleteGalleryInfo(galleryInfo)
    }

    suspend fun clearHistoryInfo() {
        val dao = db.historyDao()
        val historyList = dao.list()
        dao.deleteAll()
        historyList.forEach { runCatching { db.galleryDao().deleteByKey(it.site, it.gid) } }
    }

    // ---------- WebDAV 同步用：按站点隔离的批量读写 ----------
    // 只给 sync 包用：它需要「整表快照」和「按 (site, gid) 精确写回」，不是给 UI 用的通用接口。

    /**
     * 同步用的整表快照。
     *
     * **总是**走 [GalleryDao.listForSync]，不再「先试 `list()`、抛了再兜底」：
     * 这里的 CursorWindow 不一定是 2 MB（设备的 SQLite 配置不同），一行 2.3 MB 的
     * `SIMPLE_TAGS` 有时不抛异常，而是原样读出来——于是那几 MB 会被序列化进 op 和
     * 状态快照，一次同步就能写出 20 MB 的 ops.jsonl，PUT 直接 60 秒超时。
     * 截断 8 KB 对正常标签（几百字节）无损，对脏数据是止损。
     */
    suspend fun syncGalleryRows(): List<GalleryEntity> = db.galleryDao().listForSync()

    /**
     * 一次性修复历史脏数据：`SIMPLE_TAGS` 超长的行直接置空。
     *
     * 病根是同步解 payload 时用了 `toString().trim('"')`——JSON 转义没被还原，
     * 每同步一轮多一层反斜杠，几轮后单行能到 2 MB 以上（e2e 在设备上真见过 2.35 MB）。
     * 那种行会让 `SELECT * FROM GALLERIES` 撞 CursorWindow 上限、整个同步崩死。
     * 标签是站点元数据，清了下次打开详情会重新拉；留着才是永久隐患。
     *
     * 幂等、开销是一次带 WHERE 的 UPDATE，启动时跑一次就够。
     */
    suspend fun resetOversizedSimpleTags(maxBytes: Int = 64 * 1024): Int {
        val startedAt = System.nanoTime()
        val cleared = runCatching { db.galleryDao().clearOversizedSimpleTags(maxBytes) }
            .onFailure { AppLog.w("EhDB", "resetOversizedSimpleTags 失败（阈值 ${maxBytes}B）", it) }
            .getOrDefault(-1)
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
        // **不管清了几行都打一行**：这条只在启动时跑一次，日志是唯一能证明「扫过了」的证据。
        // 走 AppLog（自带文件落盘，不依赖 LogcatLogger 有没有装好）——
        // 之前只在 cleared > 0 时用 logcat() 打，而那时 LogcatLogger 可能还没装，
        // 于是「功能成立但日志没了」。
        AppLog.i(
            "EhDB",
            "resetOversizedSimpleTags: 扫了 ${elapsedMs}ms，命中 $cleared 行（阈值 $maxBytes 字节）" +
                if (cleared < 0) "，查询失败" else "，已清成 NULL",
        )
        logcat("EhDB") { "resetOversizedSimpleTags: hit=$cleared elapsed=${elapsedMs}ms limit=$maxBytes" }
        return cleared.coerceAtLeast(0)
    }

    suspend fun syncFavoriteRows() = db.localFavoritesDao().list()

    suspend fun syncHistoryRows() = db.historyDao().list()

    suspend fun syncProgressRows() = db.progressDao().list()

    suspend fun syncUpsertGallery(entity: GalleryEntity) {
        val dao = db.galleryDao()
        // WebDAV 拉回来的 gallery 是同一条记录的另一个快照：gidText 缺失时保留本地的。
        // 只读 GID_TEXT 这一列，不整行 load：整行会把可能超大的 SIMPLE_TAGS 拖进
        // CursorWindow，一条脏数据就让整次同步崩掉。
        val existing = dao.loadGidText(entity.site, entity.gid)
        entity.gidText = mergedGidText(entity.gidText, existing)
        dao.upsert(entity)
    }

    suspend fun syncGalleryExists(site: String, gid: Long): Boolean = db.galleryDao().countByKey(site, gid) > 0

    suspend fun syncPutFavorite(site: String, gid: Long, time: Long) {
        db.localFavoritesDao().upsert(LocalFavoriteInfo(site = site, gid = gid, time = time))
        db.galleryDao().markLocalFavorited(site, gid, true)
    }

    suspend fun syncDeleteFavorite(site: String, gid: Long) {
        db.localFavoritesDao().deleteByKey(site, gid)
        db.galleryDao().markLocalFavorited(site, gid, false)
    }

    suspend fun syncPutHistory(site: String, gid: Long, time: Long) = db.historyDao().upsert(HistoryInfo(site = site, gid = gid, time = time))

    suspend fun syncDeleteHistory(site: String, gid: Long) = db.historyDao().deleteByKey(site, gid)

    suspend fun syncPutProgress(site: String, gid: Long, page: Int) = db.progressDao().upsert(ProgressInfo(site = site, gid = gid, page = page))

    suspend fun syncDeleteProgress(site: String, gid: Long) = db.progressDao().delete(site, gid)

    suspend fun syncDeleteGallery(site: String, gid: Long) = db.galleryDao().deleteByKey(site, gid)

    suspend fun getAllFilter() = db.filterDao().list()

    // ---------- 批量导出任务 ----------

    suspend fun insertExportJob(job: ExportJobEntity): Long = db.exportJobDao().insert(job)

    suspend fun updateExportJob(job: ExportJobEntity) = db.exportJobDao().upsert(job)

    suspend fun loadExportJob(id: Long) = db.exportJobDao().load(id)

    suspend fun recentExportJobs(limit: Int = 5) = db.exportJobDao().recent(limit)

    suspend fun deleteExportJob(id: Long) = db.exportJobDao().delete(id)

    suspend fun addFilter(filter: Filter): Boolean {
        val existFilter = runCatching { db.filterDao().load(filter.text, filter.mode.field) }.getOrNull()
        return if (existFilter == null) {
            filter.id = null
            filter.id = db.filterDao().insert(filter)
            true
        } else {
            false
        }
    }

    suspend fun deleteFilter(filter: Filter) {
        db.filterDao().delete(filter)
    }

    suspend fun updateFilter(filter: Filter) {
        db.filterDao().update(filter)
    }

    /**
     * 导出整库的一致快照。
     *
     * 不用「checkpoint 之后拷 eh.db」：那样要求先对线上库做一次全量 VACUUM（锁库、耗时），
     * 中途失败还会留下半截。改用 `VACUUM INTO`：SQLite 自己写一份干净副本，
     * 已经提交到 WAL 里的内容也会带上，整个过程不碰线上库。
     *
     * 副本的 `user_version` 就是 schema 版本，导入时用它做「来自更新版本」的判定。
     *
     * @return 这次导出的 schema 版本
     */
    suspend fun exportDB(file: Path): Int {
        val version = currentSchemaVersion()
        val temp = File(appCtx.cacheDir, "export-${System.currentTimeMillis()}.db")
        try {
            snapshotInto(temp)
            stampSchemaVersion(temp, version)
            SystemFileSystem.copy(temp.absolutePath.toPath(), file)
            logcat(TAG) { "exportDB: schema v$version, ${temp.length()} bytes" }
        } finally {
            // 中途取消、SAF 写失败、进程被打断，临时文件都不留
            temp.delete()
        }
        return version
    }

    data class ImportResult(val schemaVersion: Int, val rows: Int, val backupPath: String?)

    /**
     * 只读地看一眼候选备份：schema 版本 + 各表行数，**不动线上库**。
     *
     * 导入是整库替换、一点就覆盖，用户没有第二次机会。所以选完文件先把他要看到的东西
     * 读出来（哪个版本、多少条记录），确认之后再执行。
     */
    suspend fun readImportCandidate(file: Path): com.hippo.ehviewer.database.ImportCandidateInfo = withContext(Dispatchers.IO) {
        val temp = File(appCtx.cacheDir, "probe-${System.currentTimeMillis()}.db")
        try {
            SystemFileSystem.copy(file, temp.absolutePath.toPath())
            val counts = readTableCounts(temp)
            com.hippo.ehviewer.database.ImportCandidateInfo(
                schemaVersion = readUserVersion(temp),
                rows = counts.values.sum(),
                tables = counts,
            )
        } finally {
            temp.delete()
        }
    }

    /**
     * 从备份导入。
     *
     * **整库替换，不是合并**：同一进程里再开一个 Room 实例并不可靠（AndroidSQLiteDriver 的
     * 连接池会让两个实例互相看到对方的数据，实测「导入」变成自己导自己），所以这里不碰
     * 第二个 Room，直接换文件：
     *
     * 1. 拷到本地临时文件，读 `user_version`——比当前 App 新就拒绝；
     * 2. 用框架 SQLite 读一遍候选库的关键表行数（顺便验证文件可读）；
     * 3. `VACUUM INTO` 备份当前库；
     * 4. 关库 → 覆盖 `eh.db`、删掉旧的 `-wal`/`-shm`（不删会把旧页面重放回来）；
     * 5. 重新读行数核对，不对就整份换回备份；
     * 6. 调用方负责重启进程（库已经关了，`EhDB.db` 这个 lazy 实例不能重开）。
     */
    suspend fun importDB(file: Path): ImportResult = withContext(Dispatchers.IO) {
        val currentVersion = currentSchemaVersion()
        val temp = File(appCtx.cacheDir, "import-${System.currentTimeMillis()}.db")
        try {
            SystemFileSystem.copy(file, temp.absolutePath.toPath())

            val candidateVersion = readUserVersion(temp)
            val decision = DbImportGuard.check(candidateVersion, currentVersion)
            check(decision.allowed) { decision.reason ?: "备份文件不可导入" }
            val candidateCounts = readTableCounts(temp)
            check(candidateCounts.values.any { it > 0 }) { "备份文件里没有任何数据" }

            val backup = backupForImport()
            val dbFile = appCtx.getDatabasePath(DB_NAME)
            db.close()
            replaceDatabase(temp, dbFile)

            val importedCounts = readTableCounts(dbFile)
            val missing = DbImportGuard.verifyTables(candidateCounts, importedCounts)
            if (missing.isNotEmpty()) {
                rollbackDatabase(backup, dbFile)
                error("导入后数据不完整：${missing.joinToString()}，已回滚到导入前")
            }

            val rows = candidateCounts.values.sum()
            logcat(TAG) {
                "importDB: schema v$candidateVersion, candidate=$candidateCounts, imported=$rows rows, backup=$backup"
            }
            ImportResult(schemaVersion = candidateVersion, rows = rows, backupPath = backup)
        } finally {
            temp.delete()
        }
    }

    /** 用框架 SQLite 读关键表行数（也顺便验证文件能不能打开）。 */
    private fun readTableCounts(file: File): Map<String, Int> = runCatching {
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            listOf(
                "GALLERIES",
                "PROGRESS",
                "DOWNLOAD_LABELS",
                "HISTORY",
                "QUICK_SEARCH",
                "LOCAL_FAVORITES",
                "FILTER",
            ).associateWith { table ->
                runCatching {
                    raw.rawQuery("SELECT COUNT(*) FROM $table", null).use { cursor ->
                        if (cursor.moveToFirst()) cursor.getInt(0) else 0
                    }
                }.getOrDefault(0)
            }
        }
    }.getOrElse {
        logcat(TAG) { "readTableCounts failed on ${file.name}: ${it.message}" }
        emptyMap()
    }

    /** 把候选库文件换上；旧的 WAL/SHM 必须删掉，否则会把旧页面重放回来。 */
    private fun replaceDatabase(source: File, dbFile: File) {
        File("${dbFile.path}-wal").delete()
        File("${dbFile.path}-shm").delete()
        source.copyTo(dbFile, overwrite = true)
    }

    /** 导入失败时整份换回备份。 */
    private fun rollbackDatabase(backupPath: String?, dbFile: File) {
        val backup = backupPath?.let(::File)?.takeIf { it.isFile } ?: run {
            logcat(TAG) { "rollback skipped: no backup file" }
            return
        }
        runCatching {
            File("${dbFile.path}-wal").delete()
            File("${dbFile.path}-shm").delete()
            backup.copyTo(dbFile, overwrite = true)
            logcat(TAG) { "rollback: restored ${backup.name}" }
        }.onFailure { logcat(TAG) { "rollback failed: ${it.message}" } }
    }

    private fun currentSchemaVersion(): Int = runCatching { db.openHelper.readableDatabase.version }.getOrDefault(0).takeIf { it > 0 } ?: SCHEMA_VERSION

    /** 用 `VACUUM INTO` 把线上库写成一份一致副本（含 WAL 里已提交的内容）。 */
    private suspend fun snapshotInto(target: File) {
        target.parentFile?.mkdirs()
        if (target.exists()) target.delete()
        db.useWriterConnection { conn ->
            conn.execSQL("VACUUM INTO '${target.absolutePath.replace("'", "''")}'")
        }
    }

    /** 把 schema 版本写进副本，导入方据此判断「来自哪个版本」。 */
    private fun stampSchemaVersion(file: File, version: Int) {
        if (version <= 0) return
        runCatching {
            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.execSQL("PRAGMA user_version = $version")
            }
        }.onFailure { logcat(TAG) { "stampSchemaVersion failed: ${it.message}" } }
    }

    /** 导入前备份当前库，返回备份文件路径。 */
    private suspend fun backupForImport(): String? = runCatching {
        val root = File(appCtx.filesDir, BACKUP_DIR)
        if (!root.isDirectory) root.mkdirs()
        val target = File(root, "import-${System.currentTimeMillis()}.db")
        snapshotInto(target)
        // 只留最近两份导入备份
        root.listFiles()?.filter { it.name.startsWith("import-") }?.sortedByDescending { it.name }
            ?.drop(2)?.forEach { it.delete() }
        target.absolutePath
    }.onFailure {
        logcat(TAG) { "Backup before import failed: ${it.message}" }
    }.getOrNull()
}

/**
 * 把所有下载条目组装成 UI 用的 [DownloadInfo]。
 *
 * 走「先查扁平行、再按 (site, gid) 配对元数据和画师」，不用 Room 的 `@Relation`：
 * 它只支持单列关联，E 站和 hitomi 同 gid 时会互相配出对方的数据（详见 DownloadInfo 注释）。
 */
internal suspend fun EhDatabase.loadDownloadInfo(): List<DownloadInfo> {
    val rows = downloadsDao().rows()
    if (rows.isEmpty()) return emptyList()
    val artists = downloadsDao().allArtists().groupBy { it.site to it.gid }
    val galleries = rows.groupBy { it.site }
        .flatMap { (site, group) -> galleryDao().listByGids(site, group.map { it.gid }) }
        .associateBy { it.site to it.gid }
    val assembled = rows.mapNotNull { row ->
        val key = row.site to row.gid
        val gallery = galleries[key] ?: return@mapNotNull null
        DownloadInfo(
            galleryInfo = gallery,
            dirname = row.dirname,
            artistInfoList = artists[key].orEmpty(),
            downloadInfo = row.toEntity(),
        )
    }
    // 有下载行但配不到 GALLERIES（(site,gid) 对不上）时这里会丢行；不记日志的话
    // 界面上只是「下载页少了几本」，查起来只能翻库。下载页空列表排查先看这一行。
    if (assembled.size != rows.size) {
        logcat("EhDB") {
            "loadDownloadInfo: dropped ${rows.size - assembled.size}/${rows.size} rows " +
                "(no GALLERIES match for site+gid: " +
                rows.filter { (it.site to it.gid) !in galleries }.joinToString { "${it.site}:${it.gid}" } +
                ")"
        }
    }
    return assembled
}

private fun DownloadInfo.settleTransientState() {
    if (state == DownloadInfo.STATE_WAIT || state == DownloadInfo.STATE_DOWNLOAD) {
        state = DownloadInfo.STATE_NONE
    }
}

internal suspend fun EhDatabase.importDownloadWithArtists(info: DownloadInfo) {
    useWriterConnection { writer ->
        writer.immediateTransaction {
            galleryDao().upsert(info.galleryInfo)
            downloadsDao().upsert(info.downloadInfo)
            if (info.artistInfoList.isNotEmpty()) {
                downloadArtistDao().deleteByGid(info.site, info.gid)
                downloadArtistDao().insertOrIgnore(info.artistInfoList)
            }
        }
    }
}
