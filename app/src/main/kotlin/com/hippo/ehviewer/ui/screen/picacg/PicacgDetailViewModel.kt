package com.hippo.ehviewer.ui.screen.picacg

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.source.picacg.PicacgId
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Sites
import com.hippo.ehviewer.favorites.FavoriteMirror
import com.hippo.ehviewer.picacg.PicacgChapterDownload
import com.hippo.ehviewer.picacg.PicacgDownloads
import com.hippo.ehviewer.picacg.PicacgRepository
import com.hippo.ehviewer.picacg.picacgErrorText
import com.hippo.ehviewer.picacg.picacgGalleryEntity
import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val TAG = "PicacgDetail"

/** 详情页状态：一本书 + 它的章节列表（`detail.chapters`）+ 相关推荐的卡片。 */
class PicacgDetailViewModel(private val id: String) : ViewModel() {

    var detail by mutableStateOf<SourceGalleryDetail?>(null)
        private set

    /** 相关推荐：契约里只有 id，卡片要封面/标题，所以单独拉一次。 */
    var related by mutableStateOf<List<SourceGallery>>(emptyList())
        private set

    var loading by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /** 本地收藏（和网络收藏是两条独立的轴，可以同时为真）。 */
    var localFavorited by mutableStateOf(false)
        private set

    /** 网络收藏状态：null = 还不知道（未登录 / 请求失败），UI 用它在菜单里给不同文案。 */
    var networkFavorited by mutableStateOf<Boolean?>(null)
        private set

    var favBusy by mutableStateOf(false)
        private set

    /** 收藏操作的提示（成功/失败都走这里，不静默）。 */
    var favMessage by mutableStateOf<String?>(null)

    /**
     * 每话的本地下载状态，key 是章节 id。
     *
     * 和下载页是两套读法：那边读 `DOWNLOADS` 里整本的记录，这边读各话目录的清单，
     * 所以「只下了第 2 话」时这里只有第 2 话有值，而下载页仍然是整本那一条。
     */
    var chapterDownloads by mutableStateOf<Map<String, PicacgChapterDownload>>(emptyMap())
        private set

    private var job: Job? = null

    fun ensureLoaded() {
        if (detail != null || loading) return
        load()
    }

    /**
     * 读两条收藏轴的状态。
     *
     * 本地直接查库；网络要发一次详情请求（`isFavourite`），未登录或失败就保持 null——
     * 不能默认 false，否则菜单会把「已收藏」显示成「加入收藏」。
     */
    fun refreshFavoriteState() {
        viewModelScope.launch {
            val info = detail?.let { runCatching { picacgGalleryEntity(it) }.getOrNull() }
            localFavorited = info?.let { runCatching { EhDB.containLocalFavorites(it.site, it.gid) }.getOrDefault(false) } ?: false
            if (!PicacgRepository.signedIn()) {
                networkFavorited = null
                return@launch
            }
            networkFavorited = runCatching { PicacgRepository.source().favoriteState(id) }
                .onFailure { AppLog.w(TAG, "favoriteState $id failed", it) }
                .getOrNull()
        }
    }

    suspend fun toggleLocalFavorite(): Boolean {
        val info = detail?.let { runCatching { picacgGalleryEntity(it) }.getOrNull() } ?: return false
        favBusy = true
        return try {
            if (EhDB.containLocalFavorites(info.site, info.gid)) {
                EhDB.removeLocalFavorites(info)
                localFavorited = false
            } else {
                EhDB.putLocalFavorites(info)
                localFavorited = true
            }
            true
        } catch (e: Throwable) {
            favMessage = e.message ?: "本地收藏失败"
            false
        } finally {
            favBusy = false
        }
    }

    /** 加入/移出网络收藏。失败抛给界面显示文案，不假装成功。 */
    suspend fun toggleNetworkFavorite(): Boolean {
        if (!PicacgRepository.signedIn()) {
            favMessage = "哔咔网络收藏需要登录"
            return false
        }
        favBusy = true
        return try {
            val next = !(networkFavorited ?: false)
            PicacgRepository.source().setFavorite(id, next)
            networkFavorited = next
            // 双写：站内成功后镜像到本机（哔咔的 gid 只能取前 15 位，完整 id 另存 gidText）
            val gid = runCatching { PicacgId.toLongGid(id) }.getOrDefault(0L)
            if (next) {
                FavoriteMirror.onFavorited(
                    site = Sites.PICACG,
                    gid = gid,
                    gidText = id,
                    title = detail?.gallery?.title ?: id,
                    thumbKey = detail?.gallery?.cover?.urls?.firstOrNull(),
                )
            } else {
                FavoriteMirror.onUnfavorited(Sites.PICACG, gid)
            }
            true
        } catch (e: Throwable) {
            favMessage = picacgErrorText(e)
            false
        } finally {
            favBusy = false
        }
    }

    /**
     * 重读各话的本地下载状态（下完/删完都要调）。
     *
     * 整段读盘在 IO 上做（[PicacgDownloads.chapterPages] 内部一次读完），主线程只拿结果
     * 改状态——以前是一话两次读盘、还都在 `viewModelScope` 的主线程上，StrictMode 一片红。
     *
     * 顺带把下载页卡片的「xP」校正一次：删完话卡片还写着旧页数，就是这里漏了刷新。
     */
    fun refreshChapterDownloads() {
        val chapterIds = detail?.chapters?.map { it.id } ?: return
        viewModelScope.launch {
            chapterDownloads = runCatching { PicacgDownloads.chapterPages(id, chapterIds) }
                .onFailure { AppLog.w(TAG, "refreshChapterDownloads $id failed", it) }
                .getOrDefault(emptyMap())
            runCatching { PicacgDownloads.syncPageTotal(id) }
                .onFailure { AppLog.w(TAG, "syncPageTotal $id failed", it) }
        }
    }

    /** 删掉一话的本地文件；返回还剩几话（0 表示整本记录也撤了）。 */
    suspend fun deleteChapter(chapter: String): Int {
        val left = runCatching { PicacgDownloads.deleteChapter(id, chapter) }
            .onFailure { AppLog.w(TAG, "delete chapter $id/$chapter failed", it) }
            .getOrDefault(0)
        refreshChapterDownloads()
        return left
    }

    fun load(chapter: String? = null) {
        job?.cancel()
        loading = true
        error = null
        job = viewModelScope.launch {
            try {
                detail = PicacgRepository.source().detail(id, chapter)
                error = null
                // 推荐是锦上添花：失败就留空，不覆盖主内容
                related = runCatching { PicacgRepository.source().related(id) }
                    .onFailure { AppLog.w(TAG, "related $id failed", it) }
                    .getOrDefault(emptyList())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 网络挂了但这一本下载过：用本地的章节表和页表顶上，下载页点进来照样能读
                val local = runCatching { PicacgDownloads.localDetail(id, chapter) }.getOrNull()
                if (local != null) {
                    detail = local
                    related = emptyList()
                    error = null
                    AppLog.i(TAG, "detail $id from local (${local.chapters.size} chapters)")
                } else {
                    error = picacgErrorText(e)
                    AppLog.w(TAG, "detail $id failed", e)
                }
            } finally {
                loading = false
                refreshChapterDownloads()
            }
        }
    }
}
