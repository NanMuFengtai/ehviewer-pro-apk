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

import android.annotation.SuppressLint
import android.app.assist.AssistContent
import android.content.ContentResolver.SCHEME_CONTENT
import android.content.ContentResolver.SCHEME_FILE
import android.content.Intent
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_NONE
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerDefaults
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberDrawerState2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.currentCompositeKeyHashCode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation.compose.rememberNavController
import com.ehviewer.core.files.isDirectory
import com.ehviewer.core.files.toOkioPath
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.component.LocalSideSheetState
import com.ehviewer.core.ui.component.MutableSideSheet
import com.ehviewer.core.ui.icons.EhIcons
import com.ehviewer.core.ui.icons.filled.Subscriptions
import com.ehviewer.core.ui.util.LocalSnackBarFabPadding
import com.ehviewer.core.ui.util.LocalWindowSizeClass
import com.ehviewer.core.util.isAtLeastQ
import com.ehviewer.core.util.isAtLeastR
import com.ehviewer.core.util.isAtLeastS
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.EhApplication.Companion.initialized
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.Sites
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.client.parser.GalleryDetailUrlParser
import com.hippo.ehviewer.client.parser.GalleryPageUrlParser
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.download.DownloadService
import com.hippo.ehviewer.download.downloadLocation
import com.hippo.ehviewer.nhentai.NhentaiApi
import com.hippo.ehviewer.picacg.PicacgRepository
import com.hippo.ehviewer.ui.destinations.AccountsScreenDestination
import com.hippo.ehviewer.ui.destinations.DownloadScreenDestination
import com.hippo.ehviewer.ui.destinations.DownloadsScreenDestination
import com.hippo.ehviewer.ui.destinations.FavouritesScreenDestination
import com.hippo.ehviewer.ui.destinations.HistoryScreenDestination
import com.hippo.ehviewer.ui.destinations.HitomiListScreenDestination
import com.hippo.ehviewer.ui.destinations.HomePageScreenDestination
import com.hippo.ehviewer.ui.destinations.HtmangaListScreenDestination
import com.hippo.ehviewer.ui.destinations.JmFavoriteScreenDestination
import com.hippo.ehviewer.ui.destinations.JmHistoryScreenDestination
import com.hippo.ehviewer.ui.destinations.JmListScreenDestination
import com.hippo.ehviewer.ui.destinations.NhentaiDownloadsScreenDestination
import com.hippo.ehviewer.ui.destinations.NhentaiHistoryScreenDestination
import com.hippo.ehviewer.ui.destinations.NhentaiListScreenDestination
import com.hippo.ehviewer.ui.destinations.NhentaiTagsScreenDestination
import com.hippo.ehviewer.ui.destinations.PicacgListScreenDestination
import com.hippo.ehviewer.ui.destinations.ProgressScreenDestination
import com.hippo.ehviewer.ui.destinations.SettingsScreenDestination
import com.hippo.ehviewer.ui.destinations.SignInScreenDestination
import com.hippo.ehviewer.ui.destinations.SourcePagerScreenDestination
import com.hippo.ehviewer.ui.destinations.SubscriptionScreenDestination
import com.hippo.ehviewer.ui.destinations.ToplistScreenDestination
import com.hippo.ehviewer.ui.destinations.UnifiedDownloadsScreenDestination
import com.hippo.ehviewer.ui.destinations.UnifiedFavoritesScreenDestination
import com.hippo.ehviewer.ui.destinations.UnifiedHistoryScreenDestination
import com.hippo.ehviewer.ui.destinations.WhatshotScreenDestination
import com.hippo.ehviewer.ui.main.SiteAccent
import com.hippo.ehviewer.ui.main.sourceLabelOf
import com.hippo.ehviewer.ui.screen.asDst
import com.hippo.ehviewer.ui.screen.asDstWith
import com.hippo.ehviewer.ui.screen.hitomi.HITOMI_MODE_LATEST
import com.hippo.ehviewer.ui.screen.hitomi.HITOMI_MODE_POPULAR
import com.hippo.ehviewer.ui.screen.hitomi.HitomiListArgs
import com.hippo.ehviewer.ui.screen.htmanga.HtmangaListArgs
import com.hippo.ehviewer.ui.screen.navWithUrl
import com.hippo.ehviewer.ui.screen.nhentai.NhentaiListArgs
import com.hippo.ehviewer.ui.screen.picacg.PICACG_MODE_CATEGORY
import com.hippo.ehviewer.ui.screen.picacg.PICACG_MODE_FAVORITES
import com.hippo.ehviewer.ui.screen.picacg.PICACG_MODE_LATEST
import com.hippo.ehviewer.ui.screen.picacg.PICACG_MODE_POPULAR
import com.hippo.ehviewer.ui.screen.picacg.PicacgListArgs
import com.hippo.ehviewer.ui.settings.showNewVersion
import com.hippo.ehviewer.ui.tools.DialogState
import com.hippo.ehviewer.ui.tools.awaitConfirmationOrCancel
import com.hippo.ehviewer.ui.tools.awaitInputText
import com.hippo.ehviewer.updater.AppUpdater
import com.hippo.ehviewer.util.AppConfig
import com.hippo.ehviewer.util.addTextToClipboard
import com.hippo.ehviewer.util.calculateFraction
import com.hippo.ehviewer.util.displayString
import com.hippo.ehviewer.util.getParcelableExtraCompat
import com.hippo.ehviewer.util.getUrlFromClipboard
import com.hippo.ehviewer.util.sha1
import com.ramcosta.composedestinations.DestinationsNavHost
import com.ramcosta.composedestinations.spec.Direction
import com.ramcosta.composedestinations.utils.currentDestinationAsState
import com.ramcosta.composedestinations.utils.rememberDestinationsNavigator
import eu.kanade.tachiyomi.util.view.setSecureScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.tarsin.coroutines.runSuspendCatching
import splitties.systemservices.clipboardManager
import splitties.systemservices.connectivityManager

internal data class DrawerEntry(
    val direction: Direction,
    val label: Int,
    val icon: ImageVector,
)

/**
 * 抽屉里的「下载」入口。
 *
 * E 站和三个多源站点共用同一个下载页，所以入口也只能有一份构造——
 * 以前是各站数组里各写一行，加徽标时就会漏掉某站。
 */
internal fun downloadDrawerEntry() = DrawerEntry(
    DownloadsScreenDestination,
    R.string.downloads,
    Icons.Default.Download,
)

private val ehNavItems = arrayOf(
    DrawerEntry(HomePageScreenDestination, R.string.homepage, Icons.Default.Home),
    DrawerEntry(SubscriptionScreenDestination, R.string.subscription, EhIcons.Default.Subscriptions),
    DrawerEntry(WhatshotScreenDestination, R.string.whats_hot, Icons.Default.Whatshot),
    DrawerEntry(ToplistScreenDestination, R.string.toplist, Icons.Default.FormatListNumbered),
    DrawerEntry(FavouritesScreenDestination, R.string.favourite, Icons.Default.Favorite),
)

private val nhentaiNavItems = arrayOf(
    DrawerEntry(
        NhentaiListScreenDestination(NhentaiListArgs(NhentaiApi.MODE_LATEST)),
        R.string.nhentai_home,
        Icons.Default.Home,
    ),
    DrawerEntry(
        NhentaiListScreenDestination(NhentaiListArgs(NhentaiApi.MODE_POPULAR)),
        R.string.nhentai_popular,
        Icons.Default.Whatshot,
    ),
    DrawerEntry(NhentaiTagsScreenDestination, R.string.nhentai_tags, Icons.AutoMirrored.Default.Label),
    DrawerEntry(
        NhentaiListScreenDestination(NhentaiListArgs(NhentaiApi.MODE_FAVORITES)),
        R.string.nhentai_favorites,
        Icons.Default.Favorite,
    ),
)

private val jmNavItems = arrayOf(
    DrawerEntry(JmListScreenDestination(), R.string.jm_site, Icons.Default.Home),
    DrawerEntry(JmFavoriteScreenDestination, R.string.jm_favorites, Icons.Default.Favorite),
)

private val hitomiNavItems = arrayOf(
    DrawerEntry(
        HitomiListScreenDestination(HitomiListArgs(HITOMI_MODE_LATEST)),
        R.string.hitomi_site,
        Icons.Default.Home,
    ),
    DrawerEntry(
        HitomiListScreenDestination(HitomiListArgs(HITOMI_MODE_POPULAR)),
        R.string.hitomi_popular,
        Icons.Default.Whatshot,
    ),
)

private val htmangaNavItems = arrayOf(
    DrawerEntry(HtmangaListScreenDestination(HtmangaListArgs()), R.string.htmanga_site, Icons.Default.Home),
)

/**
 * 哔咔抽屉入口。
 *
 * 「收藏」只在已登录时出现：没登录点进去只能看到一句「去登录」，
 * 不如不显示——但收藏本身是登录后才有的能力，隐藏比置灰更诚实。
 */
private fun picacgNavItems(signedIn: Boolean): Array<DrawerEntry> = buildList {
    addAll(picacgBaseNavItems)
    if (signedIn) {
        add(
            DrawerEntry(
                PicacgListScreenDestination(PicacgListArgs(PICACG_MODE_FAVORITES)),
                R.string.picacg_favorites,
                Icons.Default.Favorite,
            ),
        )
    }
}.toTypedArray()

private val picacgBaseNavItems = arrayOf(
    DrawerEntry(
        PicacgListScreenDestination(PicacgListArgs(PICACG_MODE_LATEST)),
        R.string.picacg_site,
        Icons.Default.Home,
    ),
    DrawerEntry(
        PicacgListScreenDestination(PicacgListArgs(PICACG_MODE_POPULAR)),
        R.string.picacg_popular,
        Icons.Default.Whatshot,
    ),
    DrawerEntry(
        PicacgListScreenDestination(PicacgListArgs(PICACG_MODE_CATEGORY)),
        R.string.picacg_category,
        Icons.AutoMirrored.Default.Label,
    ),
)

// internal：抽屉入口该不该有「下载」由单测直接钉（别靠手点）。
internal fun navItemsOf(site: Int, picacgSignedIn: Boolean = true) = when {
    Sites.isNhentai(site) -> nhentaiNavItems
    Sites.isJm(site) -> jmNavItems
    Sites.isHitomi(site) -> hitomiNavItems
    Sites.isHtmanga(site) -> htmangaNavItems
    Sites.isPicacg(site) -> picacgNavItems(picacgSignedIn)
    else -> ehNavItems
}

/**
 * 「上次停在哪一页」只记内容页。
 *
 * 设置不是内容页：一旦把设置也记进去，它就会参与 [MainActivity] 里 start 的计算，
 * NavHost 会以「设置」为图起点重建，返回栈被压成一层——顶部返回箭头
 * `popBackStack()` 无事可做，系统返回键直接把 Activity 收掉。
 * 1.0.41 上「设置页返回没用、检查更新返回直接退应用」就是这么来的。
 */
internal fun isContentNav(direction: Direction) = direction != SettingsScreenDestination

/** 取某站点记住的内容页下标；越界或存的是非内容页（老状态）一律视为没记。 */
internal fun rememberedNavIndex(remembered: Map<Int, Int>, site: Int, items: Array<DrawerEntry>): Int? {
    val index = remembered[site] ?: return null
    if (index !in items.indices) return null
    return index.takeIf { isContentNav(items[it].direction) }
}

private fun defaultDirectionOf(site: Int, launchPage: Int): Direction = when {
    Sites.isNhentai(site) -> nhentaiNavItems[0].direction
    Sites.isJm(site) -> jmNavItems[0].direction
    Sites.isHitomi(site) -> hitomiNavItems[0].direction
    Sites.isHtmanga(site) -> htmangaNavItems[0].direction
    Sites.isPicacg(site) -> picacgNavItems(true)[0].direction
    else -> ehNavItems[launchPage.coerceIn(0, ehNavItems.size - 1)].direction
}

class MainActivity : AppCompatActivity() {

    companion object {
        /**
         * 阅读器前台时注册的音量键处理器：返回 true 表示已消费，系统不再调音量。
         *
         * 音量键在到达 View/Compose 之前就被 WindowManager policy 消费，
         * `Modifier.onPreviewKeyEvent` 收不到，所以只能在 Activity 这一层拦。
         * 阅读器退出时必须清空（DisposableEffect 的 onDispose），否则主界面音量键会失灵。
         */
        @Volatile
        var readerVolumeKeyHandler: ((Int) -> Boolean)? = null
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val handler = readerVolumeKeyHandler
        // 只处理首次按下：长按时的重复事件不连续刷页
        if (handler != null && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (handler(event.keyCode)) return true
        }
        return super.dispatchKeyEvent(event)
    }

    private var shareUrl: String? = null

    @Composable
    fun ProvideAssistContent(url: String) {
        val urlState by rememberUpdatedState(url)
        DisposableEffect(urlState) {
            shareUrl = urlState
            onDispose {
                shareUrl = null
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intentChannel.trySend(intent)
    }

    private val tipFlow = MutableSharedFlow<String>(extraBufferCapacity = 1)
    private val intentChannel = Channel<Intent>(capacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val intentFlow = intentChannel.receiveAsFlow()

    @SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen().setKeepOnScreenCondition { !initialized }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // https://issuetracker.google.com/204791558
        // Fix system bars insets still exist in fullscreen mode on API < 30
        @Suppress("DEPRECATION")
        if (!isAtLeastR) {
            with(window.decorView) {
                systemUiVisibility = systemUiVisibility and View.SYSTEM_UI_FLAG_LAYOUT_STABLE.inv()
            }
        }
        setMD3Content {
            val navDrawerState = rememberDrawerState(DrawerValue.Closed)
            // 各站自己的二级页面（订阅/热门/榜单/标签/分类/站内收藏）收进「更多」，
            // 抽屉本身固定成不随源变化的一列，切站不用重新认位置。
            var showMoreEntries by remember { mutableStateOf(false) }
            val sideSheetState = rememberDrawerState2(DrawerValue.Closed)
            val snackbarState = remember { SnackbarHostState() }
            val scope = rememberCoroutineScope()
            val navController = rememberNavController()
            val navigator = navController.rememberDestinationsNavigator()
            fun closeDrawer(callback: () -> Unit = {}) = scope.launch {
                navDrawerState.close()
                callback()
            }

            suspend fun DialogState.checkDownloadLocation() {
                val valid = withIOContext { runCatching { downloadLocation.isDirectory }.getOrDefault(false) }
                if (!valid) {
                    awaitConfirmationOrCancel(
                        confirmText = R.string.open_settings,
                        title = R.string.waring,
                        showCancelButton = false,
                    ) {
                        Text(
                            text = stringResource(id = R.string.invalid_download_location),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    navigator.navigate(DownloadScreenDestination)
                }
            }

            val hasNetwork = remember { connectivityManager.activeNetwork != null }
            if (!AppConfig.isBenchmark) {
                val noNetwork = stringResource(R.string.no_network)
                LaunchedEffect(Unit) {
                    runCatching { checkDownloadLocation() }
                    runCatching { checkAppLinkVerify() }
                    if (hasNetwork) {
                        runSuspendCatching {
                            withIOContext {
                                AppUpdater.checkForUpdate()?.let { showNewVersion(it) }
                            }
                        }.onFailure {
                            snackbarState.showSnackbar(getString(R.string.update_failed, it.displayString()))
                        }
                    } else {
                        snackbarState.showSnackbar(noNetwork)
                    }
                }
            }

            LaunchedEffect(Unit) {
                Settings.enabledSecurity.valueFlow().collect {
                    window.setSecureScreen(it)
                }
            }
            if (isAuthenticationSupported()) {
                SecurityScreen(onError = { moveTaskToBack(true) }, modifier = Modifier.zIndex(1f))
            }

            val cannotParse = stringResource(R.string.error_cannot_parse_the_url)
            LaunchedEffect(Unit) {
                intentFlow.collect { intent ->
                    when (intent.action) {
                        Intent.ACTION_VIEW -> with(navigator) {
                            val uri = intent.data ?: return@collect
                            when (uri.scheme) {
                                SCHEME_FILE -> navToReader(uri.path!!)
                                SCHEME_CONTENT -> navToReader(uri.toString())
                                else -> {
                                    val url = uri.toString()
                                    if (!navWithUrl(url)) {
                                        val new = awaitInputText(initial = url, title = cannotParse)
                                        addTextToClipboard(new)
                                    }
                                }
                            }
                        }
                        Intent.ACTION_SEND -> with(navigator) {
                            val type = intent.type
                            if ("text/plain" == type) {
                                val keyword = intent.getStringExtra(Intent.EXTRA_TEXT)
                                if (keyword != null && !navWithUrl(keyword)) {
                                    navigate(ListUrlBuilder(keyword = keyword).asDst())
                                }
                            } else if (type != null && type.startsWith("image/")) {
                                val uri = intent.getParcelableExtraCompat<Uri>(Intent.EXTRA_STREAM)
                                if (null != uri) {
                                    val hash = withIOContext { uri.toOkioPath().sha1() }
                                    navigate(
                                        ListUrlBuilder(
                                            mode = ListUrlBuilder.MODE_IMAGE_SEARCH,
                                            hash = hash,
                                        ).asDst(),
                                    )
                                }
                            }
                        }
                        DownloadService.ACTION_START_DOWNLOADSCENE -> {
                            val args = intent.getBundleExtra(DownloadService.ACTION_START_DOWNLOADSCENE_ARGS)!!
                            if (args.getString(DownloadService.KEY_ACTION) == DownloadService.ACTION_CLEAR_DOWNLOAD_SERVICE) {
                                DownloadService.clear()
                            }
                            navigator.navigate(DownloadsScreenDestination)
                        }
                    }
                }
            }

            LaunchedEffect(Unit) {
                tipFlow.collectLatest {
                    snackbarState.showSnackbar(it)
                }
            }
            val warning = stringResource(R.string.metered_network_warning)
            val settings = stringResource(R.string.settings)
            val checkMeteredNetwork by Settings.meteredNetworkWarning.collectAsState()
            if (checkMeteredNetwork) {
                LaunchedEffect(Unit) {
                    if (connectivityManager.isActiveNetworkMetered) {
                        if (isAtLeastQ) {
                            val ret = snackbarState.showSnackbar(warning, settings, true)
                            if (ret == SnackbarResult.ActionPerformed) {
                                val panelIntent = Intent(android.provider.Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                                startActivity(panelIntent)
                            }
                        } else {
                            snackbarState.showSnackbar(warning)
                        }
                    }
                }
            }
            val snackMessage = stringResource(R.string.clipboard_gallery_url_snack_message)
            val snackAction = stringResource(R.string.clipboard_gallery_url_snack_action)
            LifecycleResumeEffect(scope) {
                val job = scope.launch {
                    delay(300)
                    val text = clipboardManager.getUrlFromClipboard(applicationContext)
                    val hashCode = text?.hashCode() ?: 0
                    if (text != null && hashCode != 0 && Settings.clipboardTextHashCode != hashCode) {
                        val result1 = GalleryDetailUrlParser.parse(text, false)
                        var launch: (() -> Unit)? = null
                        if (result1 != null) {
                            launch = { navigator.navigate(result1.gid asDstWith result1.token) }
                        }
                        val result2 = GalleryPageUrlParser.parse(text, false)
                        if (result2 != null) {
                            launch = { navigator.navigate(ProgressScreenDestination(result2.gid, result2.pToken, result2.page)) }
                        }
                        launch?.let {
                            val ret = snackbarState.showSnackbar(snackMessage, snackAction, true)
                            if (ret == SnackbarResult.ActionPerformed) it()
                        }
                    }
                    Settings.clipboardTextHashCode = hashCode
                }
                onPauseOrDispose { job.cancel() }
            }
            val currentDestination by navController.currentDestinationAsState()
            val drawerHandle = remember { mutableStateListOf<Long>() }
            var snackbarFabPadding by remember { mutableStateOf(0.dp) }
            val drawerEnabled = drawerHandle.isNotEmpty()
            val density = LocalDensity.current
            val windowWidth = with(density) { LocalWindowInfo.current.containerSize.width.toDp() }
            val adaptiveInfo = currentWindowAdaptiveInfoV2()
            val needSignIn by Settings.needSignIn.collectAsState()
            val launchPage by Settings.launchPage.collectAsState()
            val site by Settings.contentSource.collectAsState()
            // 抽屉底色跟当前源走；换源现在在内容页顶部的源标签条上做，抽屉不再承担切换
            var visualSite by remember { mutableIntStateOf(site) }
            // 每个源记住最后停在哪一页：切走再切回来不该被重置成第一项。
            // 必须放在这一层——放在抽屉内容里会在抽屉关闭时被销毁。
            val lastNavIndex = remember { mutableStateMapOf<Int, Int>() }
            LaunchedEffect(site) { if (visualSite != site) visualSite = site }
            // 每次拉开抽屉都跟真实设置对齐，避免上次切换没写完时胶囊和列表对不上
            LaunchedEffect(navDrawerState.isOpen) {
                if (navDrawerState.isOpen) visualSite = site
            }
            CompositionLocalProvider(
                LocalNavDrawerState provides navDrawerState,
                LocalSideSheetState provides sideSheetState,
                LocalDrawerHandle provides drawerHandle,
                LocalSnackBarHostState provides snackbarState,
                LocalSnackBarFabPadding provides animateDpAsState(snackbarFabPadding, label = "SnackbarFabPadding"),
                LocalWindowSizeClass provides adaptiveInfo.windowSizeClass,
            ) {
                Scaffold(
                    snackbarHost = {
                        SnackbarHost(
                            hostState = snackbarState,
                            modifier = Modifier.onGloballyPositioned {
                                with(density) {
                                    snackbarFabPadding = it.size.height.toDp()
                                }
                            },
                        )
                    },
                ) {
                    var minOffset by remember {
                        mutableFloatStateOf(-with(density) { DrawerDefaults.MaximumDrawerWidth.toPx() })
                    }
                    ModalNavigationDrawer(
                        drawerContent = {
                            ModalDrawerSheet(
                                drawerState = navDrawerState,
                                // 规范 §1.1：屏宽 84% 且不超过 320dp，窄屏上别再被压成 240dp
                                modifier = Modifier.widthIn(min = 280.dp, max = (windowWidth * 0.84f).coerceAtMost(320.dp))
                                    .onSizeChanged { minOffset = -it.width.toFloat() },
                                // 必须带 Top：只给 Start 时内容从屏幕最顶端排起，站点胶囊压在状态栏下面，
                                // 那一段正好被状态栏吃掉点击——表现就是「顶格了，按都按不到」。
                                windowInsets = WindowInsets.systemBars.only(WindowInsetsSides.Start + WindowInsetsSides.Top),
                            ) {
                                val scrollState = rememberScrollState()
                                val drawerAccent by animateColorAsState(
                                    targetValue = SiteAccent.of(visualSite),
                                    animationSpec = tween(durationMillis = 380),
                                    label = "drawerAccent",
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .background(
                                            Brush.verticalGradient(
                                                0f to drawerAccent.copy(alpha = 0.08f),
                                                0.30f to Color.Transparent,
                                                1f to Color.Transparent,
                                            ),
                                        ),
                                ) {
                                    Column(
                                        modifier = Modifier.verticalScroll(scrollState)
                                            .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Bottom)),
                                    ) {
                                        // 下载徽标：当前站点的进行中数 / 总数，空状态不显示。
                                        // 数据来自 DownloadManager 的既有索引 + notifyFlow，不新开查询。
                                        val downloadBadge by produceState<String?>(initialValue = null, visualSite) {
                                            // DownloadManager 的 object 初始化里有 checkNotMainThread()：
                                            // 在组合（主线程）里第一次触碰会抛 ExceptionInInitializerError。
                                            // 所以**第一次触碰也要在后台**——连 isInitialized 都不能在主线程读。
                                            val siteKey = Sites.keyOf(visualSite)
                                            suspend fun recompute() {
                                                value = runCatching {
                                                    withContext(Dispatchers.Default) {
                                                        if (!DownloadManager.isInitialized) {
                                                            // 日志口径和 AUTO-NEXT 一致：判据只看这一行，
                                                            // 不用去抢「下载中」那一两秒的截图
                                                            com.hippo.ehviewer.util.AppLog.i(
                                                                "DRAWER-BADGE",
                                                                "site=$siteKey text=null active=- total=- reason=未初始化",
                                                            )
                                                            null
                                                        } else {
                                                            val (downloading, total) =
                                                                countDrawerDownloads(DownloadManager.downloadInfoList, siteKey)
                                                            val text = drawerDownloadBadge(downloading, total)
                                                            com.hippo.ehviewer.util.AppLog.i(
                                                                "DRAWER-BADGE",
                                                                "site=$siteKey text=${text ?: "-"} active=$downloading total=$total",
                                                            )
                                                            text
                                                        }
                                                    }
                                                }.getOrNull()
                                            }
                                            recompute()
                                            // 下载状态变化时重算；SharedFlow 没有 replay，丢掉一次会被下一次带回
                                            runCatching {
                                                DownloadManager.notifyFlow.collect { recompute() }
                                            }
                                        }
                                        // 全局三页：收藏、历史、下载都是六源合并的，不随当前源变化（规范 §1.3）
                                        NavigationDrawerItem(
                                            label = { Text(text = stringResource(id = R.string.all_favourites)) },
                                            selected = currentDestination == UnifiedFavoritesScreenDestination,
                                            onClick = {
                                                navigator.navigate(UnifiedFavoritesScreenDestination)
                                                closeDrawer()
                                            },
                                            modifier = Modifier.padding(horizontal = 12.dp),
                                            icon = { Icon(Icons.Default.Favorite, contentDescription = null) },
                                        )
                                        NavigationDrawerItem(
                                            label = { Text(text = stringResource(id = R.string.history)) },
                                            selected = currentDestination == UnifiedHistoryScreenDestination,
                                            onClick = {
                                                navigator.navigate(UnifiedHistoryScreenDestination)
                                                closeDrawer()
                                            },
                                            modifier = Modifier.padding(horizontal = 12.dp),
                                            icon = { Icon(Icons.Default.History, contentDescription = null) },
                                        )
                                        NavigationDrawerItem(
                                            label = { Text(text = stringResource(id = R.string.downloads)) },
                                            selected = currentDestination == UnifiedDownloadsScreenDestination,
                                            onClick = {
                                                navigator.navigate(UnifiedDownloadsScreenDestination)
                                                closeDrawer()
                                            },
                                            modifier = Modifier.padding(horizontal = 12.dp),
                                            icon = { Icon(Icons.Default.Download, contentDescription = null) },
                                            badge = downloadBadge?.let { text ->
                                                {
                                                    Text(
                                                        text = text,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            },
                                        )
                                        NavigationDrawerItem(
                                            label = { Text(text = stringResource(id = R.string.more)) },
                                            selected = false,
                                            onClick = { showMoreEntries = true },
                                            modifier = Modifier.padding(horizontal = 12.dp),
                                            icon = { Icon(Icons.Default.MoreHoriz, contentDescription = null) },
                                        )
                                    }
                                    if (showMoreEntries) {
                                        // 各站二级入口汇总：一张固定的清单，不随当前源变。
                                        AlertDialog(
                                            onDismissRequest = { showMoreEntries = false },
                                            confirmButton = {
                                                TextButton(onClick = { showMoreEntries = false }) {
                                                    Text(text = stringResource(id = R.string.done_close))
                                                }
                                            },
                                            text = {
                                                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                                                    Sites.all.forEach { site ->
                                                        // 只有「主页」没有二级页的站（绅士漫画）整组不出现，别留一个空标题
                                                        val entries = navItemsOf(site, PicacgRepository.signedIn()).drop(1)
                                                        if (entries.isEmpty()) return@forEach
                                                        Text(
                                                            text = sourceLabelOf(site),
                                                            style = MaterialTheme.typography.labelLarge,
                                                            color = MaterialTheme.colorScheme.primary,
                                                            modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                                                        )
                                                        // 每站的「首页/主页」就是顶部标签条切过去的那一页，这里不再列一遍
                                                        // （用户 12-12：很多东西本来就是主页，分开摆没意义）
                                                        entries.forEach { entry ->
                                                            ListItem(
                                                                headlineContent = { Text(text = stringResource(id = entry.label)) },
                                                                leadingContent = { Icon(imageVector = entry.icon, contentDescription = null) },
                                                                modifier = Modifier.clickable {
                                                                    showMoreEntries = false
                                                                    closeDrawer()
                                                                    navigator.navigate(entry.direction)
                                                                },
                                                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                                            )
                                                        }
                                                    }
                                                }
                                            },
                                        )
                                    }
                                    // 抽屉左下角两个纯图标：账号、设置。
                                    // 账号从搜索栏移到这里（用户 12-11：搜索条里挂头像太割裂，账号归账号）；
                                    // 贴着底部系统栏 inset，手势条机型上不会被挡住。
                                    Row(
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Bottom))
                                            .padding(start = 8.dp, bottom = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        IconButton(
                                            onClick = {
                                                navigator.navigate(AccountsScreenDestination)
                                                closeDrawer()
                                            },
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.AccountCircle,
                                                contentDescription = stringResource(id = R.string.settings_accounts),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                navigator.navigate(SettingsScreenDestination)
                                                closeDrawer()
                                            },
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Settings,
                                                contentDescription = stringResource(id = R.string.settings),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        },
                        drawerState = navDrawerState,
                        // 只在抽屉开着时允许手势（用来划回去）。关着时必须关掉：
                        // 否则抽屉的横向拖拽会把「右滑回上一站」整个吃掉，
                        // pager 收不到，表现就是回不到左边的源（12-12 巡检红的那条）。
                        gesturesEnabled = navDrawerState.isOpen || (drawerEnabled && sideSheetState.isClosed && false),
                    ) {
                        val radius by remember {
                            snapshotFlow {
                                val step = calculateFraction(minOffset, 0f, navDrawerState.currentOffset)
                                with(density) { lerp(0, 10, step).dp.toPx() }
                            }
                        }.collectAsState(0f)
                        MutableSideSheet(
                            drawerState = sideSheetState,
                            modifier = Modifier.graphicsLayer {
                                if (radius != 0f) {
                                    renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
                                    shape = RectangleShape
                                    clip = true
                                }
                            },
                            enabled = drawerEnabled,
                        ) {
                            SharedTransitionLayout {
                                CompositionLocalProvider(LocalSharedTransitionScope provides this) {
                                    // 换源会让 NavHost 带着新的 start 重建，所以「上次停在哪一页」必须
                                    // 参与 start 的计算，光在 onSwitch 里 navigate 一次会被重建冲掉。
                                    // 起点固定成「六源连页」这一页：切源只在页内滑，不再重建导航图，
                                    // 也就不会出现「切源后返回栈/抽屉项跟着换」的混乱。
                                    val start = when {
                                        needSignIn -> SignInScreenDestination
                                        !hasNetwork -> DownloadsScreenDestination
                                        else -> SourcePagerScreenDestination
                                    }
                                    DestinationsNavHost(
                                        navGraph = NavGraphs.root,
                                        start = start,
                                        defaultTransitions = rememberEhNavAnim(),
                                        navController = navController,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (savedInstanceState == null) {
            if (intent.action != Intent.ACTION_MAIN) {
                onNewIntent(intent)
            }
        }
    }

    private suspend fun DialogState.checkAppLinkVerify() {
        if (isAtLeastS && !Settings.appLinkVerifyTip) {
            val manager = getSystemService(DomainVerificationManager::class.java)
            val packageName = packageName
            val userState = manager.getDomainVerificationUserState(packageName) ?: return
            val hasUnverified = userState.hostToStateMap.values.any { it == DOMAIN_STATE_NONE }
            if (hasUnverified) {
                // 弹一次就记下。原来只在勾「不再显示」时才记，于是取消一次下次开应用
                // 还得再关一遍；另外原来不管点确认还是取消都会跳系统设置，取消也跳。
                val confirmed = runCatching {
                    awaitConfirmationOrCancel(
                        confirmText = R.string.open_settings,
                        title = R.string.app_link_not_verified_title,
                    ) {
                        Text(
                            text = stringResource(id = R.string.app_link_not_verified_message),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }.isSuccess
                Settings.appLinkVerifyTip = true
                if (confirmed) {
                    try {
                        val intent = Intent(
                            android.provider.Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS,
                            "package:$packageName".toUri(),
                        )
                        startActivity(intent)
                    } catch (_: Throwable) {
                        val intent = Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            "package:$packageName".toUri(),
                        )
                        startActivity(intent)
                    }
                }
            }
        }
    }

    fun showTip(message: String, useToast: Boolean = false) {
        if (useToast || !tipFlow.tryEmit(message)) {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onProvideAssistContent(outContent: AssistContent?) {
        super.onProvideAssistContent(outContent)
        shareUrl?.let { outContent?.webUri = it.toUri() }
    }
}

val LocalNavDrawerState = compositionLocalOf<DrawerState> { error("CompositionLocal LocalNavDrawerState not present!") }

val LocalDrawerHandle = compositionLocalOf<SnapshotStateList<Long>> { error("CompositionLocal LocalDrawerHandle not present!") }
val LocalSnackBarHostState = compositionLocalOf<SnackbarHostState> { error("CompositionLocal LocalSnackBarHostState not present!") }
val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope> { error("CompositionLocal LocalSharedTransitionScope not present!") }

@Composable
fun DrawerHandle(enabled: Boolean) {
    if (enabled) {
        val current = currentCompositeKeyHashCode
        val handle = LocalDrawerHandle.current
        DisposableEffect(current) {
            handle.add(current)
            onDispose {
                handle.remove(current)
            }
        }
    }
}
