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
import androidx.room.execSQL
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import arrow.fx.coroutines.resource
import arrow.fx.coroutines.resourceScope
import com.ehviewer.core.data.model.asEntity
import com.ehviewer.core.data.model.mergedGidText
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
import com.ehviewer.core.files.delete
import com.ehviewer.core.files.sendTo
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.download.DownloadManager
import java.io.File
import kotlinx.coroutines.flow.Flow
import okio.Path
import splitties.init.appCtx

object EhDB {
    private const val DB_NAME = "eh.db"

    /** 迁移前的备份目录（filesDir 下，不占用户可见空间）。 */
    private const val BACKUP_DIR = "migration-backup"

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
            roomDb<EhDatabase>(DB_NAME) {
                addMigrations(Schema17to18(), Schema23to24(), Schema24to25(), Schema25to26(), Schema26to27())
            }
        } catch (t: Throwable) {
            val dir = quarantineUnmigratableDatabase(t, backup)
            migrationFailure = MigrationFailure(
                message = t.message ?: t.javaClass.simpleName,
                backupDir = dir,
            )
            logcat(TAG) { "Database migration failed: ${t.message}; backup at $dir" }
            roomDb<EhDatabase>(DB_NAME) {
                addMigrations(Schema17to18(), Schema23to24())
            }
        }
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
        // 只在「确实需要升级」时备份；已是 24 或空库不折腾
        if (version < 1 || version > 23) return null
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
            dbFile.takeIf { it.exists() }?.renameTo(File(stamp, DB_NAME))
            File("${dbFile.path}-wal").takeIf { it.exists() }?.renameTo(File(stamp, "$DB_NAME-wal"))
            File("${dbFile.path}-shm").takeIf { it.exists() }?.renameTo(File(stamp, "$DB_NAME-shm"))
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
        db.downloadsDao().upsert(downloadInfo.downloadInfo)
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

    suspend fun syncGalleryRows(): List<GalleryEntity> = db.galleryDao().list()

    suspend fun syncFavoriteRows() = db.localFavoritesDao().list()

    suspend fun syncHistoryRows() = db.historyDao().list()

    suspend fun syncProgressRows() = db.progressDao().list()

    suspend fun syncUpsertGallery(entity: GalleryEntity) {
        val dao = db.galleryDao()
        // WebDAV 拉回来的 gallery 是同一条记录的另一个快照：gidText 缺失时保留本地的
        val existing = dao.load(entity.site, entity.gid)?.gidText
        entity.gidText = mergedGidText(entity.gidText, existing)
        dao.upsert(entity)
    }

    suspend fun syncGalleryExists(site: String, gid: Long): Boolean = db.galleryDao().load(site, gid) != null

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

    suspend fun exportDB(file: Path) {
        db.useWriterConnection { conn ->
            conn.execSQL("PRAGMA wal_checkpoint(FULL)")
            conn.execSQL("VACUUM")
        }
        val dbFile = getDatabasePath(DB_NAME)
        dbFile sendTo file
    }

    suspend fun importDB(file: Path) = resourceScope {
        val tempDBName = "tmp.db"
        val dbFile = getDatabasePath(tempDBName)
        file sendTo dbFile
        val oldDB = resource {
            roomDb<EhDatabase>(tempDBName) {
                addMigrations(Schema17to18(), Schema23to24())
            }
        } release { db ->
            db.close()
            dbFile.delete()
        }

        db.galleryDao().insertOrIgnore(oldDB.galleryDao().list())
        db.progressDao().insertOrIgnore(oldDB.progressDao().list())

        val downloadLabelList = oldDB.downloadLabelDao().list()
        DownloadManager.addDownloadLabel(downloadLabelList)

        oldDB.downloadDirnameDao().list().let {
            importDownloadDirname(it)
        }

        val downloadInfoList = oldDB.loadDownloadInfo().asReversed()
        DownloadManager.addDownload(downloadInfoList)

        val historyInfoList = oldDB.historyDao().list()
        importHistoryInfo(historyInfoList)

        val quickSearchList = oldDB.quickSearchDao().list()
        val currentQuickSearchList = db.quickSearchDao().list()
        val offset = currentQuickSearchList.size
        val importList = quickSearchList.filter { newQS ->
            currentQuickSearchList.none { it.name == newQS.name }
        }.onEachIndexed { index, q ->
            q.id = null
            q.position = index + offset
        }
        importQuickSearch(importList)

        oldDB.localFavoritesDao().list().let {
            importLocalFavorites(it)
        }

        oldDB.filterDao().list().forEach {
            addFilter(it)
        }
    }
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
