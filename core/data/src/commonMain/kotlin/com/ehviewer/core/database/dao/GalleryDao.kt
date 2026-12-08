package com.ehviewer.core.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import com.ehviewer.core.database.model.GalleryEntity

@Dao
interface GalleryDao {
    @Query("SELECT * FROM GALLERIES WHERE SITE = :site AND GID = :gid")
    suspend fun load(site: String, gid: Long): GalleryEntity?

    @Query("SELECT * FROM GALLERIES")
    suspend fun list(): List<GalleryEntity>

    /**
     * 只要 `GID_TEXT`，不整行读。
     *
     * 同步写回时只需要知道「本地原来有没有 gidText」，用 [load] 会把整行（含可能超大的
     * `SIMPLE_TAGS`）拖进 CursorWindow，一行坏数据就能让整个同步崩掉。
     */
    @Query("SELECT GID_TEXT FROM GALLERIES WHERE SITE = :site AND GID = :gid")
    suspend fun loadGidText(site: String, gid: Long): String?

    /** 存在性判断：只要行数，同理不整行读。 */
    @Query("SELECT COUNT(*) FROM GALLERIES WHERE SITE = :site AND GID = :gid")
    suspend fun countByKey(site: String, gid: Long): Int

    /**
     * 同步用的整表快照：和 [list] 同列，只把 `SIMPLE_TAGS` 截到 8 KB。
     *
     * 为什么要它：`list()` 是 `SELECT *`，而 SQLite 的 CursorWindow 默认 2 MB，
     * 只要有一行的 `SIMPLE_TAGS` 超过这个量级（脏数据能到 2.3 MB），整个查询就抛
     * `SQLiteBlobTooBigException`，同步一步都跑不了；更隐蔽的情况是 CursorWindow 够大、
     * 不抛但把几 MB 的脏字串原样读出来，序列化后一次同步能写出 20 MB 的日志。
     * 正常标签是几百字节，8 KB 已经非常宽松，超出的部分一定是坏数据。
     */
    @Query(
        "SELECT GID, TOKEN, TITLE, TITLE_JPN, THUMB, CATEGORY, POSTED, UPLOADER, RATING, " +
            "substr(SIMPLE_TAGS, 1, 8192) AS SIMPLE_TAGS, PAGES, SIMPLE_LANGUAGE, " +
            "FAVORITE_SLOT, SITE, LOCAL_FAVORITED, GID_TEXT FROM GALLERIES",
    )
    suspend fun listForSync(): List<GalleryEntity>

    /** 批量取：同一个站内按 gid 集合查，给下载列表组装用。跨站请分别调用。 */
    @Query("SELECT * FROM GALLERIES WHERE SITE = :site AND GID IN (:gids)")
    suspend fun listByGids(site: String, gids: List<Long>): List<GalleryEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnore(galleryInfoList: List<GalleryEntity>)

    @Update
    suspend fun update(galleryInfo: GalleryEntity)

    @Update
    suspend fun update(galleryInfoList: List<GalleryEntity>)

    @Query("UPDATE GALLERIES SET LOCAL_FAVORITED = :localFavorited WHERE SITE = :site AND GID = :gid")
    suspend fun markLocalFavorited(site: String, gid: Long, localFavorited: Boolean)

    @Query("UPDATE GALLERIES SET PAGES = :pages WHERE SITE = :site AND GID = :gid")
    suspend fun updatePageCount(site: String, gid: Long, pages: Int)

    /**
     * 一次性修复：把超长的 `SIMPLE_TAGS` 清空，返回清了几行。
     *
     * 同步解 payload 时用 `toString().trim('"')` 留下了 JSON 转义，每同步一轮就多一层
     * 反斜杠，几轮之后单行能到 2 MB 以上；而一行超过 CursorWindow 上限会让
     * `SELECT * FROM GALLERIES` 直接抛 `SQLiteBlobTooBigException`，整个同步崩死。
     * 标签是站点元数据、丢了会重新拉到，所以这里直接置空，不留半截脏字符串。
     */
    @Query("UPDATE GALLERIES SET SIMPLE_TAGS = NULL WHERE LENGTH(SIMPLE_TAGS) > :maxBytes")
    suspend fun clearOversizedSimpleTags(maxBytes: Int): Int

    @Upsert
    suspend fun upsert(galleryInfo: GalleryEntity)

    @Delete
    suspend fun delete(galleryInfo: GalleryEntity)

    @Query("DELETE FROM GALLERIES WHERE SITE = :site AND GID = :gid")
    suspend fun deleteByKey(site: String, gid: Long)
}
