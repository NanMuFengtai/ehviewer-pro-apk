package com.hippo.ehviewer.ui.screen.picacg

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceGalleryDetail
import com.hippo.ehviewer.picacg.PicacgDownloads
import com.hippo.ehviewer.picacg.PicacgRepository
import com.hippo.ehviewer.picacg.picacgErrorText
import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val TAG = "PicacgDetail"

/** 一话的本地下载状态：已下好几页 / 清单里几页。没下载过的话不出现在表里。 */
data class PicacgChapterDownload(val downloaded: Int, val total: Int) {
    val complete: Boolean get() = total > 0 && downloaded >= total
}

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

    /** 重读各话的本地下载状态（下完/删完都要调）。 */
    fun refreshChapterDownloads() {
        viewModelScope.launch {
            val chapters = detail?.chapters ?: return@launch
            val map = mutableMapOf<String, PicacgChapterDownload>()
            chapters.forEach { chapter ->
                // 清单里连一页都没有 = 没下过，不进表（界面据此显示「下载」而不是「已下载 0 页」）
                val total = runCatching { PicacgDownloads.chapterTotalPages(id, chapter.id) }.getOrDefault(0)
                if (total > 0) {
                    map[chapter.id] = PicacgChapterDownload(
                        downloaded = runCatching { PicacgDownloads.localPageCount(id, chapter.id) }.getOrDefault(0),
                        total = total,
                    )
                }
            }
            chapterDownloads = map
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
