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
package com.hippo.ehviewer.ui

import android.Manifest
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.HeartBroken
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.favorite.FavoriteTransfer
import com.ehviewer.core.files.delete
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.isDirectory
import com.ehviewer.core.files.write
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.model.GalleryInfo.Companion.NOT_FAVORITED
import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.ui.component.LabeledCheckbox
import com.ehviewer.core.util.isAtLeastT
import com.ehviewer.core.util.mapToLongArray
import com.ehviewer.core.util.toEpochMillis
import com.ehviewer.core.util.toLocalDateTime
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.exception.EhException
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.download.DownloadService
import com.hippo.ehviewer.download.downloadDir
import com.hippo.ehviewer.download.downloadLocation
import com.hippo.ehviewer.download.tempDownloadDir
import com.hippo.ehviewer.ui.destinations.HitomiDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.HtmangaDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.PicacgDetailScreenDestination
import com.hippo.ehviewer.ui.destinations.ReaderScreenDestination
import com.hippo.ehviewer.ui.reader.ReaderScreenArgs
import com.hippo.ehviewer.ui.screen.asDst
import com.hippo.ehviewer.ui.screen.hitomi.HitomiDetailArgs
import com.hippo.ehviewer.ui.screen.htmanga.HtmangaDetailArgs
import com.hippo.ehviewer.ui.tools.DialogState
import com.hippo.ehviewer.ui.tools.awaitConfirmationOrCancel
import com.hippo.ehviewer.ui.tools.awaitResult
import com.hippo.ehviewer.ui.tools.awaitSelectDate
import com.hippo.ehviewer.ui.tools.awaitSelectItem
import com.hippo.ehviewer.ui.tools.awaitSelectItemWithCheckBox
import com.hippo.ehviewer.ui.tools.awaitSelectItemWithIcon
import com.hippo.ehviewer.ui.tools.awaitSelectItemWithIconAndTextField
import com.hippo.ehviewer.util.FavouriteStatusRouter
import com.hippo.ehviewer.util.bgWork
import com.hippo.ehviewer.util.requestPermission
import com.hippo.ehviewer.util.restartApplication
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlin.time.Clock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.todayIn
import moe.tarsin.coroutines.runSuspendCatching
import moe.tarsin.string
import moe.tarsin.tip
import okio.Path
import splitties.init.appCtx

private fun removeNoMediaFile(downloadDir: Path) {
    (downloadDir / ".nomedia").delete()
}

private fun ensureNoMediaFile(downloadDir: Path) {
    (downloadDir / ".nomedia").apply { if (!exists()) write {} }
}

private val lck = Mutex()

suspend fun keepNoMediaFileStatus(downloadDir: Path = downloadLocation, mediaScan: Boolean = Settings.mediaScan.value) {
    if (downloadDir.isDirectory) {
        lck.withLock {
            if (mediaScan) {
                removeNoMediaFile(downloadDir)
            } else {
                ensureNoMediaFile(downloadDir)
            }
        }
    }
}

fun getFavoriteIcon(favorited: Boolean) = if (favorited) Icons.Default.Favorite else Icons.Default.FavoriteBorder

context(_: DialogState, _: MainActivity)
suspend fun startDownload(forceDefault: Boolean, vararg galleryInfos: BaseGalleryInfo) {
    if (isAtLeastT) {
        requestPermission(Manifest.permission.POST_NOTIFICATIONS)
    }
    val (toStart, toAdd) = galleryInfos.partition { DownloadManager.containDownloadInfo(it.site, it.gid) }
    if (toStart.isNotEmpty()) {
        // 按站点逐本续传：原先走的是只带 gid 的 startRangeDownload，那条会当成 E 站查，
        // 非 E 站的条目（同 gid 或纯数字 id）根本找不到 → 点了没反应。
        toStart.forEach { DownloadService.startDownload(it, null) }
    }
    if (toAdd.isEmpty()) {
        return tip(R.string.added_to_download_list)
    }
    var justStart = forceDefault
    var label: String? = null
    // Get default download label
    if (!justStart && Settings.hasDefaultDownloadLabel) {
        label = Settings.defaultDownloadLabel
        justStart = label == null || DownloadManager.containLabel(label)
    }
    // If there is no other label, just use null label
    if (!justStart && DownloadManager.labelList.isEmpty()) {
        justStart = true
        label = null
    }
    if (justStart) {
        // Got default label
        for (gi in toAdd) {
            DownloadService.startDownload(gi, label)
        }
        // Notify
        tip(R.string.added_to_download_list)
    } else {
        // Let use chose label
        val list = DownloadManager.labelList
        val items = buildList {
            add(string(R.string.default_download_label_name))
            list.forEach {
                add(it.label)
            }
        }
        val (selected, checked) = awaitSelectItemWithCheckBox(
            items,
            title = R.string.download,
            checkBoxText = R.string.remember_download_label,
        )
        val label1 = if (selected == 0) null else items[selected].takeIf { DownloadManager.containLabel(it) }
        // Start download
        for (gi in toAdd) {
            DownloadService.startDownload(gi, label1)
        }
        // Save settings
        if (checked) {
            Settings.hasDefaultDownloadLabel = true
            Settings.defaultDownloadLabel = label1
        } else {
            Settings.hasDefaultDownloadLabel = false
        }
        tip(R.string.added_to_download_list)
    }
}

context(_: DialogState)
suspend fun modifyFavorites(galleryInfo: GalleryInfo): Boolean {
    val localFavorited = EhDB.containLocalFavorites(galleryInfo.site, galleryInfo.gid)
    galleryInfo.localFavorited = localFavorited
    val networkSlot = galleryInfo.favoriteSlot.takeIf { it in 0..9 }

    // 网络收藏夹是 E 站/ nhentai 的能力；hitomi、htmanga 只有本地收藏。
    // 不支持网络收藏的站点不弹 10 个夹子，直接当「本地收藏开关」用。
    val supportsNetworkFavorites = galleryInfo.site == SiteKey.EH || galleryInfo.site == SiteKey.NHENTAI
    if (!supportsNetworkFavorites) {
        return doModifyFavorites(galleryInfo, FavChoice.ToggleLocal)
    }

    if (!Settings.hasSignedIn.value) {
        // 站点支持网络收藏但没登录：先提示，再只动本地
        toastOnMain("网络收藏夹需要登录，当前只切换本地收藏")
        return doModifyFavorites(galleryInfo, FavChoice.ToggleLocal)
    }

    val defaultFavSlot = Settings.defaultFavSlot.value
    if (defaultFavSlot != -2) {
        // 一键收藏到默认夹：网络槽位设为默认夹，本地标记不动
        return doModifyFavorites(
            galleryInfo,
            if (networkSlot != null) FavChoice.ClearNetworkOnly else FavChoice.Network(defaultFavSlot),
        )
    }

    // 菜单：取消收藏 / 本地收藏 / 10 个网络夹 / 两条互转动作。
    // 本地与网络是两条独立状态，可以同时存在；互转只是把一边复制到另一边。
    val actions = mutableListOf<FavMenuAction>()
    val items = mutableListOf<Pair<androidx.compose.ui.graphics.vector.ImageVector, String>>()
    if (networkSlot != null || localFavorited) {
        items += Icons.Default.HeartBroken to appCtx.getString(R.string.remove_from_favourites)
        actions += FavMenuAction.Clear
    }
    items += getFavoriteIcon(localFavorited) to appCtx.getString(R.string.local_favorites)
    actions += FavMenuAction.ToggleLocal
    Settings.favCat.forEachIndexed { index, name ->
        items += getFavoriteIcon(networkSlot == index) to name
        actions += FavMenuAction.Network(index)
    }
    // 互转只给 E 站（nhentai 的收藏接口还没接，hitomi/htmanga 没有网络收藏）
    val transferState = FavoriteTransfer.State(localFavorited, networkSlot)
    if (galleryInfo.site == SiteKey.EH && FavoriteTransfer.canOfferTransfer(transferState, signedIn = true)) {
        if (localFavorited) {
            items += Icons.Default.SwapHoriz to "转到网络收藏夹…"
            actions += FavMenuAction.TransferToNetwork
        }
        if (networkSlot != null) {
            items += Icons.Default.SwapHoriz to "网络收藏夹 → 本地"
            actions += FavMenuAction.TransferToLocal
        }
    }

    if (networkSlot != null && galleryInfo.favoriteNote == null) {
        galleryInfo.favoriteNote = bgWork { EhEngine.getFavoriteNote(galleryInfo.gid, galleryInfo.token) }
    }
    val (index, note) = awaitSelectItemWithIconAndTextField(
        items,
        title = R.string.add_favorites_dialog_title,
        hint = R.string.favorite_note,
        initialNote = galleryInfo.favoriteNote.orEmpty(),
        maxChar = MAX_FAVNOTE_CHAR,
    )
    return when (val action = actions.getOrNull(index) ?: FavMenuAction.ToggleLocal) {
        FavMenuAction.Clear -> doModifyFavorites(
            galleryInfo,
            FavChoice.ClearNetworkOnly.takeIf { networkSlot != null } ?: FavChoice.ClearBoth,
            note,
        )
        FavMenuAction.ToggleLocal -> doModifyFavorites(galleryInfo, FavChoice.ToggleLocal, note)
        is FavMenuAction.Network -> doModifyFavorites(galleryInfo, FavChoice.Network(action.slot), note)
        FavMenuAction.TransferToNetwork -> {
            // 二级菜单选目标夹
            val target = awaitSelectItem(
                Settings.favCat.toList(),
                title = R.string.add_favorites_dialog_title,
                selected = networkSlot ?: -1,
            )
            val plan = FavoriteTransfer.toNetwork(transferState, target, signedIn = true)
            if (!plan.allowed) {
                toastOnMain(transferFailureText(plan.failure))
                false
            } else {
                doModifyFavorites(galleryInfo, FavChoice.Network(target), note)
            }
        }
        FavMenuAction.TransferToLocal -> {
            val plan = FavoriteTransfer.toLocal(transferState, signedIn = true)
            if (!plan.allowed) {
                toastOnMain(transferFailureText(plan.failure))
                false
            } else {
                doModifyFavorites(galleryInfo, FavChoice.ToggleLocal, note)
            }
        }
    }
}

/** 收藏菜单里的一项，和 [items] 一一对应；用显式动作替代索引算术。 */
private sealed interface FavMenuAction {
    data object Clear : FavMenuAction
    data object ToggleLocal : FavMenuAction
    data class Network(val slot: Int) : FavMenuAction
    data object TransferToNetwork : FavMenuAction
    data object TransferToLocal : FavMenuAction
}

/** 收藏流程跑在 IO 线程，Toast 必须在主线程弹，否则 `Can't toast on a thread that has not called Looper.prepare()`。 */
private fun toastOnMain(message: String) {
    val show = { android.widget.Toast.makeText(appCtx, message, android.widget.Toast.LENGTH_SHORT).show() }
    val main = android.os.Looper.getMainLooper()
    if (android.os.Looper.myLooper() == main) show() else android.os.Handler(main).post(show)
}

private fun transferFailureText(failure: FavoriteTransfer.Failure?): String = when (failure) {
    FavoriteTransfer.Failure.NOT_SIGNED_IN -> "网络收藏夹需要登录"
    FavoriteTransfer.Failure.NOTHING_TO_TRANSFER -> "这一边没有可转的收藏"
    FavoriteTransfer.Failure.ALREADY_IN_TARGET -> "已经在目标收藏夹里了"
    null -> "转不了"
}

/**
 * 收藏的三种动作。
 *
 * 25 版起「本地收藏」和「网络收藏夹」是两条互不影响的轴，所以这里拆成三个显式动作，
 * 不再用 `favoriteSlot` 的魔法值编码。
 */
private sealed interface FavChoice {
    /** 只撤网络收藏，本地保持 */
    data object ClearNetworkOnly : FavChoice

    /** 网络和本地都撤（菜单里的「取消收藏」） */
    data object ClearBoth : FavChoice

    /** 切换本地收藏，网络槽位不动 */
    data object ToggleLocal : FavChoice

    /** 设成某个网络夹，本地标记不动 */
    data class Network(val slot: Int) : FavChoice
}

private suspend fun doModifyFavorites(
    galleryInfo: GalleryInfo,
    choice: FavChoice,
    note: String = "",
) = with(galleryInfo) {
    if (choice is FavChoice.Network && choice.slot !in 0..9) throw EhException("Invalid favorite slot!")
    val localNow = EhDB.containLocalFavorites(site, gid)
    val added = when (choice) {
        FavChoice.ClearNetworkOnly, FavChoice.ClearBoth -> {
            if (favoriteSlot in 0..9) {
                // 先撤网络再撤本地：网络那步要 token，失败就不该把本地也弄没了
                EhEngine.modifyFavorites(gid, token)
            }
            favoriteSlot = NOT_FAVORITED
            favoriteName = null
            favoriteNote = null
            if (choice == FavChoice.ClearBoth && localNow) {
                EhDB.removeLocalFavorites(galleryInfo)
            }
            localFavorited = localNow && choice == FavChoice.ClearNetworkOnly
            false
        }
        FavChoice.ToggleLocal -> {
            if (localNow) {
                EhDB.removeLocalFavorites(galleryInfo)
                localFavorited = false
                false
            } else {
                EhDB.putLocalFavorites(galleryInfo)
                localFavorited = true
                true
            }
        }
        is FavChoice.Network -> {
            EhEngine.modifyFavorites(gid, token, choice.slot, note)
            favoriteSlot = choice.slot
            favoriteName = Settings.favCat[choice.slot]
            favoriteNote = note
            // 双写：站内收藏成功的同时本地也留一份（站内掉线/被删时本地还在）
            if (!localNow) EhDB.putLocalFavorites(galleryInfo)
            localFavorited = true
            true
        }
    }
    FavouriteStatusRouter.notify(galleryInfo)
    added
}

suspend fun removeFromFavorites(galleryInfo: GalleryInfo) = doModifyFavorites(
    galleryInfo = galleryInfo,
    choice = FavChoice.ClearBoth,
)

/**
 * 统一快捷操作条的「收藏」：点一下就切换，**不弹夹子选择框**。
 *
 * 详情页的 [modifyFavorites] 在「已登录 + 没设默认夹」时会弹 10 个夹子的选择框；
 * 快捷条是浮在阅读画面上的一条动作栏，再叠一个对话框会把阅读打断。所以这里固定成：
 * 已收藏（网络槽位或本地）→ 取消；没收藏 → 有默认夹就进默认夹，否则只收藏到本地。
 *
 * 成功/失败都走 [doModifyFavorites] 里那条 [FavouriteStatusRouter.notify]，
 * 详情页和列表收到通知后状态一起变——这就是「阅读器里收藏，回详情页同步」的实现方式。
 */
suspend fun toggleFavoriteQuick(galleryInfo: GalleryInfo): Boolean {
    val localNow = EhDB.containLocalFavorites(galleryInfo.site, galleryInfo.gid)
    val networkSlot = galleryInfo.favoriteSlot.takeIf { it in 0..9 }
    if (networkSlot != null || localNow) {
        return doModifyFavorites(
            galleryInfo,
            // 网络收藏要 token，先撤网络再撤本地；网络那步失败就不该把本地也弄没了
            if (networkSlot != null) FavChoice.ClearNetworkOnly else FavChoice.ClearBoth,
        )
    }
    val defaultSlot = Settings.defaultFavSlot.value
    val useNetwork = Settings.hasSignedIn.value && galleryInfo.site == SiteKey.EH && defaultSlot in 0..9
    return doModifyFavorites(
        galleryInfo,
        if (useNetwork) FavChoice.Network(defaultSlot) else FavChoice.ToggleLocal,
    )
}

context(_: DestinationsNavigator)
fun navToReader(info: BaseGalleryInfo, page: Int = -1) {
    // 下载页/详情页都可能给出非 E 站的条目：按站点挑对应的阅读器参数。
    // 以前一律当 E 站（Gallery），多源下载的书点开就是 E 站阅读器，报 ptoken 错误。
    val gidText = picacgGalleryId(info)
    val args = when (info.site) {
        SiteKey.HITOMI -> ReaderScreenArgs.Hitomi(info.gid.toString(), page.coerceAtLeast(0))
        SiteKey.HTMANGA -> ReaderScreenArgs.Htmanga(info.gid.toString(), page.coerceAtLeast(0))
        SiteKey.PICACG -> ReaderScreenArgs.Picacg(
            gidText.orEmpty(),
            chapter = "1",
            page = page.coerceAtLeast(0),
        )
        else -> ReaderScreenArgs.Gallery(info, page)
    }
    navToReader(args)
}

/**
 * 按站点打开详情页（下载页缩略图/长按、列表项都用它）。
 *
 * 以前这里是 `info.asDst()`，写死 E 站详情页：picacg/hitomi/htmanga 的条目点进去会走
 * `EhEngine.getGalleryDetail`，拿非 E 的 id 去请求必然 404（质检实测）。E 站保持原样。
 */
context(nav: DestinationsNavigator)
fun navToDetail(info: BaseGalleryInfo) {
    val gidText = picacgGalleryId(info)
    when (info.site) {
        SiteKey.HITOMI -> nav.navigate(HitomiDetailScreenDestination(HitomiDetailArgs(info.gid.toString())))
        SiteKey.HTMANGA -> nav.navigate(HtmangaDetailScreenDestination(HtmangaDetailArgs(info.gid.toString())))
        SiteKey.PICACG -> nav.navigate(
            PicacgDetailScreenDestination(gidText.orEmpty()),
        )
        else -> nav.navigate(info.asDst())
    }
}

/**
 * picacg 的真实 id：优先 `gidText`（完整 24 位十六进制），没有才退回 60 bit 前缀。
 *
 * `gidText` 在 `GalleryInfo` 接口上（默认 null），所以 DownloadInfo / BaseGalleryInfo 快照都能拿到；
 * 只取 `GalleryEntity` 会漏掉下载页传进来的 DownloadInfo，退化成前缀就没法请求/匹配本地文件。
 */
fun picacgGalleryId(info: BaseGalleryInfo): String? = info.gidText ?: picacgIdPrefix(info.gid)

private fun picacgIdPrefix(gid: Long): String? = if (gid == 0L) null else com.ehviewer.core.source.picacg.PicacgId.prefixOf(gid)

/**
 * 从下载页章节表点某一话：直接进阅读器、落在那一话第 1 页。
 *
 * 章节 id 原样交给阅读器（picacg 是清单里的 `chapterId`），查找复用 `ChapterStore`；
 * 没有章节概念的站点（hitomi/绅漫）就是普通从那本第 1 页打开。
 */
context(_: DestinationsNavigator)
fun navToReaderChapter(info: GalleryInfo, chapterId: String) = navToReader(readerArgsForChapter(info.site, info.gid, info.gidText, chapterId))

context(_: DestinationsNavigator)
fun navToReader(path: String) = navToReader(ReaderScreenArgs.Archive(path))

context(nav: DestinationsNavigator)
private fun navToReader(args: ReaderScreenArgs) = nav.navigate(ReaderScreenDestination(args)) { launchSingleTop = true }

context(_: DialogState, _: MainActivity, _: DestinationsNavigator)
suspend fun doGalleryInfoAction(info: BaseGalleryInfo) {
    val downloaded = DownloadManager.getDownloadState(info.site, info.gid) != DownloadInfo.STATE_INVALID
    val favorited = info.favoriteSlot in 0..9 || info.localFavorited
    val items = buildList {
        add(Icons.AutoMirrored.Default.MenuBook to R.string.read)
        val download = if (downloaded) {
            Icons.Default.Delete to R.string.delete_downloads
        } else {
            Icons.Default.Download to R.string.download
        }
        add(download)
        val favorite = if (favorited) {
            Icons.Default.HeartBroken to R.string.remove_from_favourites
        } else {
            Icons.Default.Favorite to R.string.add_to_favourites
        }
        add(favorite)
        if (downloaded) {
            add(Icons.AutoMirrored.Default.DriveFileMove to R.string.download_move_dialog_title)
        }
    }
    val selected = awaitSelectItemWithIcon(items, EhUtils.getSuitableTitle(info))
    when (selected) {
        0 -> {
            EhDB.putHistoryInfo(info)
            navToReader(info)
        }
        1 -> if (downloaded) {
            confirmRemoveDownload(info)
        } else {
            startDownload(false, info)
        }
        2 -> if (favorited) {
            runSuspendCatching {
                removeFromFavorites(info)
                tip(R.string.remove_from_favorite_success)
            }.onFailure {
                tip(R.string.remove_from_favorite_failure)
            }
        } else {
            runSuspendCatching {
                modifyFavorites(info)
                tip(R.string.add_to_favorite_success)
            }.onFailure {
                tip(R.string.add_to_favorite_failure)
            }
        }
        3 -> showMoveDownloadLabel(info)
    }
}

private const val MAX_FAVNOTE_CHAR = 200

context(_: DialogState)
private suspend fun confirmRemoveDownload(text: String): Boolean {
    val checked = awaitResult(
        initial = Settings.removeImageFiles,
        title = R.string.download_remove_dialog_title,
    ) {
        Column {
            Text(
                text = text,
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(modifier = Modifier.height(16.dp))
            LabeledCheckbox(
                modifier = Modifier.fillMaxWidth(),
                checked = expectedValue,
                onCheckedChange = { expectedValue = it },
                label = stringResource(id = R.string.download_remove_dialog_check_text),
                indication = null,
            )
        }
    }
    Settings.removeImageFiles = checked
    return checked
}

context(_: DialogState)
suspend fun confirmRemoveDownload(info: GalleryInfo) {
    val text = appCtx.getString(R.string.download_remove_dialog_message, EhUtils.getSuitableTitle(info))
    val checked = confirmRemoveDownload(text)
    withIOContext {
        DownloadManager.deleteDownload(info.gid, checked)
    }
}

context(_: DialogState)
suspend fun confirmRemoveDownloadRange(list: Collection<DownloadInfo>) {
    val text = appCtx.getString(R.string.download_remove_dialog_message_2, list.size)
    val checked = confirmRemoveDownload(text)
    withIOContext {
        // Delete
        DownloadManager.deleteRangeDownload(list.mapToLongArray(DownloadInfo::gid))
        // Delete image files
        if (checked) {
            list.forEach { info ->
                // Delete file
                info.downloadDir?.delete()
                info.tempDownloadDir?.delete()
                // Remove download path
                EhDB.removeDownloadDirname(info.site, info.gid)
            }
        }
    }
}

context(_: DialogState)
suspend fun showMoveDownloadLabel(info: GalleryInfo) {
    val defaultLabel = appCtx.getString(R.string.default_download_label_name)
    val labels = buildList {
        add(defaultLabel)
        DownloadManager.labelList.forEach {
            add(it.label)
        }
    }
    val selected = awaitSelectItem(labels, R.string.download_move_dialog_title)
    val downloadInfo = DownloadManager.getDownloadInfo(info.site, info.gid) ?: return
    val label = if (selected == 0) null else labels[selected]
    DownloadManager.changeLabel(listOf(downloadInfo), label)
}

context(_: DialogState)
suspend fun showMoveDownloadLabelList(list: Collection<DownloadInfo>): String? {
    val defaultLabel = appCtx.getString(R.string.default_download_label_name)
    val labels = buildList {
        add(defaultLabel)
        DownloadManager.labelList.forEach {
            add(it.label)
        }
    }
    val selected = awaitSelectItem(labels, R.string.download_move_dialog_title)
    val label = if (selected == 0) null else labels[selected]
    DownloadManager.changeLabel(list, label)
    return label
}

context(_: DialogState)
suspend fun awaitSelectDate(): String {
    val initial = LocalDate(2007, 3, 21)
    val yesterday = Clock.System.todayIn(TimeZone.UTC).minus(1, DateTimeUnit.DAY)
    val initialMillis = initial.toEpochMillis()
    val yesterdayMillis = yesterday.toEpochMillis()
    val dateRange = initialMillis..yesterdayMillis
    val dateMillis = awaitSelectDate(
        title = R.string.go_to,
        yearRange = initial.year..yesterday.year,
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis in dateRange
        },
    )
    return dateMillis.toLocalDateTime().date.toString()
}

context(_: Context, _: DialogState)
suspend fun showRestartDialog() {
    awaitConfirmationOrCancel {
        Text(stringResource(R.string.settings_restart))
    }
    restartApplication()
}
