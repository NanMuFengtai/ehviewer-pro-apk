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

    private var job: Job? = null

    fun ensureLoaded() {
        if (detail != null || loading) return
        load()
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
            }
        }
    }
}
