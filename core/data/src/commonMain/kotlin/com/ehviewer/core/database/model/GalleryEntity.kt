package com.ehviewer.core.database.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.TypeConverters
import com.ehviewer.core.database.util.SimpleTagsConverter
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.SiteKey

/**
 * 画廊元数据总表。
 *
 * 主键是 (SITE, GID) 而不是单个 GID —— E 站、nhentai、hitomi 的 id 都是纯数字，单主键必然撞号。
 * [site] 的取值见 [SiteKey]，是稳定字符串，不要改成 enum（数据库主键、跨端传输、同步日志都用它）。
 */
@Entity(tableName = "GALLERIES", primaryKeys = ["SITE", "GID"])
@TypeConverters(SimpleTagsConverter::class)
class GalleryEntity(
    @ColumnInfo(name = "GID")
    override var gid: Long,

    @ColumnInfo(name = "TOKEN")
    override var token: String,

    @ColumnInfo(name = "TITLE")
    override var title: String?,

    @ColumnInfo(name = "TITLE_JPN")
    override var titleJpn: String?,

    @ColumnInfo(name = "THUMB")
    override var thumbKey: String?,

    @ColumnInfo(name = "CATEGORY")
    override var category: Int,

    @ColumnInfo(name = "POSTED")
    override var posted: String?,

    @ColumnInfo(name = "UPLOADER")
    override var uploader: String?,

    @ColumnInfo(name = "RATING")
    override var rating: Float,

    @ColumnInfo(name = "SIMPLE_TAGS")
    override var simpleTags: List<String>?,

    @ColumnInfo(name = "PAGES", defaultValue = "0")
    override var pages: Int,

    @ColumnInfo(name = "SIMPLE_LANGUAGE")
    override var simpleLanguage: String?,

    @ColumnInfo(name = "FAVORITE_SLOT")
    override var favoriteSlot: Int,

    @ColumnInfo(name = "SITE")
    override var site: String = SiteKey.EH,

    /**
     * 本地收藏镜像列。
     *
     * 真相在 LOCAL_FAVORITES 表（带收藏时间、支持分页），这一列只是给「渲染列表行的收藏图标」
     * 用的，省掉每行一次查表。写入口统一在 EhDB，别在别处直接改。
     */
    @ColumnInfo(name = "LOCAL_FAVORITED", defaultValue = "0")
    override var localFavorited: Boolean = false,

    /**
     * 字符串主键（v27 起）。
     *
     * E 站 / nhentai / hitomi 的 id 是纯数字，这一列留 NULL；picacg 的 id 是 24 位十六进制，
     * `GID` 只存前 15 位（见 `PicacgId.toLongGid`），**完整 id 在这**。
     * 下载页跳详情、发请求都读这一列，别拿 `GID` 反推。
     */
    @ColumnInfo(name = "GID_TEXT")
    override var gidText: String? = null,
) : BaseGalleryInfo() {

    @Ignore
    override var disowned: Boolean = false

    @Ignore
    override var rated: Boolean = false

    @Ignore
    override var thumbWidth: Int = 0

    @Ignore
    override var thumbHeight: Int = 0

    @Ignore
    override var favoriteName: String? = null

    @Ignore
    override var favoriteNote: String? = null
}
