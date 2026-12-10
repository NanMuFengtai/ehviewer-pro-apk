package com.hippo.ehviewer.ios

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.crossfade
import com.ehviewer.core.download.QueueItem
import com.ehviewer.core.source.QueryMode
import com.ehviewer.core.source.eh.EhFavoritesApi
import com.ehviewer.core.source.SourceHttp
import com.ehviewer.core.source.SourceResponse
import com.ehviewer.core.source.picacg.PicacgCredentialStore
import com.ehviewer.core.source.picacg.PicacgFake
import com.ehviewer.core.source.picacg.PicacgId
import com.ehviewer.core.source.picacg.PicacgSession
import com.ehviewer.core.source.SourceId
import com.ehviewer.core.source.SourceQuery
import com.ehviewer.core.source.search.QueryMapping
import com.ehviewer.core.source.search.ResearchSource
import com.hippo.ehviewer.ios.download.CbzExporter
import com.hippo.ehviewer.ios.download.ChapterFixture
import com.hippo.ehviewer.ios.download.CbzShare
import com.hippo.ehviewer.ios.download.DownloadDirs
import com.hippo.ehviewer.ios.download.DownloadLayout
import com.hippo.ehviewer.ios.download.DownloadState
import com.hippo.ehviewer.ios.download.DownloadStore
import com.hippo.ehviewer.ios.download.IosDownloadQueue
import com.hippo.ehviewer.ios.download.IosDownloader
import com.hippo.ehviewer.ios.download.PagesManifest
import com.hippo.ehviewer.ios.net.IosLog
import com.hippo.ehviewer.ios.source.AuthedPicacgHttp
import com.hippo.ehviewer.ios.source.CoreSources
import com.hippo.ehviewer.ios.source.IosPicacg
import com.hippo.ehviewer.ios.source.IosPicacgCredentialStore
import com.hippo.ehviewer.ios.source.coreSourceId
import com.hippo.ehviewer.ios.source.NhentaiApi
import com.hippo.ehviewer.ios.source.ReadProgress
import com.hippo.ehviewer.ios.source.Site
import com.hippo.ehviewer.ios.source.installPlatformSources
import com.hippo.ehviewer.ios.source.smokeOffline
import com.hippo.ehviewer.ios.source.smokeRoute
import com.hippo.ehviewer.ios.source.toResearchSource
import com.hippo.ehviewer.ios.store.Account
import com.hippo.ehviewer.ios.store.LocalFavoritesStore
import com.hippo.ehviewer.ios.store.Prefs
import com.hippo.ehviewer.ios.ui.DetailScreen
import com.hippo.ehviewer.ios.ui.DownloadsScreen
import com.hippo.ehviewer.ios.ui.GalleryListPage
import com.hippo.ehviewer.ios.ui.HistoryScreen
import com.hippo.ehviewer.ios.ui.ListMode
import com.hippo.ehviewer.ios.ui.LocalFavoritesScreen
import com.hippo.ehviewer.ios.ui.NextChapterPrefetch
import com.hippo.ehviewer.ios.ui.LoginScreen
import com.hippo.ehviewer.ios.ui.PageRef
import com.hippo.ehviewer.ios.ui.PicacgFavoritesScreen
import com.hippo.ehviewer.ios.ui.ReaderPrefs
import com.hippo.ehviewer.ios.ui.TapInvert
import com.hippo.ehviewer.ios.ui.ReaderScreen
import com.hippo.ehviewer.ios.ui.ResearchNoticeBar
import com.hippo.ehviewer.ios.ui.FakeImageFetcher
import com.hippo.ehviewer.ios.ui.FavoriteMenu
import com.hippo.ehviewer.ios.ui.FakeImageMapper
import com.hippo.ehviewer.ios.ui.ResearchSheet
import com.hippo.ehviewer.ios.ui.SettingsScreen
import com.hippo.ehviewer.ios.ui.SourceDetailScreen
import com.hippo.ehviewer.ios.ui.SourceListScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path.Companion.toPath

sealed interface Screen {
    data object Main : Screen
    data class Detail(val site: Site, val id: Long, val token: String, val title: String) : Screen
    data class Reader(
        val site: Site,
        val id: Long,
        val title: String,
        val pages: List<PageRef>,
        /** 多话本：当前第几话（0 基）与章节名；单话本留空。 */
        val chapterIndex: Int = 0,
        val chapterTitles: List<String> = emptyList(),
        /**
         * 下载目录/清单用的字符串 gallery id。
         *
         * picacg 的 id 装不进 [id]，下载目录是按完整 24 位十六进制登记的；
         * 空串表示「和 [id] 一样」（hitomi/绅漫 的老行为）。
         */
        val token: String = "",
    ) : Screen

    data object Login : Screen
    data object History : Screen
    data object Settings : Screen

    /** 本地收藏。按当前站点隔离，和 Android 的本地收藏一致。 */
    data class LocalFavorites(val site: Site) : Screen

    /** 网络收藏（站点账号那边）。目前只有哔咔有。 */
    data class NetworkFavorites(val site: Site) : Screen

    /** 下载页。五站共用、按当前站点隔离。 */
    data class Downloads(val site: Site) : Screen

    /** 冒烟：单独渲染收藏菜单（E 站 10 夹 / 未登录 / nhentai 单行开关）。 */
    data class FavProbe(val guest: Boolean, val nhentai: Boolean) : Screen
}

private data class NavEntry(val label: String, val icon: ImageVector)

/** 每个站点的抽屉导航项，和 Android 的 navItemsOf 对齐。 */
private fun navItemsOf(site: Site): List<NavEntry> = when (site) {
    Site.EHENTAI -> listOf(
        NavEntry("主页", Icons.Default.Home),
        NavEntry("收藏", Icons.Default.Favorite),
        NavEntry("本地收藏", Icons.Default.FavoriteBorder),
        NavEntry("下载", Icons.Default.Download),
        NavEntry("历史", Icons.Default.History),
        NavEntry("设置", Icons.Default.Settings),
    )

    Site.NHENTAI -> listOf(
        NavEntry("主页", Icons.Default.Home),
        NavEntry("热门", Icons.Default.Whatshot),
        NavEntry("收藏", Icons.Default.Favorite),
        NavEntry("本地收藏", Icons.Default.FavoriteBorder),
        NavEntry("下载", Icons.Default.Download),
        NavEntry("历史", Icons.Default.History),
        NavEntry("设置", Icons.Default.Settings),
    )

    // hitomi 没有账号体系，只有本地收藏
    Site.HITOMI -> listOf(
        NavEntry("主页", Icons.Default.Home),
        NavEntry("热门", Icons.Default.Whatshot),
        NavEntry("本地收藏", Icons.Default.FavoriteBorder),
        NavEntry("下载", Icons.Default.Download),
        NavEntry("历史", Icons.Default.History),
        NavEntry("设置", Icons.Default.Settings),
    )

    Site.JMCOMIC -> listOf(
        NavEntry("主页", Icons.Default.Home),
        NavEntry("收藏", Icons.Default.Favorite),
        NavEntry("本地收藏", Icons.Default.FavoriteBorder),
        NavEntry("下载", Icons.Default.Download),
        NavEntry("历史", Icons.Default.History),
        NavEntry("设置", Icons.Default.Settings),
    )

    // 哔咔：必须登录、一本书多话。没有账号时列表/详情会给「需要登录」；
    // 本地收藏/下载/历史照旧，和别的 core 源一样
    Site.PICACG -> listOf(
        NavEntry("主页", Icons.Default.Home),
        NavEntry("热门", Icons.Default.Whatshot),
        // 哔咔的网络收藏（站点那边），和下面「本地收藏」是两条独立的轴
        NavEntry("网络收藏", Icons.Default.Favorite),
        NavEntry("本地收藏", Icons.Default.FavoriteBorder),
        NavEntry("下载", Icons.Default.Download),
        NavEntry("历史", Icons.Default.History),
        NavEntry("设置", Icons.Default.Settings),
    )

    // 绅士漫画：没有账号/收藏，也没有热门榜，分类在列表页的 chips 里切
    Site.HTMANGA -> listOf(
        NavEntry("主页", Icons.Default.Home),
        NavEntry("本地收藏", Icons.Default.FavoriteBorder),
        NavEntry("下载", Icons.Default.Download),
        NavEntry("历史", Icons.Default.History),
        NavEntry("设置", Icons.Default.Settings),
    )
}

@Composable
fun App() {
    Account.load()
    // 把 core 的源装进 iOS（传输层是 Ktor Darwin），必须在任何列表请求之前
    installPlatformSources()
    // 上次被系统杀掉时状态会停在「下载中」，开 App 先统一改成「已暂停」
    DownloadStore.markInterruptedAsPaused()
    // 文件其实完整、状态却停在暂停/失败的（续传时被系统杀过），校正成「已完成」
    DownloadStore.repairCompleted()
    // 冒烟排查用：把开关状态写进诊断日志（正式包 DSH_DIAG 不开，不留痕迹）
    IosLog.append("[smoke] offline=${smokeOffline()}")

    setSingletonImageLoaderFactory { context ->
        // 冒烟断网模式：不发网络请求、也不许用 Coil 自己的磁盘/内存缓存。
        // 这样「页面还能显示」就只可能是读了下载目录里的本地文件（`PageRef.localPath`）。
        val offline = smokeOffline()
        val builder = ImageLoader.Builder(context)
            .components {
                // picacg 假数据的 fake-image: 地址：Mapper 先把它换成 FakeImageData，
                // 否则 Ktor 的 String→Url Mapper 会把它当成 URL 交给 NSURLSession（-1002）
                add(FakeImageMapper())
                add(FakeImageFetcher.Factory())
                if (!offline) add(KtorNetworkFetcherFactory())
            }
            .crossfade(true)
        if (offline) {
            builder.memoryCache(null).diskCache(null)
        }
        builder.build()
    }

    var dark by remember { mutableStateOf(Prefs.getString("theme.dark") == "1") }

    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            AppRoot(dark) { value ->
                dark = value
                Prefs.putString("theme.dark", if (value) "1" else "0")
            }
        }
    }
}

@Composable
private fun AppRoot(darkTheme: Boolean, onDarkThemeChange: (Boolean) -> Unit) {
    // 模拟器冒烟用：DSH_SMOKE_ROUTE=hitomi / hitomi-detail 时直接落到目标页，
    // 正式包里 smokeRoute() 恒为 null，行为不变
    val route = remember { smokeRoute() }
    var screen by remember {
        mutableStateOf<Screen>(
            if (route == "hitomi-detail" || route == "hitomi-related") {
                Screen.Detail(Site.HITOMI, 4380650L, "4380650", "")
            } else {
                Screen.Main
            },
        )
    }
    var site by remember {
        mutableStateOf(
            when {
                route?.startsWith("hitomi") == true -> Site.HITOMI
                route?.startsWith("htmanga") == true -> Site.HTMANGA
                else -> Site.EHENTAI
            },
        )
    }
    var navIndex by remember { mutableIntStateOf(0) }
    // 从详情进阅读器时记住来源：阅读器返回应该回详情（Android 也是这样），
    // 从冒烟路由直接进阅读器时是 null，返回照旧回主列表
    var readerParent by remember { mutableStateOf<Screen?>(null) }
    // 从收藏页/历史页进详情时记住来源：详情返回应该回那一页。
    // 这条不是礼节问题——收藏页进详情取消收藏后，返回得回收藏页才能看到「少了一条」
    var detailParent by remember { mutableStateOf<Screen?>(null) }
    // 换源重搜：非 null 时弹出源选择框；notice 是被切过去那页顶部的降级提示
    var researchQuery by remember { mutableStateOf<String?>(null) }
    var researchNotice by remember { mutableStateOf<String?>(null) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    // DSH_SMOKE_ROUTE=htmanga / -detail / -read：绅士漫画的列表/详情/阅读器
    LaunchedEffect(route) {
        if (route == null || !route.startsWith("htmanga")) return@LaunchedEffect
        if (route == "htmanga") {
            screen = Screen.Main
            return@LaunchedEffect
        }
        val page = runCatching {
            CoreSources.list(
                SourceId.HTMANGA,
                SourceQuery(mode = QueryMode.LATEST, page = 0, pageSize = 20),
            )
        }.getOrNull() ?: return@LaunchedEffect
        val first = page.galleries.firstOrNull() ?: return@LaunchedEffect
        val id = first.id.toLongOrNull() ?: 0L
        if (route == "htmanga-detail" || route == "htmanga-related") {
            screen = Screen.Detail(Site.HTMANGA, id, first.id, first.title)
            return@LaunchedEffect
        }
        val detail = runCatching { CoreSources.detail(SourceId.HTMANGA, first.id) }.getOrNull()
            ?: return@LaunchedEffect
        val pages = detail.pages.map { img ->
            PageRef(url = img.primaryUrl, width = img.width, height = img.height, headers = img.headers)
        }
        screen = if (pages.isEmpty()) {
            Screen.Detail(Site.HTMANGA, id, first.id, detail.gallery.title)
        } else {
            Screen.Reader(Site.HTMANGA, id, detail.gallery.title, pages)
        }
    }

    // DSH_SMOKE_ROUTE=hitomi-search：带一个命名空间搜索词进 H 站列表，
    // 验 core 的 `female:xxx` 语法在 iOS 上也能走通（不是普通文本搜索）
    LaunchedEffect(route) {
        if (route != "hitomi-search") return@LaunchedEffect
        navIndex = 0
        screen = Screen.Main
        searchRequest = "female:sole female"
        searchSeq += 1
    }

    // DSH_SMOKE_ROUTE=research-sheet：H 站搜一个命名空间词后弹出「换源」选择框
    LaunchedEffect(route) {
        if (route != "research-sheet") return@LaunchedEffect
        site = Site.HITOMI
        navIndex = 0
        screen = Screen.Main
        searchRequest = "female:sole female"
        searchSeq += 1
        researchQuery = "female:sole female"
    }

    // DSH_SMOKE_ROUTE=research-htmanga：同一个词切到绅士漫画
    // （走 core 的映射：`female:x` 降级成裸词，顶部显示降级提示）
    LaunchedEffect(route) {
        if (route != "research-htmanga") return@LaunchedEffect
        val mapped = QueryMapping.map(
            raw = "female:sole female",
            target = ResearchSource.HTMANGA,
            origin = ResearchSource.HITOMI,
        )
        site = Site.HTMANGA
        navIndex = 0
        screen = Screen.Main
        researchNotice = mapped.notices.firstOrNull()
        searchRequest = mapped.text
        searchSeq += 1
    }

    // DSH_SMOKE_ROUTE=hitomi-resume / -resume-read：预置第 6 页进度（0-based 5）
    // 详情页应显示「續讀 6」，阅读器应直接落 6/18
    LaunchedEffect(route) {
        if (route != "hitomi-resume" && route != "hitomi-resume-read") return@LaunchedEffect
        ReadProgress.write(Site.HITOMI, 4380650L, 5)
        // 前面的路由会把阅读器切到双页/自动翻页，这里显式改回单页再截图
        ReaderPrefs.horizontal = true
        ReaderPrefs.twoPage = false
        ReaderPrefs.autoPage = false
        val detail = runCatching { CoreSources.detail(SourceId.HITOMI, "4380650") }.getOrNull()
            ?: return@LaunchedEffect
        if (route == "hitomi-resume") {
            screen = Screen.Detail(Site.HITOMI, 4380650L, "4380650", detail.gallery.title)
        } else {
            val pages = detail.pages.map { img ->
                PageRef(url = img.primaryUrl, width = img.width, height = img.height, headers = img.headers)
            }
            screen = Screen.Reader(Site.HITOMI, 4380650L, detail.gallery.title, pages)
        }
    }

    // DSH_SMOKE_ROUTE=hitomi-fav / local-favs：本地收藏。
    // hitomi 没有账号体系，只有本地这一条轴；详情页按钮应显示「已收藏」，
    // 收藏页应按站点隔离列出这一本（封面带头，hitomi 的缩略图要 Referer）。
    LaunchedEffect(route) {
        if (route != "hitomi-fav" && route != "local-favs") return@LaunchedEffect
        val d = runCatching { CoreSources.detail(SourceId.HITOMI, "4380650") }.getOrNull()
            ?: return@LaunchedEffect
        LocalFavoritesStore.add(
            site = Site.HITOMI,
            id = 4380650L,
            token = "4380650",
            title = d.gallery.title,
            thumb = d.gallery.cover?.primaryUrl.orEmpty(),
            headers = d.gallery.cover?.headers.orEmpty(),
        )
        screen = if (route == "hitomi-fav") {
            Screen.Detail(Site.HITOMI, 4380650L, "4380650", d.gallery.title)
        } else {
            Screen.LocalFavorites(Site.HITOMI)
        }
    }

    // DSH_SMOKE_ROUTE=hitomi-unfav / local-favs-empty：删掉本地收藏后的两张图。
    // 前一条看详情按钮回到「收藏」，后一条看收藏页空态
    // （收藏页的删除入口在「编辑」里的 ✕，走的是同一个 LocalFavoritesStore.remove）
    LaunchedEffect(route) {
        if (route != "hitomi-unfav" && route != "local-favs-empty") return@LaunchedEffect
        LocalFavoritesStore.remove(Site.HITOMI, 4380650L)
        val title = runCatching { CoreSources.detail(SourceId.HITOMI, "4380650") }.getOrNull()
            ?.gallery?.title.orEmpty()
        screen = if (route == "hitomi-unfav") {
            Screen.Detail(Site.HITOMI, 4380650L, "4380650", title)
        } else {
            Screen.LocalFavorites(Site.HITOMI)
        }
    }

    // DSH_SMOKE_ROUTE=download-hitomi：M1 还没有下载 UI，直接调引擎把 4383139（6 页）下下来，
    // 然后进阅读器截图。文件清单由 workflow 在产物里列（Application Support 不在 Documents 里）。
    LaunchedEffect(route) {
        if (route != "download-hitomi") return@LaunchedEffect
        // 每轮从干净状态跑，避免上一轮的断点让「下完 6 页」看起来像没下
        DownloadStore.remove(Site.HITOMI, "4383139")
        IosDownloader.download(Site.HITOMI, SourceId.HITOMI, "4383139")
        val refs = localReaderPages(Site.HITOMI, "4383139")
        if (refs != null) {
            screen = Screen.Reader(Site.HITOMI, 4383139L, DownloadStore.titleOf(Site.HITOMI, "4383139"), refs)
        }
    }

    // DSH_SMOKE_ROUTE=hitomi-read-local：页表从下载目录的 pages.json 还原，每页带 localPath，
    // 并且**把 URL 换成不可解析的探针地址** —— 图还能出来就只能是本地文件的功劳。
    LaunchedEffect(route) {
        if (route != "hitomi-read-local") return@LaunchedEffect
        val refs = localReaderPages(Site.HITOMI, "4383139", withLocalPath = true, probeUrls = true)
            ?: return@LaunchedEffect
        screen = Screen.Reader(Site.HITOMI, 4383139L, DownloadStore.titleOf(Site.HITOMI, "4383139"), refs)
    }

    // DSH_SMOKE_ROUTE=hitomi-net-offline：对照组。同样的探针 URL、同样的页表，
    // 但既不带 localPath 也不许读本地（allowLocalFiles=false）→ 必须报错。
    LaunchedEffect(route) {
        if (route != "hitomi-net-offline") return@LaunchedEffect
        val refs = localReaderPages(Site.HITOMI, "4383139", withLocalPath = false, probeUrls = true)
            ?: return@LaunchedEffect
        screen = Screen.Reader(Site.HITOMI, 4383139L, DownloadStore.titleOf(Site.HITOMI, "4383139"), refs)
    }

    // M2：下载页 / 详情页下载区。三条都先确保 4383139 已下载（同一安装里前面路由可能已经下过）。
    LaunchedEffect(route) {
        if (route != "downloads-page" && route != "downloads-paused" && route != "hitomi-dl-detail") {
            return@LaunchedEffect
        }
        ensureSmokeDownload()
        if (route == "downloads-paused") {
            // 只截图用：把状态摆成「暂停在第 3/6 页」，验暂停态的按钮和进度条
            DownloadStore.setState(Site.HITOMI, SMOKE_DOWNLOAD_ID, DownloadState.PAUSED)
            DownloadStore.setProgress(Site.HITOMI, SMOKE_DOWNLOAD_ID, 3, 6)
        }
        screen = if (route == "hitomi-dl-detail") {
            Screen.Detail(
                Site.HITOMI,
                SMOKE_DOWNLOAD_ID.toLong(),
                SMOKE_DOWNLOAD_ID,
                DownloadStore.titleOf(Site.HITOMI, SMOKE_DOWNLOAD_ID),
            )
        } else {
            Screen.Downloads(Site.HITOMI)
        }
    }

    // DSH_SMOKE_ROUTE=downloads-cbz：下载 → 导出 CBZ → 弹系统分享面板（M4）
    LaunchedEffect(route) {
        if (route != "downloads-cbz") return@LaunchedEffect
        ensureSmokeDownload()
        runCatching { CbzExporter.export(Site.HITOMI, SMOKE_DOWNLOAD_ID, SourceId.HITOMI) }
            .onSuccess { result ->
                IosLog.append(
                    "[cbz] smoke export files=${result.files.size} pages=${result.totalPages} bytes=${result.totalBytes}",
                )
                result.files.forEach { file ->
                    IosLog.append("[cbz] file ${file.path.substringAfterLast('/')} ${file.bytes}B entries=${file.entries.size}")
                }
                result.files.firstOrNull()?.path?.let { CbzShare.present(it) }
            }
            .onFailure { IosLog.append("[cbz] smoke export failed: ${it.message}") }
        screen = Screen.Downloads(Site.HITOMI)
    }

    // DSH_SMOKE_ROUTE=reader-errors-*：异常路径（缺页 / 截断 / 同尺寸坏图 / 清单损坏）。
    // 全部在下载目录里**构造**，不碰真下载；网络页用 invalid.invalid 探针，逼出错误态。
    LaunchedEffect(route) {
        val kind = when (route) {
            "reader-errors-missing" -> "missing"
            "reader-errors-corrupt" -> "corrupt"
            "reader-errors-broken" -> "broken"
            "reader-errors-manifest" -> "manifest"
            else -> return@LaunchedEffect
        }
        ensureSmokeDownload()
        val src = DownloadStore.dirPathOf(Site.HITOMI, SMOKE_DOWNLOAD_ID) ?: return@LaunchedEffect
        val fs = FileSystem.SYSTEM
        val good = runCatching { fs.read(src / "00000001.webp") { readByteArray() } }.getOrNull()
        if (good == null) {
            IosLog.append("[smoke] errors: 没有可复制的源页")
            return@LaunchedEffect
        }
        val gid = "err-$kind"
        val dir = (DownloadDirs.root() + "/$gid").toPath()
        runCatching {
            if (fs.exists(dir)) fs.deleteRecursively(dir)
            fs.createDirectories(dir)
            // 第 1、3 页永远是好图；第 2 页按 kind 造坏
            fs.write(dir / DownloadLayout.pageName(0, "webp")) { write(good) }
            fs.write(dir / DownloadLayout.pageName(2, "webp")) { write(good) }
            when (kind) {
                // 缺页：第 2 页根本不写
                "missing" -> Unit
                // 截断：只留 40%
                "corrupt" -> fs.write(dir / DownloadLayout.pageName(1, "webp")) {
                    write(good, 0, good.size * 2 / 5)
                }
                // 同尺寸坏图：字节数对得上、内容不是图，解码才会失败
                "broken" -> fs.write(dir / DownloadLayout.pageName(1, "webp")) {
                    write(ByteArray(good.size) { 0x5A })
                }
                // 清单损坏：页文件都在，只有 pages.json 写坏
                else -> fs.write(dir / DownloadLayout.pageName(1, "webp")) { write(good) }
            }
            val manifestPages = listOf(0, 1, 2).map { index ->
                PageRef(
                    url = "https://invalid.invalid/page-$index.webp",
                    width = 0,
                    height = 0,
                    headers = emptyMap(),
                    localPath = (dir / DownloadLayout.pageName(index, "webp")).toString(),
                )
            }
            if (kind == "manifest") {
                fs.write(dir / PagesManifest.FILE_NAME) { writeUtf8("{ 不是 json") }
            } else {
                // 清单记的是**好图**的字节数：页 2 一坏，完整性校验就该拦下来
                PagesManifest.write(
                    dir = dir,
                    site = "hitomi",
                    galleryId = gid,
                    title = "异常路径·$kind",
                    pages = manifestPages.map {
                        com.ehviewer.core.download.DownloadPage(
                            url = it.url,
                            headers = emptyMap(),
                            ext = "webp",
                        )
                    },
                    savedAt = 0L,
                    pageBytes = listOf(good.size.toLong(), good.size.toLong(), good.size.toLong()),
                )
            }
        }.onFailure { IosLog.append("[smoke] errors fixture failed: ${it.message}") }

        // 把构造目录登记进 DownloadStore（不登记的话阅读器读不到它）
        DownloadStore.register(Site.HITOMI, gid, "异常路径·$kind", gid)
        DownloadStore.setState(Site.HITOMI, gid, DownloadState.FINISHED)
        DownloadStore.setProgress(Site.HITOMI, gid, 3, 3)

        // 完整性校验的判据：坏页应该在读盘阶段被拦下（missing/corrupt），坏图则通过（大小对）
        val local = DownloadStore.localPages(Site.HITOMI, gid)
        IosLog.append("[smoke] errors kind=$kind localPages=${local?.size ?: "null"}")

        val pages = localReaderPages(Site.HITOMI, gid, probeUrls = true)
            ?: listOf(
                PageRef("https://invalid.invalid/fallback-1.webp", 0, 0),
                PageRef("https://invalid.invalid/fallback-2.webp", 0, 0),
            )
        // 缺页/截断时整本回网络（探针地址必然失败）；坏图本地路径还在，会走到解码失败
        // 坏图那条要落在第 2 页才看得到解码失败；其它三条第 1 页就会走网络错误页
        val startPage = if (kind == "broken") 1 else 0
        ReadProgress.write(Site.HITOMI, gid.hashCode().toLong(), startPage, chapter = null)
        screen = Screen.Reader(Site.HITOMI, gid.hashCode().toLong(), "异常路径·$kind", pages, token = gid)
    }

    // DSH_SMOKE_ROUTE=downloads-queue / -cancel：下载队列的确定性入口。
    //
    // 队列 = [4380650（18 页，真下，能看到「队列 1/2 + 进度」）, 999999999（**不存在的 gid**，必然失败）]：
    // 第 1 本证明「跑完 → 自动开始第 2 本」，第 2 本证明「失败只标那一本、不中断队列」。
    // 上一版用的是 999003，结果那是个真实存在的 hitomi 本、下成功了，等于没验到失败路径。
    LaunchedEffect(route) {
        if (route !in setOf("downloads-queue", "downloads-queue-cancel")) return@LaunchedEffect
        ensureSmokeDownload()
        runCatching {
            DownloadStore.register(Site.HITOMI, "999999999", "队列夹具·不存在的书", "hitomi/999999999-队列夹具")
            DownloadStore.setState(Site.HITOMI, "999999999", DownloadState.NONE)
            DownloadStore.setProgress(Site.HITOMI, "999999999", 0, 12)
        }.onFailure { IosLog.append("[smoke] queue fixture failed: ${it.message}") }
        // 取消那条要验「下到一半暂停」：先把 18 页那本删掉，强制重新下一遍，
        // 否则上一轮路由已经把它下完，暂停会落在「队列已经跑完」之后（第一版就是这样，等于没验到）。
        if (route == "downloads-queue-cancel") {
            DownloadStore.remove(Site.HITOMI, "4380650")
            IosLog.append("[smoke] queue cancel: 已清掉 4380650，强制重下")
        }
        IosDownloadQueue.enqueue(
            listOf(
                QueueItem(site = Site.HITOMI.name, galleryId = "4380650", title = "队列·18 页"),
                QueueItem(site = Site.HITOMI.name, galleryId = "999999999", title = "队列·不存在的书"),
            ),
        )
        IosLog.append("[smoke] queue route=$route items=2 queue=${IosDownloadQueue.state.value.total}")
        screen = Screen.Downloads(Site.HITOMI)
    }

    // 暂停 → 取消：3.5 秒时全部暂停（截图看「已暂停」），再 4 秒后取消清队
    LaunchedEffect(route) {
        if (route != "downloads-queue-cancel") return@LaunchedEffect
        delay(3_500)
        IosDownloadQueue.pause()
        delay(4_000)
        IosDownloadQueue.cancel()
    }

    // DSH_SMOKE_ROUTE=downloads-select / -export / -delete：下载页多选与批量操作的确定性入口。
    // 列表里放 4 本：真实下载（4383139，已下完）+ 两话本 + 两本只登记、不落文件的假条目，
    // 「全选」才有东西可选；假条目没有清单，导出会自己跳过，删除也只影响这几本。
    LaunchedEffect(route) {
        if (route !in setOf("downloads-select", "downloads-select-export", "downloads-select-delete")) {
            return@LaunchedEffect
        }
        ensureSmokeDownload()
        ensureTwoChapterFixture()
        runCatching {
            DownloadStore.register(Site.HITOMI, "999003", "选择夹具 A", "hitomi/999003-选择夹具A")
            DownloadStore.setState(Site.HITOMI, "999003", DownloadState.NONE)
            DownloadStore.setProgress(Site.HITOMI, "999003", 0, 12)
            DownloadStore.register(Site.HITOMI, "999004", "选择夹具 B", "hitomi/999004-选择夹具B")
            DownloadStore.setState(Site.HITOMI, "999004", DownloadState.NONE)
            DownloadStore.setProgress(Site.HITOMI, "999004", 0, 12)
        }.onFailure { IosLog.append("[smoke] downloads-select fixture failed: ${it.message}") }
        IosLog.append("[smoke] downloads-select route=$route entries=${DownloadStore.all(Site.HITOMI).size}")
        screen = Screen.Downloads(Site.HITOMI)
    }

    // DSH_SMOKE_ROUTE=auto-next / -touch / -last / -off：读完自动进下一话的四条判据。
    // 夹具是两话各 3 页（`ensureTwoChapterFixture`），四条都停在第 3 页：
    //   auto-next        开 → 2.1 秒后切到下一话第 1 页
    //   auto-next-touch  开 → 1.2 秒时碰屏 → 取消（reason=碰屏），不切话
    //   auto-next-last   开 → 停在最后一话末页 → 不跳（reason=已是最后一话）
    //   auto-next-off    关 → 不跳（reason=设置已关）
    LaunchedEffect(route) {
        if (route !in setOf("auto-next", "auto-next-touch", "auto-next-last", "auto-next-off")) {
            return@LaunchedEffect
        }
        val chapters = ensureTwoChapterFixture() ?: return@LaunchedEffect
        val index = if (route == "auto-next-last") chapters.size - 1 else 0
        ReaderPrefs.horizontal = true
        ReaderPrefs.twoPage = false
        ReaderPrefs.autoPage = false
        // 开关只看这一条：其余三条都要开着，否则「不跳」的结论会被 DISABLED 顶掉
        ReaderPrefs.autoNextChapter = route != "auto-next-off"
        // 停在第 3 页（3 页一话的末页）
        ReadProgress.write(Site.HITOMI, SMOKE_CHAPTER_ID.toLong(), 2, chapter = index)
        val refs = chapterReaderPages(Site.HITOMI, SMOKE_CHAPTER_ID, index) ?: return@LaunchedEffect
        IosLog.append("[smoke] auto-next route=$route chapter=${index + 1}/${chapters.size} start=2")
        screen = Screen.Reader(
            site = Site.HITOMI,
            id = SMOKE_CHAPTER_ID.toLong(),
            title = "测试多话本",
            pages = refs,
            chapterIndex = index,
            chapterTitles = chapters.map { it.title },
        )
    }

    // DSH_SMOKE_ROUTE=reader-cover-live：封面独占的开/关两次实拍（**同一个进程**）。
    // 6 页本、双页、从第 1 页开始：
    //   开（默认）→ 第 1 屏只有封面：screenCount=4、screen0Pages=1
    //   关        → 第 1 屏是前两页：screenCount=3、screen0Pages=2
    // 中途切换靠 ReaderScreen 的 smokeCoverToggleMs 调 applyCoverAlone（和设置弹窗同一个入口），
    // 所以两张图之间没重启进程 —— 这才证明「立刻生效」。
    LaunchedEffect(route) {
        if (route != "reader-cover-live") return@LaunchedEffect
        ensureSmokeDownload()
        ReaderPrefs.horizontal = true
        ReaderPrefs.twoPage = true
        ReaderPrefs.twoPageReversed = false
        ReaderPrefs.twoPageCoverAlone = true
        ReaderPrefs.autoPage = false
        val pages = localReaderPages(Site.HITOMI, SMOKE_DOWNLOAD_ID) ?: return@LaunchedEffect
        ReadProgress.write(Site.HITOMI, SMOKE_DOWNLOAD_ID.toLong(), 0, chapter = null)
        IosLog.append("[smoke] cover route=$route pages=${pages.size} start=0 coverAlone=true")
        screen = Screen.Reader(
            site = Site.HITOMI,
            id = SMOKE_DOWNLOAD_ID.toLong(),
            title = "测试下载",
            pages = pages,
        )
    }

    // DSH_SMOKE_ROUTE=reader-glue / -off / -fallback：双页贴中线的对照实拍。
    //
    // 夹具是工作流写进 `<downloads>/glue-fixture/` 的三张纯色 PNG：
    //   00000001.png 1080×1520（红）  00000002.png 1080×700（绿）  00000003.png 1080×508（蓝）
    // 纯色块是为了让 workflow 能用 python 按像素量「两页等高、中线贴住」——不靠眼睛。
    // App 这里只读盘：不联网、不生成图，PageRef 的 width/height 也留 0，
    // 逼着贴中线去用**解码出来的尺寸**（这正是产品里的真实取值路径）。
    LaunchedEffect(route) {
        if (route !in setOf("reader-glue", "reader-glue-off", "reader-glue-fallback")) {
            return@LaunchedEffect
        }
        val dir = (DownloadDirs.root() + "/glue-fixture").toPath()
        fun fixturePage(name: String, index: Int): PageRef? {
            val path = dir / name
            if (!FileSystem.SYSTEM.exists(path)) return null
            return PageRef(
                url = "https://invalid.invalid/glue-$index.png",
                width = 0,
                height = 0,
                localPath = path.toString(),
            )
        }
        val first = fixturePage("00000001.png", 0) ?: run {
            IosLog.append("[smoke] glue: 夹具不存在（$dir）")
            return@LaunchedEffect
        }
        val pairTag: String
        val second: PageRef?
        when (route) {
            // 回退那一组：1080×1520 + 1080×508，窄页只剩屏宽 25%，低于 core 的 28% 下限
            "reader-glue-fallback" -> {
                pairTag = "fallback-508"
                second = fixturePage("00000003.png", 2)
            }
            // 能贴的那一组：1080×1520 + 1080×700（窄页 31.5%）
            else -> {
                pairTag = "pair"
                second = fixturePage("00000002.png", 1)
            }
        }
        val secondPage = second ?: run {
            IosLog.append("[smoke] glue: 第二页缺失（$pairTag）")
            return@LaunchedEffect
        }
        ReaderPrefs.horizontal = true
        ReaderPrefs.twoPage = true
        ReaderPrefs.twoPageReversed = false
        // 关掉封面独占：两页都在第 0 屏，一进阅读器就能截到这一对
        ReaderPrefs.twoPageCoverAlone = false
        ReaderPrefs.autoPage = false
        ReadProgress.write(Site.HITOMI, GLUE_FIXTURE_GID, 0, chapter = null)
        IosLog.append("[smoke] glue route=$route pair=$pairTag pages=2 start=0")
        screen = Screen.Reader(
            site = Site.HITOMI,
            id = GLUE_FIXTURE_GID,
            title = "贴中线夹具·$pairTag",
            pages = listOf(first, secondPage),
            token = GLUE_FIXTURE_ID,
        )
    }

    // DSH_SMOKE_ROUTE=reader-prefs：设置即时生效审计（和设弹窗同一批 apply 函数）。
    // 一个进程里逐项改：双页 → 反向 → 自动翻页 → 点按反转 → 亮度 → 回单页 → 条漫。
    LaunchedEffect(route) {
        if (route != "reader-prefs") return@LaunchedEffect
        ensureSmokeDownload()
        // 每轮从同一组基线出发（Prefs 是持久化的，不清就受上一条路由影响）
        ReaderPrefs.horizontal = true
        ReaderPrefs.twoPage = false
        ReaderPrefs.twoPageReversed = false
        // 每轮从同一组基线出发（Prefs 是持久化的，不清就受上一条路由影响）
        ReaderPrefs.twoPageCoverAlone = true
        ReaderPrefs.autoPage = false
        ReaderPrefs.autoPageLoop = false
        ReaderPrefs.brightness = false
        ReaderPrefs.tapPreset = 0
        ReaderPrefs.tapInvert = 0
        val pages = localReaderPages(Site.HITOMI, SMOKE_DOWNLOAD_ID) ?: return@LaunchedEffect
        // 从第 2 页开始：双页模式（coverAlone）第 0 屏只有封面一张，落在第 2 屏才能截到「一屏两页」
        ReadProgress.write(Site.HITOMI, SMOKE_DOWNLOAD_ID.toLong(), 1, chapter = null)
        IosLog.append("[smoke] prefs route pages=${pages.size} start=1")
        screen = Screen.Reader(
            site = Site.HITOMI,
            id = SMOKE_DOWNLOAD_ID.toLong(),
            title = "测试下载",
            pages = pages,
        )
    }

    // DSH_SMOKE_ROUTE=reader-zoom / -2page / -vertical：双击缩放的三条链。
    // - zoom：单页横向，双击放大 → 翻页 → 新页复位；
    // - zoom-2page：双页一屏两页，双击后**整屏一起**放大（按屏，不按页）；
    // - zoom-vertical：条漫，双击放大后手动滚两页，验「缩放后还能上下滚」。
    LaunchedEffect(route) {
        if (route !in setOf("reader-zoom", "reader-zoom-2page", "reader-zoom-vertical")) {
            return@LaunchedEffect
        }
        ensureSmokeDownload()
        when (route) {
            "reader-zoom-2page" -> {
                ReaderPrefs.horizontal = true
                ReaderPrefs.twoPage = true
                ReaderPrefs.twoPageReversed = false
                // 双页缩放那条要一屏两页，封面独占开着（第 2 页起都是两页一屏）
                ReaderPrefs.twoPageCoverAlone = true
            }

            "reader-zoom-vertical" -> {
                ReaderPrefs.horizontal = false
                ReaderPrefs.twoPage = false
            }

            else -> {
                ReaderPrefs.horizontal = true
                ReaderPrefs.twoPage = false
            }
        }
        ReaderPrefs.autoPage = false
        val pages = localReaderPages(Site.HITOMI, SMOKE_DOWNLOAD_ID) ?: return@LaunchedEffect
        // 双页：落在第 2 屏（逻辑页 1），那一屏正好是两页
        val startPage = if (route == "reader-zoom-2page") 1 else 0
        ReadProgress.write(Site.HITOMI, SMOKE_DOWNLOAD_ID.toLong(), startPage, chapter = null)
        IosLog.append("[smoke] zoom route=$route pages=${pages.size} start=$startPage")
        screen = Screen.Reader(
            site = Site.HITOMI,
            id = SMOKE_DOWNLOAD_ID.toLong(),
            title = "测试下载",
            pages = pages,
        )
    }

    // 多话章节跳转（M5）：iOS 没有 picacg 源，用构造目录验 —— 把已下载的 6 页拆成两话各 3 页。
    // 四条路由分别验：章节行 / 末页「下一話」/ 切到第二话 / 双页按屏判末屏。
    LaunchedEffect(route) {
        if (route !in setOf(
                "multi-chapter",
                "multi-chapter-end",
                "multi-chapter-2",
                "multi-chapter-2page",
                "multi-chapter-2page-nocover",
            )
        ) {
            return@LaunchedEffect
        }
        val chapters = ensureTwoChapterFixture() ?: return@LaunchedEffect
        val index = if (route == "multi-chapter-2") 1 else 0
        ReaderPrefs.horizontal = true
        ReaderPrefs.autoPage = false
        if (route == "multi-chapter-2page" || route == "multi-chapter-2page-nocover") {
            ReaderPrefs.twoPage = true
            ReaderPrefs.twoPageReversed = false
            if (route == "multi-chapter-2page-nocover") {
                // 关掉封面独占：3 页 = 两屏（[1,2] / [3]），第 3 页落在末屏 → 也该出「下一話」
                ReaderPrefs.twoPageCoverAlone = false
                ReadProgress.write(Site.HITOMI, SMOKE_CHAPTER_ID.toLong(), 2, chapter = 0)
            } else {
                // 双页 + 首页单独一屏：3 页 = 两屏（[1] / [2,3]），第 2 页落在末屏
                ReaderPrefs.twoPageCoverAlone = true
                ReadProgress.write(Site.HITOMI, SMOKE_CHAPTER_ID.toLong(), 1, chapter = 0)
            }
        } else {
            ReaderPrefs.twoPage = false
            // 这条路由不关心封面独占，显式回默认值，避免被上一条路由的持久化状态带偏
            ReaderPrefs.twoPageCoverAlone = true
            val page = when (route) {
                // 末页：3 页本的最后一页
                "multi-chapter-end" -> 2
                else -> 0
            }
            ReadProgress.write(Site.HITOMI, SMOKE_CHAPTER_ID.toLong(), page, chapter = index)
        }
        val refs = chapterReaderPages(Site.HITOMI, SMOKE_CHAPTER_ID, index) ?: return@LaunchedEffect
        screen = Screen.Reader(
            site = Site.HITOMI,
            id = SMOKE_CHAPTER_ID.toLong(),
            title = "测试多话本",
            pages = refs,
            chapterIndex = index,
            chapterTitles = chapters.map { it.title },
        )
    }

    // DSH_SMOKE_ROUTE=picacg-*：哔咔。列表/详情/阅读/下载全走 core 的 `PicacgFake`
    // （不需要账号），gate 故意用真源验登录闸门。
    LaunchedEffect(route) {
        if (route == null || !route.startsWith("picacg")) return@LaunchedEffect
        site = Site.PICACG
        navIndex = 0
        screen = Screen.Main
        // gate：未登录进列表，应该看到「哔咔需要登录后才能浏览」；list：假数据 6 本
        if (route == "picacg-gate" || route == "picacg-list") return@LaunchedEffect

        val page = runCatching {
            CoreSources.list(
                SourceId.PICACG,
                SourceQuery(mode = QueryMode.LATEST, page = 0, pageSize = 20),
            )
        }.getOrNull()
        val first = page?.galleries?.firstOrNull()
        if (first == null) {
            IosLog.append("[smoke] picacg list failed route=$route")
            return@LaunchedEffect
        }
        IosLog.append("[smoke] picacg list=${page.galleries.size} first=${first.id} ${first.title}")
        val gid = runCatching { PicacgId.toLongGid(first.id) }.getOrDefault(0L)

        when (route) {
            "picacg-detail" -> screen = Screen.Detail(Site.PICACG, gid, first.id, first.title)

            "picacg-read", "picacg-chapter" -> {
                val chapter = if (route == "picacg-chapter") "2" else null
                val d = runCatching {
                    CoreSources.detail(SourceId.PICACG, first.id, chapter, includeRelated = false)
                }.getOrNull() ?: return@LaunchedEffect
                val refs = d.pages.map { img ->
                    PageRef(url = img.primaryUrl, width = img.width, height = img.height, headers = img.headers)
                }
                IosLog.append(
                    "[smoke] picacg read chapter=${chapter ?: "1"} pages=${refs.size} chapters=${d.chapters.size}",
                )
                screen = Screen.Reader(
                    site = Site.PICACG,
                    id = gid,
                    title = d.gallery.title,
                    pages = refs,
                    chapterIndex = if (chapter == "2") 1 else 0,
                    chapterTitles = d.chapters.map { it.title },
                    token = first.id,
                )
            }

            "picacg-download" -> {
                // 每轮从干净目录跑：2 话 × 12 页，假图直接写盘（不走网络）
                DownloadStore.remove(Site.PICACG, first.id)
                val state = IosDownloader.download(Site.PICACG, SourceId.PICACG, first.id)
                val chapters = DownloadStore.chapters(Site.PICACG, first.id)
                IosLog.append(
                    "[smoke] picacg download $state chapters=${chapters.size} " +
                        "dirs=${chapters.joinToString(",") { it.dir.name }} " +
                        "chapterIds=${chapters.joinToString(",") { it.manifest.chapterId ?: "null" }}",
                )
                // 下完直接读本地第一话：章节行应显示「共 2 話」，证明下载目录 + 清单能被阅读器接上
                val refs = chapterReaderPages(Site.PICACG, first.id, 0)
                screen = if (refs != null) {
                    Screen.Reader(
                        site = Site.PICACG,
                        id = gid,
                        title = DownloadStore.titleOf(Site.PICACG, first.id),
                        pages = refs,
                        chapterTitles = chapters.map { it.manifest.title },
                        token = first.id,
                    )
                } else {
                    Screen.Downloads(Site.PICACG)
                }
            }
        }
    }

    // DSH_SMOKE_ROUTE=picacg-401：401 → 重登一次 → 重放。假传输/假会话，不联网。
    // A=首次 401 重放成功；B=一直 401 只重放一次；C=重登失败不重放。
    LaunchedEffect(route) {
        if (route != "picacg-401") return@LaunchedEffect
        val store = object : PicacgCredentialStore {
            override suspend fun email(): String = "a@b.c"
            override suspend fun password(): String = "pw"
            override suspend fun save(email: String, password: String) = Unit
            override suspend fun clear() = Unit
        }

        // A：第一次 401，重登成功，重放拿到 200
        var callsA = 0
        var refreshA = 0
        val delegateA = object : SourceHttp {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                range: LongRange?,
            ): SourceResponse {
                callsA++
                val code = if (callsA == 1) 401 else 200
                return SourceResponse(code, "{}".encodeToByteArray())
            }

            override suspend fun post(
                url: String,
                headers: Map<String, String>,
                body: ByteArray,
            ): SourceResponse = get(url, headers, null)
        }
        val authedA = AuthedPicacgHttp(delegateA, PicacgSession(store) { _, _ -> refreshA++; "new-token" })
        val a = runCatching { authedA.get("https://example.invalid/a", mapOf("authorization" to "old"), null) }
        IosLog.append("[smoke] 401-A status=${a.getOrNull()?.status} calls=$callsA refresh=$refreshA")

        // B：一直 401 → 只重放一次（calls 应为 2）
        var callsB = 0
        val delegateB = object : SourceHttp {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                range: LongRange?,
            ): SourceResponse {
                callsB++
                return SourceResponse(401, ByteArray(0))
            }

            override suspend fun post(
                url: String,
                headers: Map<String, String>,
                body: ByteArray,
            ): SourceResponse = get(url, headers, null)
        }
        val authedB = AuthedPicacgHttp(delegateB, PicacgSession(store) { _, _ -> "new-token" })
        val b = runCatching { authedB.get("https://example.invalid/b", mapOf("authorization" to "old"), null) }
        IosLog.append("[smoke] 401-B status=${b.getOrNull()?.status} calls=$callsB")

        // C：重登失败 → 不重放（calls 应为 1）
        var callsC = 0
        val delegateC = object : SourceHttp {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                range: LongRange?,
            ): SourceResponse {
                callsC++
                return SourceResponse(401, ByteArray(0))
            }

            override suspend fun post(
                url: String,
                headers: Map<String, String>,
                body: ByteArray,
            ): SourceResponse = get(url, headers, null)
        }
        val authedC = AuthedPicacgHttp(
            delegateC,
            PicacgSession(store) { _, _ -> throw IllegalStateException("bad password") },
        )
        val c = runCatching { authedC.get("https://example.invalid/c", mapOf("authorization" to "old"), null) }
        IosLog.append("[smoke] 401-C status=${c.getOrNull()?.status} calls=$callsC")

        screen = Screen.Settings
    }

    // DSH_SMOKE_ROUTE=picacg-keychain：Keychain 读写自检（凭据持久化的唯一证据）
    LaunchedEffect(route) {
        if (route != "picacg-keychain") return@LaunchedEffect
        val store = IosPicacgCredentialStore
        store.save("probe@example.invalid", "probe-password")
        val email = store.email()
        val password = store.password()
        store.clear()
        val afterClear = store.email()
        IosLog.append(
            "[smoke] keychain write=${email == "probe@example.invalid"} " +
                "read=${password == "probe-password"} cleared=${afterClear == null}",
        )
        screen = Screen.Settings
    }

    // DSH_SMOKE_ROUTE=multi-chapter-prefetch / -noprefetch：下一话首屏预取的前后对照。
    // 两条都停在第 1 话末页（末屏），3 秒后自动切第 2 话；差别只有 prefetchEnabled。
    // 判据看诊断日志里的 `[perf] page 0 ready +Nms prefetch=true/false`（同一进程、同一夹具）。
    LaunchedEffect(route) {
        if (route !in setOf(
                "multi-chapter-prefetch", "multi-chapter-noprefetch", "multi-chapter-prefetch-tap",
                "multi-chapter-prefetch-exit",
            )
        ) {
            return@LaunchedEffect
        }
        val chapters = ensureTwoChapterFixture() ?: return@LaunchedEffect
        ReaderPrefs.horizontal = true
        ReaderPrefs.twoPage = false
        ReaderPrefs.autoPage = false
        ReaderPrefs.tapInvert = TapInvert.NONE.value
        // 末页（3 页本的最后一页）→ atLastScreen
        ReadProgress.write(Site.HITOMI, SMOKE_CHAPTER_ID.toLong(), 2, chapter = 0)
        val refs = chapterReaderPages(Site.HITOMI, SMOKE_CHAPTER_ID, 0) ?: return@LaunchedEffect
        IosLog.append(
            "[smoke] prefetch route=$route enabled=${route != "multi-chapter-noprefetch"}" +
                if (route == "multi-chapter-prefetch-tap") " tap-cancel" else "",
        )
        screen = Screen.Reader(
            site = Site.HITOMI,
            id = SMOKE_CHAPTER_ID.toLong(),
            title = "测试多话本",
            pages = refs,
            chapterIndex = 0,
            chapterTitles = chapters.map { it.title },
        )
    }

    // DSH_SMOKE_ROUTE=multi-chapter-2-rtl-tap / -ltr-tap：第二话首屏自动点一次边缘，
    // 验「有效翻页方向没被抢」——RTL 点左缘（下一页）、LTR 点右缘（下一页），都应到 2/3。
    LaunchedEffect(route) {
        if (route !in setOf("multi-chapter-2-rtl-tap", "multi-chapter-2-ltr-tap")) return@LaunchedEffect
        val chapters = ensureTwoChapterFixture() ?: return@LaunchedEffect
        ReaderPrefs.horizontal = true
        ReaderPrefs.twoPage = false
        ReaderPrefs.autoPage = false
        // RTL 用「左右反转」表达：点按坐标镜像，等价于从右往左读
        ReaderPrefs.tapInvert = if (route == "multi-chapter-2-rtl-tap") {
            TapInvert.HORIZONTAL.value
        } else {
            TapInvert.NONE.value
        }
        // 第二话首屏（1/3）
        ReadProgress.write(Site.HITOMI, SMOKE_CHAPTER_ID.toLong(), 0, chapter = 1)
        val refs = chapterReaderPages(Site.HITOMI, SMOKE_CHAPTER_ID, 1) ?: return@LaunchedEffect
        IosLog.append("[smoke] tap route=$route invert=${ReaderPrefs.tapInvert}")
        screen = Screen.Reader(
            site = Site.HITOMI,
            id = SMOKE_CHAPTER_ID.toLong(),
            title = "测试多话本",
            pages = refs,
            chapterIndex = 1,
            chapterTitles = chapters.map { it.title },
        )
    }

    // DSH_SMOKE_ROUTE=picacg-dl-ch2 / -ch1 / -del-ch2 / -single：按话下载（假数据，不联网）。
    // 顺序跑出「只下第 2 话 → 再下第 1 话 → 删第 2 话」的卡片变化；single 是单话本回归。
    LaunchedEffect(route) {
        if (route !in setOf(
                "picacg-dl-ch2", "picacg-dl-ch1", "picacg-dl-del-ch2",
                "picacg-single", "picacg-single-dl", "picacg-single-read",
            )
        ) {
            return@LaunchedEffect
        }
        site = Site.PICACG
        navIndex = 0
        val page = runCatching {
            CoreSources.list(
                SourceId.PICACG,
                SourceQuery(mode = QueryMode.LATEST, page = 0, pageSize = 20),
            )
        }.getOrNull()
        val galleries = page?.galleries.orEmpty()
        val target = when (route) {
            "picacg-single", "picacg-single-dl", "picacg-single-read" -> galleries.firstOrNull {
                PicacgFake.numberOf(it.id) in PicacgFake.SINGLE_CHAPTER_NUMBERS
            }

            else -> galleries.firstOrNull {
                PicacgFake.numberOf(it.id) !in PicacgFake.SINGLE_CHAPTER_NUMBERS
            }
        } ?: run {
            IosLog.append("[smoke] picacg dl target not found route=$route list=${galleries.size}")
            return@LaunchedEffect
        }
        val gid = runCatching { PicacgId.toLongGid(target.id) }.getOrDefault(0L)
        when (route) {
            "picacg-single" -> {
                DownloadStore.remove(Site.PICACG, target.id)
                val state = IosDownloader.download(Site.PICACG, SourceId.PICACG, target.id)
                IosLog.append(
                    "[smoke] single download $state chapters=${DownloadStore.chapterPageCounts(Site.PICACG, target.id)}",
                )
                screen = Screen.Detail(Site.PICACG, gid, target.id, target.title)
            }

            "picacg-dl-ch2" -> {
                DownloadStore.remove(Site.PICACG, target.id)
                val state = IosDownloader.download(Site.PICACG, SourceId.PICACG, target.id, chapterId = "2")
                IosLog.append(
                    "[smoke] ch2 download $state chapters=${DownloadStore.chapterPageCounts(Site.PICACG, target.id)}",
                )
                screen = Screen.Downloads(Site.PICACG)
            }

            "picacg-dl-ch1" -> {
                val state = IosDownloader.download(Site.PICACG, SourceId.PICACG, target.id, chapterId = "1")
                IosLog.append(
                    "[smoke] ch1 download $state chapters=${DownloadStore.chapterPageCounts(Site.PICACG, target.id)}",
                )
                screen = Screen.Downloads(Site.PICACG)
            }

            "picacg-dl-del-ch2" -> {
                DownloadStore.removeChapter(Site.PICACG, target.id, "2")
                IosLog.append(
                    "[smoke] del ch2 chapters=${DownloadStore.chapterPageCounts(Site.PICACG, target.id)}",
                )
                screen = Screen.Downloads(Site.PICACG)
            }

            "picacg-single-dl" -> {
                // 单话本整本下载后进下载页：卡片应是「1 話 · 12P」
                DownloadStore.remove(Site.PICACG, target.id)
                val state = IosDownloader.download(Site.PICACG, SourceId.PICACG, target.id)
                IosLog.append(
                    "[smoke] single-dl $state chapters=${DownloadStore.chapterPageCounts(Site.PICACG, target.id)} " +
                        "total=${DownloadStore.downloadedPageTotal(Site.PICACG, target.id)}",
                )
                screen = Screen.Downloads(Site.PICACG)
            }

            "picacg-single-read" -> {
                // 读上一条下好的本地 01 话：单话本没有章节行，页码应 1/12
                val refs = chapterReaderPages(Site.PICACG, target.id, 0)
                if (refs == null) {
                    IosLog.append("[smoke] single-read no local pages")
                    screen = Screen.Downloads(Site.PICACG)
                } else {
                    IosLog.append("[smoke] single-read pages=${refs.size}")
                    screen = Screen.Reader(
                        site = Site.PICACG,
                        id = gid,
                        title = target.title,
                        pages = refs,
                        chapterTitles = emptyList(),
                        token = target.id,
                    )
                }
            }
        }
    }

    // DSH_SMOKE_ROUTE=picacg-fav*：哔咔网络收藏（假数据，不联网）。
    // 同一进程内预设收藏，再打开详情/列表，判据是菜单行文案和列表条数。
    LaunchedEffect(route) {
        if (route == null || !route.startsWith("picacg-fav")) return@LaunchedEffect
        site = Site.PICACG
        navIndex = 0
        // 列表的未登录那条要「一进来就失败」：假会话直接设成未登录。
        // 菜单的未登录那条相反——先正常进详情，再由 smokeFav="signedout" 翻开关，
        // 否则连详情都拉不下来（假数据未登录时 comics/* 也回 1005）。
        PicacgFake.signedOut = route == "picacg-fav-list-signedout"
        PicacgFake.resetFavorites()

        // 列表页的两条（空态 / 失败）不需要先把书拉出来，直接进页面
        if (route == "picacg-fav-list-empty" || route == "picacg-fav-list-signedout") {
            IosLog.append("[smoke] fav list route=$route signedOut=${PicacgFake.signedOut}")
            screen = Screen.NetworkFavorites(Site.PICACG)
            return@LaunchedEffect
        }

        val page = runCatching {
            CoreSources.list(
                SourceId.PICACG,
                SourceQuery(mode = QueryMode.LATEST, page = 0, pageSize = 20),
            )
        }.getOrNull()
        val galleries = page?.galleries.orEmpty()

        when (route) {
            "picacg-fav-menu", "picacg-fav-add", "picacg-fav-signedout" -> {
                val first = galleries.firstOrNull()
                if (first == null) {
                    IosLog.append("[smoke] fav detail failed route=$route")
                    return@LaunchedEffect
                }
                val gid = runCatching { PicacgId.toLongGid(first.id) }.getOrDefault(0L)
                screen = Screen.Detail(Site.PICACG, gid, first.id, first.title)
            }

            else -> {
                // 预置 3 本收藏：走的就是菜单里「加入网络收藏」那条 core 接口
                var added = 0
                galleries.take(3).forEach { g ->
                    runCatching { IosPicacg.setFavorite(g.id, true) }
                        .onSuccess { added++; IosLog.append("[smoke] fav preset ${g.id}") }
                }
                IosLog.append("[smoke] fav preset done n=$added route=$route")
                screen = Screen.NetworkFavorites(Site.PICACG)
            }
        }
    }

    // DSH_SMOKE_ROUTE=eh-fav*：E 站网络收藏夹（假传输，不联网）
    // eh-fav 验三种请求形状；eh-fav-guest 验未登录禁用；eh-fav-nh 验 nhentai 单行开关
    LaunchedEffect(route) {
        if (route !in setOf("eh-fav", "eh-fav-guest", "eh-fav-nh")) return@LaunchedEffect
        if (route == "eh-fav") {
            var lastUrl = ""
            var lastForm = ""
            val fakeHttp = object : SourceHttp {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    range: LongRange?,
                ): SourceResponse {
                    lastUrl = url
                    // favoriteSlot 认 `<option value="3" selected>` → 当前夹 3
                    val html = "<select name=\"favcat\"><option value=\"1\">Favorites 1</option>" +
                        "<option value=\"3\" selected>Favorites 3</option></select>"
                    return SourceResponse(200, html.encodeToByteArray())
                }

                override suspend fun post(
                    url: String,
                    headers: Map<String, String>,
                    body: ByteArray,
                ): SourceResponse {
                    lastUrl = url
                    lastForm = body.decodeToString()
                    return SourceResponse(200, "ok".encodeToByteArray())
                }
            }
            val api = EhFavoritesApi(http = fakeHttp, intervalMillis = 0)
            runCatching { api.modifyFavorites(4382956L, "abc", 3) }
            val addUrl = lastUrl
            val addForm = lastForm
            runCatching { api.modifyFavorites(4382956L, "abc", -1) }
            val removeUrl = lastUrl
            val removeForm = lastForm
            val slot = runCatching { api.favoriteSlot(4382956L, "abc") }.getOrNull()
            val addLine = "[smoke] eh-fav addUrl=$addUrl addForm=$addForm"
            val removeLine = "[smoke] eh-fav removeUrl=$removeUrl removeForm=$removeForm slot=$slot"
            // 文件日志 + stdout：sim-log.txt 收 stdout，CI 取消时也能从日志里拿到
            IosLog.append(addLine)
            IosLog.append(removeLine)
            println(addLine)
            println(removeLine)
        }
        screen = Screen.FavProbe(guest = route == "eh-fav-guest", nhentai = route == "eh-fav-nh")
    }

    // DSH_SMOKE_ROUTE=nh-related：取 nhentai 热门第一本进详情，验「相关推荐」那一行
    // （nhentai 不需要登录，runner 上能直接跑；E 站要能访问 e-hentai.org 才验得到）
    LaunchedEffect(route) {
        if (route != "nh-related") return@LaunchedEffect
        runCatching { NhentaiApi.popular().firstOrNull() }
            .onSuccess { gallery ->
                if (gallery != null) {
                    screen = Screen.Detail(Site.NHENTAI, gallery.id, "", gallery.title)
                }
            }
    }

    // DSH_SMOKE_ROUTE=hitomi-read / -2page / -2page-rtl / -autoplay：直接拉详情再进阅读器
    LaunchedEffect(route) {
        if (route !in setOf("hitomi-read", "hitomi-read-2page", "hitomi-read-2page-rtl", "hitomi-autoplay")) {
            return@LaunchedEffect
        }
        when (route) {
            // 双页：横向 + 双页，用来截图一屏两页和进度对齐；
            // -rtl 变体开「双页反向」，用来对比屏内左右顺序
            "hitomi-read-2page", "hitomi-read-2page-rtl" -> {
                ReaderPrefs.horizontal = true
                ReaderPrefs.twoPage = true
                ReaderPrefs.twoPageReversed = route == "hitomi-read-2page-rtl"
                // 这两条截的是「一屏两页」，封面独占开着（第 0 屏只有封面）
                ReaderPrefs.twoPageCoverAlone = true
                ReaderPrefs.autoPage = false
                // 把进度预置到第 3 页（逻辑页 2）：双页模式下第 0 屏是封面单独一屏，
                // 开局落在第 2 屏才能截到「一屏两页」。
                // 只在没存过时预置 —— 第二次启动读的是阅读器写回的进度，这才算验到恢复
                val key = "progress.${Site.HITOMI.name}.4380650"
                if (Prefs.getString(key).isNullOrBlank()) Prefs.putString(key, "2")
            }
            // 自动翻页：间隔压到 3 秒，冒烟里隔几秒截两张看页码有没有往前走
            "hitomi-autoplay" -> {
                ReaderPrefs.horizontal = true
                ReaderPrefs.twoPage = false
                ReaderPrefs.autoPage = true
                ReaderPrefs.autoPageInterval = 3
            }
            else -> Unit
        }
        runCatching { CoreSources.detail(SourceId.HITOMI, "4380650") }
            .onSuccess { detail ->
                val pages = detail.pages.map { img ->
                    PageRef(
                        url = img.primaryUrl,
                        width = img.width,
                        height = img.height,
                        headers = img.headers,
                    )
                }
                screen = if (pages.isEmpty()) {
                    Screen.Detail(Site.HITOMI, 4380650L, "4380650", detail.gallery.title)
                } else {
                    Screen.Reader(Site.HITOMI, 4380650L, detail.gallery.title, pages)
                }
            }
            .onFailure { screen = Screen.Detail(Site.HITOMI, 4380650L, "4380650", "") }
    }

    when (val s = screen) {
        is Screen.Detail -> if (s.site.coreSourceId != null) {
            // core 契约的通用详情页（SourceGalleryDetail），和 E/N/禁 那套分开
            SourceDetailScreen(
                sourceId = s.site.coreSourceId!!,
                site = s.site,
                galleryIdText = s.token.ifBlank { s.id.toString() },
                fallbackTitle = s.title,
                onBack = {
                    // 从收藏页/历史页进来就回那一页；从列表进来回主列表
                    screen = detailParent ?: Screen.Main
                    detailParent = null
                },
                onRead = { si, id, token, title, pages ->
                    readerParent = s
                    // token 是下载目录/清单的字符串 id（picacg 的 24 位十六进制装不进 Long）
                    screen = Screen.Reader(si, id, title, pages, token = token)
                },
                onTagClick = { tag ->
                    screen = Screen.Main
                    navIndex = 0
                    searchRequest = tag
                    searchSeq += 1
                },
                onOpenRelated = { si, id, token, title ->
                    // 相关推荐是从详情点进去的，返回要回原来那本的详情
                    detailParent = s
                    screen = Screen.Detail(si, id, token, title)
                },
                smokeFav = when (route) {
                    "picacg-fav-menu" -> "menu"
                    // 先正常进详情，再由 smoke 翻 signedOut 开关，验「会话过期后菜单置灰」
                    "picacg-fav-signedout" -> "signedout"
                    "picacg-fav-add" -> "add"
                    // 从网络收藏列表点进详情再取消：只有这一条走「取消 + 返回」
                    "picacg-fav-refresh" -> if (detailParent is Screen.NetworkFavorites) "unfav-back" else null
                    else -> null
                },
                autoScrollToRelated = route == "hitomi-related" || route == "htmanga-related" ||
                    route == "picacg-related" ||
                    route == "hitomi-resume" || route == "hitomi-fav" || route == "hitomi-unfav" ||
                    route == "hitomi-dl-detail",
                modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
            )
        } else {
            DetailScreen(
                site = s.site,
                galleryId = s.id,
                token = s.token,
                fallbackTitle = s.title,
                onBack = {
                    // 从收藏页/历史页进来就回那一页；从列表进来回主列表
                    screen = detailParent ?: Screen.Main
                    detailParent = null
                },
                onRead = { si, id, token, title, pages ->
                    readerParent = s
                    // token 是下载目录/清单的字符串 id（picacg 的 24 位十六进制装不进 Long）
                    screen = Screen.Reader(si, id, title, pages, token = token)
                },
                onTagClick = { tag ->
                    screen = Screen.Main
                    navIndex = 0
                    searchRequest = tag
                    searchSeq += 1
                },
                onOpenRelated = { si, id, token, title ->
                    // 相关推荐是从详情点进去的，返回要回原来那本的详情
                    detailParent = s
                    screen = Screen.Detail(si, id, token, title)
                },
                // 冒烟要截「相关推荐」那一行，它在页面最底部，需要自动滚下去
                autoScrollToRelated = route == "nh-related",
                modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
            )
        }

        is Screen.Reader -> {
            // 找下载目录用字符串 id（picacg 是 24 位十六进制），进度仍用 Long
            val readerKey = s.token.ifBlank { s.id.toString() }
            ReaderScreen(
                site = s.site,
                galleryId = s.id,
                galleryKey = readerKey,
                title = s.title,
                pageRefs = s.pages,
                // 离线对照组：不许读本地文件，只能走网络（断了就该报错）
                allowLocalFiles = route != "hitomi-net-offline",
                chapterIndex = s.chapterIndex,
                chapterTitles = s.chapterTitles,
                smokeTap = when (route) {
                    "multi-chapter-2-rtl-tap" -> "left"
                    "multi-chapter-2-ltr-tap" -> "right"
                    // 预取完成后碰一下屏（末屏点「下一页」不会翻走），验「碰屏取消」
                    "multi-chapter-prefetch-tap" -> "right"
                    else -> null
                },
                // 同一份构建里跑「预取 / 不预取」两组（对照组走的是预取关掉后的原路径）
                prefetchEnabled = route != "multi-chapter-noprefetch",
                smokeNextAfterMs = if (route == "multi-chapter-prefetch" || route == "multi-chapter-noprefetch") {
                    3_000L
                } else {
                    null
                },
                // 预取完成后退出阅读器：应出现 clear reason=退出阅读器
                smokeBackAfterMs = if (route == "multi-chapter-prefetch-exit") 4_000L else null,
                smokeZoom = route != null && route.startsWith("reader-zoom"),
                smokePrefs = route == "reader-prefs",
                // 封面独占：同一个进程里切一次，前后各截一张（证明「立刻生效」而不是重启才变）
                smokeCoverToggleMs = if (route == "reader-cover-live") 12_000L else null,
                // 贴中线：正式包恒 true；只有 `reader-glue-off` 这条冒烟把它关掉拍对照图
                twoPageGlue = route != "reader-glue-off",
                // 碰屏取消自动衔接：只有这条路由在 1.2 秒时碰一屏（走真实手势同一条处理）
                smokeTouchAfterMs = if (route == "auto-next-touch") 1_200L else null,
                onSelectChapter = { index ->
                    val refs = chapterReaderPages(s.site, readerKey, index)
                    if (refs != null) {
                        screen = s.copy(pages = refs, chapterIndex = index)
                    }
                },
                // 返回详情（进阅读器前记了父页面）；从冒烟直接进阅读器时回主列表
                onBack = {
                    // 退出阅读器：预取缓存一起放掉，别在后台占内存
                    NextChapterPrefetch.clear("退出阅读器")
                    screen = readerParent ?: Screen.Main
                    readerParent = null
                },
                modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
            )
        }

        is Screen.Login -> LoginScreen(
            onBack = { screen = Screen.Settings },
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
        )

        is Screen.History -> HistoryScreen(
            onBack = { screen = Screen.Main },
            onOpen = { si, id, token, title ->
                detailParent = s
                screen = Screen.Detail(si, id, token, title)
            },
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
        )

        is Screen.NetworkFavorites -> PicacgFavoritesScreen(
            // 返回主列表时把抽屉选中项归位，否则高亮还停在「网络收藏」而内容是主页
            onBack = {
                navIndex = 0
                screen = Screen.Main
            },
            onOpenDetail = { si, id, token, title ->
                // 从网络收藏进详情：返回要回这一页，而且回来要刷新（列表页重新组合会重拉）
                detailParent = s
                screen = Screen.Detail(si, id, token, title)
            },
            smokeOpenFirstAfterMs = if (route == "picacg-fav-refresh") 4_000L else null,
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
        )

        is Screen.LocalFavorites -> LocalFavoritesScreen(
            site = s.site,
            onBack = { screen = Screen.Main },
            onOpen = { si, id, token, title ->
                detailParent = s
                screen = Screen.Detail(si, id, token, title)
            },
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
        )

        is Screen.Downloads -> DownloadsScreen(
            site = s.site,
            onBack = { screen = Screen.Main },
            onOpen = { si, id, token, title ->
                // 从下载页进详情：返回回下载页（和收藏页同一套 detailParent）
                detailParent = s
                screen = Screen.Detail(si, id, token, title)
            },
            // 冒烟：下载页多选的脚本入口（正式包恒 false/null）
            smokeSelect = route in setOf(
                "downloads-select",
                "downloads-select-delete",
                "downloads-select-export",
            ),
            smokeBatch = when (route) {
                "downloads-select-delete" -> "delete"
                "downloads-select-export" -> "export"
                else -> null
            },
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
        )

        is Screen.FavProbe -> FavoriteMenu(
            localFavorited = false,
            networkSupported = true,
            networkLoggedIn = !s.guest,
            networkSlot = if (s.guest) null else 2,
            categories = if (s.nhentai) emptyList() else (0..9).map { "Favorites $it" },
            onDismiss = { screen = Screen.Settings },
            onToggleLocal = {},
            onSelectNetworkCategory = {},
            onRemoveNetwork = {},
            onToggleNetwork = if (s.nhentai) ({}) else null,
        )

        is Screen.Settings -> SettingsScreen(
            darkTheme = darkTheme,
            onDarkThemeChange = onDarkThemeChange,
            onOpenLogin = { screen = Screen.Login },
            onOpenHistory = { screen = Screen.History },
            onBack = { screen = Screen.Main },
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
        )

        is Screen.Main -> {
            // 站点切换时把导航归位，避免停在「热门」这种新站点没有的项上
            LaunchedEffect(site) {
                if (navIndex >= navItemsOf(site).size) navIndex = 0
            }
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ModalDrawerSheet(drawerState = drawerState) {
                        DrawerPanel(
                            site = site,
                            navIndex = navIndex,
                            onSwitchSite = { target ->
                                site = target
                                navIndex = 0
                                scope.launch { drawerState.close() }
                            },
                            onNav = { index, label ->
                                scope.launch { drawerState.close() }
                                when (label) {
                                    "历史" -> screen = Screen.History
                                    "设置" -> screen = Screen.Settings
                                    "网络收藏" -> screen = Screen.NetworkFavorites(site)
                                    "本地收藏" -> screen = Screen.LocalFavorites(site)
                                    "下载" -> screen = Screen.Downloads(site)
                                    else -> navIndex = index
                                }
                            },
                        )
                    }
                },
            ) {
                val entries = navItemsOf(site)
                val label = entries.getOrNull(navIndex)?.label ?: "主页"
                val mode = when (label) {
                    "收藏" -> ListMode.FAVORITES
                    "热门" -> ListMode.POPULAR
                    else -> ListMode.LATEST
                }
                val pageTitle = if (label == "主页") "很太之家" else label
                // 禁漫没进换源映射，给 null 就不出现「换源」按钮
                val onResearch: ((String) -> Unit)? = if (site.toResearchSource() != null) {
                    { q -> researchQuery = q }
                } else {
                    null
                }
                Column(
                    modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
                ) {
                    // 换源降级提示（比如「female:x → 裸关键词」），贴在列表页顶部
                    researchNotice?.let { notice ->
                        ResearchNoticeBar(notice) { researchNotice = null }
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        if (site.coreSourceId != null) {
                            // core 契约那套列表（hitomi / 绅士漫画 / 哔咔），E/N/禁 保持原来的手写实现
                            SourceListScreen(
                                sourceId = site.coreSourceId!!,
                                site = site,
                                mode = mode,
                                title = pageTitle,
                                onMenu = { scope.launch { drawerState.open() } },
                                onOpenDetail = { si, id, token, title ->
                                    detailParent = null
                                    screen = Screen.Detail(si, id, token, title)
                                },
                                onResearch = onResearch,
                                searchText = searchRequest,
                                searchSeq = searchSeq,
                            )
                        } else {
                            GalleryListPage(
                                site = site,
                                mode = mode,
                                title = pageTitle,
                                onMenu = { scope.launch { drawerState.open() } },
                                onOpenDetail = { si, id, token, title ->
                                    detailParent = null
                                    screen = Screen.Detail(si, id, token, title)
                                },
                                onResearch = onResearch,
                                searchSeq = searchSeq,
                                searchText = searchRequest,
                            )
                        }
                    }
                }

                researchQuery?.let { q ->
                    ResearchSheet(
                        query = q,
                        originSite = site,
                        onDismiss = { researchQuery = null },
                        onSearch = { targetSite, text, notice ->
                            researchQuery = null
                            researchNotice = notice
                            site = targetSite
                            navIndex = 0
                            searchRequest = text
                            searchSeq += 1
                        },
                    )
                }
            }
        }
    }
}

/**
 * 抽屉面板：顶部熊猫插画 + 站点胶囊 + 导航项，背景是站点色的纵向渐变。
 * 和 Android 的 ModalDrawerSheet 内容一一对应。
 */
@Composable
private fun DrawerPanel(
    site: Site,
    navIndex: Int,
    onSwitchSite: (Site) -> Unit,
    onNav: (Int, String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxHeight()
            .background(
                Brush.verticalGradient(
                    0f to site.accent.copy(alpha = 0.26f),
                    0.42f to site.accent.copy(alpha = 0.10f),
                    1f to Color.Transparent,
                ),
            )
            .verticalScroll(rememberScrollState()),
    ) {
        PandaHeader()

        SiteCapsule(
            site = site,
            onSelect = onSwitchSite,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        )

        navItemsOf(site).forEachIndexed { index, entry ->
            NavigationDrawerItem(
                label = { Text(entry.label) },
                selected = index == navIndex,
                onClick = { onNav(index, entry.label) },
                icon = { Icon(entry.icon, contentDescription = null) },
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }
    }
}

/** 站点胶囊：E / N / 禁，选中项用站点色填一个圆角块滑过去。 */
@Composable
private fun SiteCapsule(
    site: Site,
    onSelect: (Site) -> Unit,
    modifier: Modifier = Modifier,
) {
    val options = Site.entries
    val selected = options.indexOf(site).coerceAtLeast(0)

    BoxWithConstraints(modifier = modifier.height(44.dp)) {
        val segment = maxWidth / options.size
        // 指示块 + 底色是固定的一层，文字压在上面
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(50))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
        )
        Box(
            modifier = Modifier
                .offset(x = segment * selected)
                .width(segment)
                .fillMaxHeight()
                .clip(RoundedCornerShape(50))
                .background(site.accent),
        )
        Row(modifier = Modifier.fillMaxSize()) {
            options.forEachIndexed { index, s ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable { onSelect(s) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = s.short,
                        fontWeight = if (index == selected) FontWeight.Bold else FontWeight.Normal,
                        color = if (index == selected) Color.White
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

// 搜索请求通过这两个全局状态从详情页传回列表页
private var searchSeq by mutableStateOf(0)
private var searchRequest by mutableStateOf("")

/** 冒烟用的那本：ISH BARBARIA，6 页，直链，最适合验下载。 */
private const val SMOKE_DOWNLOAD_ID = "4383139"

/** 贴中线夹具：下载目录里的假 gallery id（目录名，token 用）与进度用的 Long id。 */
private const val GLUE_FIXTURE_ID = "glue-fixture"
private const val GLUE_FIXTURE_GID = 999002L

/** 冒烟用的多话构造本 id（不是真站点 id，只在本机下载目录里）。 */
private const val SMOKE_CHAPTER_ID = "999001"

/** 冒烟：造两话各 3 页的下载目录，返回章节名（失败返回 null）。 */
private suspend fun ensureTwoChapterFixture(): List<ChapterFixture.Chapter>? {
    ensureSmokeDownload()
    return ChapterFixture.createTwoChapters(
        site = Site.HITOMI,
        sourceGalleryId = SMOKE_DOWNLOAD_ID,
        targetGalleryId = SMOKE_CHAPTER_ID,
        title = "测试多话本",
    )
}

/** 冒烟：确保那本已经下完（同一安装里前面路由可能已经下过，靠断点扫描跳过）。 */
private suspend fun ensureSmokeDownload(): Boolean {
    if (DownloadStore.localPages(Site.HITOMI, SMOKE_DOWNLOAD_ID) != null) return true
    return IosDownloader.download(Site.HITOMI, SourceId.HITOMI, SMOKE_DOWNLOAD_ID) ==
        DownloadState.FINISHED
}

/** 某一话的页表（从下载目录的 pages.json 还原，不联网）。 */
private fun chapterReaderPages(site: Site, galleryId: String, chapterIndex: Int): List<PageRef>? {
    val chapters = DownloadStore.chapters(site, galleryId)
    val chapter = chapters.getOrNull(chapterIndex) ?: return null
    val localPaths = DownloadStore.chapterLocalPages(site, galleryId, chapterIndex)
    return chapter.manifest.pages.mapIndexed { index, page ->
        PageRef(
            url = page.url,
            width = 0,
            height = 0,
            headers = page.headers,
            localPath = localPaths?.getOrNull(index),
        )
    }
}

/**
 * 冒烟用：不联网，从下载目录里的 `pages.json` 还原阅读器页表。
 *
 * [withLocalPath] = true 时每页带本地路径（阅读器读盘）。
 * [probeUrls] = true 时把每页的 URL 换成**不可解析的探针地址**（`invalid.invalid`）：
 * 这样「页面能显示」就只可能是读了本地文件，不依赖任何网络开关或 Coil 缓存状态。
 */
private fun localReaderPages(
    site: Site,
    galleryId: String,
    withLocalPath: Boolean = true,
    probeUrls: Boolean = false,
): List<PageRef>? {
    val dir = DownloadStore.dirPathOf(site, galleryId) ?: return null
    val manifest = PagesManifest.read(dir) ?: return null
    val paths = if (withLocalPath) DownloadStore.localPages(site, galleryId) else null
    return manifest.pages.mapIndexed { index, page ->
        PageRef(
            url = if (probeUrls) "https://invalid.invalid/probe-$index.webp" else page.url,
            width = 0,
            height = 0,
            headers = if (probeUrls) emptyMap() else page.headers,
            localPath = paths?.getOrNull(index),
        )
    }
}

/**
 * 抽屉顶部插画。Android 用的是一张低多边形熊猫 webp，这里用 Canvas 按同样的构图
 * 画一个几何化版本：草地多边形 + 黑白熊猫剪影。不依赖图片资源，避免包体积和
 * composeResources 的打包问题。
 */
@Composable
private fun PandaHeader() {
    Canvas(modifier = Modifier.fillMaxWidth().height(190.dp)) {
        val w = size.width
        val h = size.height

        // 草地：几段折线拼出的低多边形山坡
        val grass = Path().apply {
            moveTo(0f, h * 0.56f)
            lineTo(w * 0.22f, h * 0.44f)
            lineTo(w * 0.46f, h * 0.54f)
            lineTo(w * 0.72f, h * 0.40f)
            lineTo(w, h * 0.56f)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
        drawPath(grass, Color(0xFF9CC27A))

        // 身体
        drawCircle(Color(0xFF3B3B3B), radius = h * 0.20f, center = Offset(w * 0.56f, h * 0.70f))
        // 头
        drawCircle(Color(0xFFF2F2F2), radius = h * 0.17f, center = Offset(w * 0.56f, h * 0.42f))
        // 耳朵
        drawCircle(Color(0xFF2C2C2C), radius = h * 0.065f, center = Offset(w * 0.45f, h * 0.28f))
        drawCircle(Color(0xFF2C2C2C), radius = h * 0.065f, center = Offset(w * 0.67f, h * 0.28f))
        // 眼罩
        drawCircle(Color(0xFF2C2C2C), radius = h * 0.042f, center = Offset(w * 0.50f, h * 0.41f))
        drawCircle(Color(0xFF2C2C2C), radius = h * 0.042f, center = Offset(w * 0.62f, h * 0.41f))
        // 鼻子
        drawCircle(Color(0xFF1F1F1F), radius = h * 0.018f, center = Offset(w * 0.56f, h * 0.48f))
    }
}
