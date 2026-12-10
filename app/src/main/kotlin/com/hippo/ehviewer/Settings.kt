@file:Suppress("SameParameterValue")

package com.hippo.ehviewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisallowComposableCalls
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import com.ehviewer.core.network.EhCookieStore
import com.ehviewer.core.preferences.DataStorePreferences
import com.ehviewer.core.preferences.PrefDelegate
import com.ehviewer.core.preferences.edit
import com.hippo.ehviewer.client.data.FavListUrlBuilder
import com.hippo.ehviewer.download.DownloadsFilterMode
import com.hippo.ehviewer.download.SortMode
import com.hippo.ehviewer.ui.reader.TapZoneAction
import com.hippo.ehviewer.ui.reader.TapZoneConfig
import eu.kanade.tachiyomi.ui.reader.setting.OrientationType
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeType
import java.util.Locale
import kotlin.reflect.KProperty
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapMerge
import kotlinx.coroutines.flow.map

@Stable
@Composable
inline fun <R, T> PrefDelegate<T>.collectAsState(crossinline transform: @DisallowComposableCalls (T) -> R): State<R> {
    val flow = remember { valueFlow().map { transform(it) } }
    val init = value
    return flow.collectAsState(transform(init))
}

@Stable
@Composable
fun <T> PrefDelegate<T>.collectAsState(): State<T> {
    val flow = remember { valueFlow() }
    val init = value
    return flow.collectAsState(init)
}

@Stable
@Composable
fun <T> PrefDelegate<T>.asMutableState(): MutableState<T> {
    val readOnly = collectAsState()
    return remember {
        object : MutableState<T> {
            override var value: T
                get() = readOnly.value
                set(value) {
                    this@asMutableState.value = value
                }
            override fun component1() = readOnly.value
            override fun component2() = this@asMutableState::value::set
        }
    }
}

object Settings : DataStorePreferences(null) {
    @Suppress("ktlint:standard:backing-property-naming")
    private val _favFlow = MutableSharedFlow<Unit>()
    val favChangesFlow = _favFlow.debounce(1000)
    var favCat by stringArrayPref("fav_cat", 10, "Favorites").emitTo(_favFlow)
    var favCount by intArrayPref("fav_count", 10).emitTo(_favFlow)
    var favCloudCount by intPref("fav_cloud", 0).emitTo(_favFlow)

    // 自更新：GitHub Release 仓库（owner/repo）
    val updateRepo = stringPref("update_repo", "NanMuFengtai/ehviewer-pro-apk")

    // Eh
    val gallerySite = intPref("gallery_site_2", 0).observed(::updateWhenGallerySiteChanges)
    val defaultFavSlot = intPref("default_favorite_slot", -2)
    val theme = intPref("theme_2", -1).observed(::updateWhenThemeChanges)

    /** 跟随壁纸取色。默认关：新应用要先有品牌色，用户想跟着壁纸走再打开。 */
    val dynamicColor = boolPref("dynamic_color", false)
    val blackDarkTheme = boolPref("black_dark_theme", false)
    val harmonizeCategoryColor = boolPref("harmonize_category_color", true)
    val launchPage = intPref("launch_page_2", 0)
    val listMode = intPref("list_mode_2", 0)
    val listThumbSize = intPref("list_tile_size", 40)
    val detailSize = intPref("detail_size_2", 0)
    val thumbColumns = intPref("thumb_columns", 3)
    val showGalleryPages = boolPref("show_gallery_pages", true)
    val showReadingProgress = boolPref("show_reading_progress", false)
    val showVoteStatus = boolPref("show_vote_status", false)
    val showComments = boolPref("show_gallery_comments", true)
    val commentThreshold = intPref("comment_threshold", -100)
    val showTagTranslations = boolPref("show_tag_translations", false).observed(::updateWhenTagTranslationChanges)
    val meteredNetworkWarning = boolPref("cellular_network_warning", false)
    val showJpnTitle = boolPref("show_jpn_title", false)
    val requestNews = boolPref("request_news", false).observed { updateWhenRequestNewsChanges() }
    val hideHvEvents = boolPref("hide_hv_events", false)

    // Content source
    val contentSource = intPref("content_source", 0)

    /** WebDAV 同步服务器地址（含路径，如 https://dav.example.com/remote.php/dav/files/user） */
    // 批量导出时同名文件的处理方式：0 跳过、1 覆盖、2 改名（默认，对用户最安全）
    val exportConflictPolicy = intPref("export_conflict_policy", 2)

    /**
     * 打包成功后删除源图。默认关。
     *
     * 只在 CBZ 生成**并校验通过**之后删；导出失败或用户取消都不删——
     * 「删了结果 CBZ 是坏的」比「多占一份空间」糟得多。
     */
    val exportDeleteSource = boolPref("export_delete_source", false)

    val webDavUrl = stringPref("webdav_url", "")

    /** 远端根目录名，默认 ehviewer-pro */
    val webDavRoot = stringPref("webdav_root", "ehviewer-pro")

    val webDavUser = stringPref("webdav_user", "")

    /** 密码密文（base64），明文只在 AndroidKeyStore 里，见 SyncSecretStore */
    val webDavPasswordCipher = stringOrNullPref("webdav_password_cipher")

    /** 设备 id：首次同步时生成，同步日志按它分文件 */
    val webDavDeviceId = stringOrNullPref("webdav_device_id")

    /** 历史同步条数上限 */
    val webDavHistoryLimit = intPref("webdav_history_limit", 500)

    /** 上一次同步见过的最大的 seq */
    val webDavMaxSeq = longPref("webdav_max_seq", 0L)

    val webDavLastSyncAt = longPref("webdav_last_sync_at", 0L)

    /** 上一次同步的一句话结果，给设置页直接显示 */
    val webDavLastResult = stringOrNullPref("webdav_last_result")

    /** 上一次同步的冲突列表（JSON），给设置页展示并逐个处理 */
    val webDavConflicts = stringOrNullPref("webdav_conflicts")

    /** 已解决的冲突：`实体|站点:gid -> 当时赢家的 seq`，同一份分歧不再重复提示 */
    val webDavResolvedConflicts = stringOrNullPref("webdav_resolved_conflicts")

    /**
     * 本机日志里有还没推到远端的 op（冲突处理时追加的）。
     * 立着的时候下一次同步先整份推本机日志，再拉取合并——推在拉之前，收口语义才成立。
     */
    val webDavOwnLogDirty = boolPref("webdav_own_log_dirty", false)

    /** 上一次压实本机日志的时间；压实有 7 天冷却，别每轮同步都折腾一遍 */
    val webDavLastCompactAt = longPref("webdav_last_compact_at", 0L)

    /**
     * 自动同步：0 关闭 / 1 每天 / 2 每 12 小时 / 3 每次启动。
     *
     * **默认 0（关）**：自动联网这件事不该替用户默认打开。取值映射见 `AutoSyncMode`。
     */
    val webDavAutoSync = intPref("webdav_auto_sync", 0)

    /** 自动同步只在非计费网络跑。默认开：后台悄悄烧流量比不同步更惹人烦。 */
    val webDavAutoSyncWifiOnly = boolPref("webdav_auto_sync_wifi_only", true)

    /** 上一次**自动**同步的时间。和手动分开记：用户要知道「自动那条到底跑没跑」。 */
    val webDavLastAutoSyncAt = longPref("webdav_last_auto_sync_at", 0L)

    /** 自动同步连续失败次数。归零时机见 [SyncWorker]。 */
    val webDavAutoSyncFailStreak = intPref("webdav_auto_sync_fail_streak", 0)

    /** 绅士漫画（wnacg）的站点域名；空串用默认 www.wnacg.com，可填备用镜像。 */
    val htmangaBaseUrl = stringPref("htmanga_base_url", "")

    /** hitomi 静态资源域名手填兜底（域名发现失败时用）；空串表示自动发现。 */
    val hitomiDomain = stringPref("hitomi_domain", "")

    // Logs
    val logEnabled = boolPref("log_enabled", true)
    val logFolderUri = stringPref("log_folder_uri", "")
    val logFolderName = stringPref("log_folder_name", "")

    // nhentai account
    val nhentaiAccessToken = stringPref("nhentai_access_token", "")
    val nhentaiRefreshToken = stringPref("nhentai_refresh_token", "")
    val nhentaiUsername = stringPref("nhentai_username", "")

    // picacg account

    /** 登录用的邮箱，只用来显示和自动重登，不是秘密（密码才加密）。 */
    val picacgEmail = stringPref("picacg_email", "")

    /** 密码密文（base64），明文只在 AndroidKeyStore 里，见 PicacgCredentialStore */
    val picacgPasswordCipher = stringOrNullPref("picacg_password_cipher")

    /** 排序：dd 新到旧 / da 旧到新 / ld 最多喜欢 / vd 最多指名 */
    val picacgSort = stringPref("picacg_sort", "dd")

    /** 分流 1/2/3，默认 3 */
    val picacgChannel = stringPref("picacg_channel", "3")

    /** 图片质量：low / middle / high / original */
    val picacgImageQuality = stringPref("picacg_image_quality", "original")

    /**
     * 内测假数据：只有 debug 包生效，用本地生成的 JSON/图片走通 UI，
     * 账号到位前验证列表→详情→章节→阅读器的结构。release 包里永远不生效。
     */
    val picacgFake = boolPref("picacg_fake", false)

    // Download
    val mediaScan = boolPref("media_scan", false).observed(::updateWhenKeepMediaStatusChanges)
    val multiThreadDownload = intPref("download_thread_2", 3)
    val downloadDelay = intPref("download_delay_3", 1000)
    val timeoutSpeed = intPref("timeout_speed_level", 6)
    val preloadImage = intPref("preload_image_2", 5)

    /** 阅读时先显示低清预览图，原图下好后再替换。E 站与 nhentai 共用。 */
    val readerPreviewFirst = boolPref("reader_preview_first", true)

    /** 极速模式：当前页同时找 H@H 和原图源，谁先下完用谁。费流量，默认关。 */
    val readerFastMode = boolPref("reader_fast_mode", false)
    val downloadOriginImage = boolPref("download_origin_image", false)
    val saveAsCbz = boolPref("save_as_cbz", false)
    val archiveMetadata = boolPref("archive_metadata", true)

    // Privacy
    val security = boolPref("require_unlock", false)
    val securityDelay = intPref("require_unlock_delay", 0)
    val enabledSecurity = boolPref("enable_secure", false)

    // Advanced
    val saveParseErrorBody = boolPref("save_parse_error_body", true)
    val saveCrashLog = boolPref("save_crash_log", true)
    val readCacheSize = intPref("read_cache_size_2", 640)
    val enableCronet = boolPref("enable_cronet", true)
    val enableQuic = boolPref("enable_quic", true)
    val hardwareBitmapThreshold = intPref("hardware_bitmap_threshold", 16384)
    val preloadThumbAggressively = boolPref("preload_thumb_aggressively", false)
    val animateItems = boolPref("animate_items", true)
    val desktopSite = boolPref("desktop_site", true)

    // About
    val backupBeforeUpdate = boolPref("backup_before_update", false)
    val useCIUpdateChannel = boolPref("ci_update_channel", BuildConfig.SNAPSHOT)
    val updateIntervalDays = intPref("update_interval_days", 7)

    // Misc
    val languageFilter = intPref("language_filter", -1)
    val downloadSortMode = intPref("download_sort_mode", SortMode.Default.flag)
    val downloadFilterMode = intPref("download_filter_mode", DownloadsFilterMode.Default.flag)
    val hasSignedIn = boolPref("has_signed_in", EhCookieStore.hasSignedIn())
    val needSignIn = boolPref("need_sign_in", true)
    val gridView = boolPref("grid_view", false)
    val qSSaveProgress = boolPref("qs_save_progress", true)
    val displayName = stringOrNullPref("display_name")
    val avatar = stringOrNullPref("avatar")
    val recentDownloadLabel = stringOrNullPref("recent_download_label")

    val downloadScheme = stringOrNullPref("image_scheme")
    val downloadAuthority = stringOrNullPref("image_authority")
    val downloadPath = stringOrNullPref("image_path")
    val downloadQuery = stringOrNullPref("image_query")
    val downloadFragment = stringOrNullPref("image_fragment")
    var archivePasswds by stringSetPref("archive_passwds")
    var appLinkVerifyTip by boolPref("app_link_verify_tip", false)
    var hasDefaultDownloadLabel by boolPref("has_default_download_label", false)
    var removeImageFiles by boolPref("include_pic", true)
    var recentFavCat by intPref("recent_fav_cat", FavListUrlBuilder.FAV_CAT_LOCAL)
    var clipboardTextHashCode by intPref("clipboard_text_hash_code", 0)
    var requestNewsTime by intPref("request_news_time", 0).observed { updateWhenRequestNewsChanges() }
    var lastDawnDays by intPref("last_dawn_days", 0)
    var recentToplist by stringPref("recent_toplist", "11")
    var defaultDownloadLabel by stringOrNullPref("default_download_label")
    var lastUpdateTime by longPref("last_update_time", BuildConfig.COMMIT_TIME)

    // Reader
    val cropBorder = boolPref("crop_borders", false)
    val colorFilter = boolPref("pref_color_filter_key", false)
    val colorFilterValue = intPref("color_filter_value", 0)
    val colorFilterMode = intPref("color_filter_mode", 0)

    /** 阅读器窗口亮度开关；只改本 App 窗口，不动系统设置。 */
    val readerCustomBrightness = boolPref("reader_custom_brightness", false)

    /** 阅读器亮度 0..100；0 表示跟随系统。 */
    val readerBrightness = intPref("reader_brightness", 0)

    /** 旧版亮度（-75..100，负值靠黑蒙层压暗）。只剩一次性迁移在读，别再新增使用。 */
    @Deprecated("改用 readerCustomBrightness / readerBrightness")
    val customBrightness = boolPref("pref_custom_brightness_key", false)

    /** 旧版亮度值，见 [customBrightness]。 */
    @Deprecated("改用 readerBrightness")
    val customBrightnessValue = intPref("custom_brightness_value", 0)

    /** 旧亮度是否已迁移到 reader_* 两项。 */
    val readerBrightnessMigrated = boolPref("reader_brightness_migrated", false)
    val readingMode = intPref("pref_default_reading_mode_key", ReadingModeType.DEFAULT.prefValue)

    /** 双页模式：第一页（封面）单独占一屏，不跟第二页拼。 */
    val twoPageCoverAlone = boolPref("reader_two_page_cover_alone", true)

    /** 自动翻页：进入阅读器后是否自动开始（也可以在阅读器底栏手动开关）。默认关。 */
    val autoPage = boolPref("reader_auto_page", false)

    /** 自动翻页间隔（秒），3..60。 */
    val autoPageInterval = intPref("reader_auto_page_interval", 5)

    /** 自动翻页到最后一页后循环回第一页；默认停止。 */
    val autoPageLoop = boolPref("reader_auto_page_loop", false)

    /**
     * 读完一话自动进入下一话：翻到末屏后停两秒自动切（期间触摸取消）。
     * 默认关——多话本的最后一屏常常还有内容，直接跳会打断阅读。
     */
    val autoNextChapter = boolPref("reader_auto_next_chapter", false)
    val orientationMode = intPref("pref_default_orientation_type_key", OrientationType.DEFAULT.prefValue)
    val showReaderSeekbar = boolPref("pref_show_reader_seekbar", true)
    val showPageNumber = boolPref("pref_show_page_number_key", true)
    val readerTheme = intPref("pref_reader_theme_key", 1)
    val doubleTapToZoom = boolPref("pref_double_tap_to_zoom", true)
    val fullscreen = boolPref("fullscreen", true)
    val cutoutShort = boolPref("cutout_short", true)
    val keepScreenOn = boolPref("pref_keep_screen_on_key", true)
    val readerLongTapAction = boolPref("reader_long_tap", true)
    val pageTransitions = boolPref("pref_enable_transitions_key", true)
    val readWithVolumeKeys = boolPref("reader_volume_keys", false)
    val readWithVolumeKeysInverted = boolPref("reader_volume_keys_inverted", false)

    /** 音量键翻页时在顶部闪一条提示（「音量键：上一页/下一页」）。 */
    val volumeKeyHint = boolPref("reader_volume_key_hint", true)
    val grayScale = boolPref("pref_grayscale", false)
    val invertedColors = boolPref("pref_inverted_colors", false)
    val readerWebtoonNav = intPref("reader_navigation_mode_webtoon", 0)
    val readerPagerNav = intPref("reader_navigation_mode_pager", 0)
    val readerPagerNavInverted = intPref("reader_tapping_inverted_2", 0)
    val readerWebtoonNavInverted = intPref("reader_tapping_inverted_webtoon_2", 0)

    // 自定义点按区域（预设第 6 种）：左右热区宽度 + 三个区域的动作
    val readerTapZoneEdge = intPref("reader_tap_zone_edge", TapZoneConfig.DEFAULT_EDGE_PERCENT)
    val readerTapZoneLeft = intPref("reader_tap_zone_left", TapZoneAction.PREV.ordinal)
    val readerTapZoneCenter = intPref("reader_tap_zone_center", TapZoneAction.MENU.ordinal)
    val readerTapZoneRight = intPref("reader_tap_zone_right", TapZoneAction.NEXT.ordinal)
    val webtoonSidePadding = intPref("webtoon_side_padding", 0)
    val navigateToPan = boolPref("navigate_pan", true)
    val imageScaleType = intPref("pref_image_scale_type_key", 1)
    val landscapeZoom = boolPref("landscape_zoom", false)
    val zoomStart = intPref("pref_zoom_start_key", 1)
    val showNavigationOverlayNewUser = boolPref("reader_navigation_overlay_new_user", true)
    val showNavigationOverlayOnStart = boolPref("reader_navigation_overlay_on_start", false)
    val stripExtraneousAds = boolPref("strip_extraneous_ads", false)

    init {
        edit { pref ->
            if ("CN" == Locale.getDefault().country) {
                if (showTagTranslations !in pref) pref[showTagTranslations] = true
            }
            if (pref[downloadFilterMode] == DownloadsFilterMode.ARTIST.flag && pref[recentDownloadLabel] == null) {
                pref[recentDownloadLabel] = ""
            }
            val orientation = pref[orientationMode]
            if (OrientationType.entries.none { it.prefValue == orientation }) {
                pref.remove(orientationMode)
            }
        }
    }

    interface Delegate<R> {
        fun changesFlow(): Flow<Unit>
        operator fun getValue(thisRef: Any?, prop: KProperty<*>?): R
        operator fun setValue(thisRef: Any?, prop: KProperty<*>?, value: R)
    }

    private fun intArrayPref(key: String, count: Int) = object : Delegate<IntArray> {
        private val delegates = Array(count) { intPref("${key}_$it", 0) }
        override fun changesFlow(): Flow<Unit> = delegates.asFlow().flatMapMerge { it.changesFlow() }.conflate()
        override fun getValue(thisRef: Any?, prop: KProperty<*>?) = IntArray(delegates.size) { delegates[it].value }
        override fun setValue(thisRef: Any?, prop: KProperty<*>?, value: IntArray) {
            check(value.size == count)
            edit { pref -> value.zip(delegates) { v, d -> pref[d] = v } }
        }
    }

    private fun stringArrayPref(key: String, count: Int, defMetaValue: String) = object : Delegate<Array<String>> {
        private val delegates = Array(count) { stringPref("${key}_$it", "$defMetaValue $it") }
        override fun changesFlow(): Flow<Unit> = delegates.asFlow().flatMapMerge { it.changesFlow() }.conflate()
        override fun getValue(thisRef: Any?, prop: KProperty<*>?) = Array(delegates.size) { delegates[it].value }
        override fun setValue(thisRef: Any?, prop: KProperty<*>?, value: Array<String>) {
            check(value.size == count)
            edit { pref -> value.zip(delegates) { v, d -> pref[d] = v } }
        }
    }
}
