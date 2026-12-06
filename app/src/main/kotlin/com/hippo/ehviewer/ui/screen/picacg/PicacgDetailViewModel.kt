package com.hippo.ehviewer.ui.screen.picacg

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ehviewer.core.source.SourceGalleryDetail
import com.hippo.ehviewer.picacg.PicacgRepository
import com.hippo.ehviewer.picacg.picacgErrorText
import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val TAG = "PicacgDetail"

/** 详情页状态：一本书 + 它的章节列表（`detail.chapters`）。 */
class PicacgDetailViewModel(private val id: String) : ViewModel() {

    var detail by mutableStateOf<SourceGalleryDetail?>(null)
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
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = picacgErrorText(e)
                AppLog.w(TAG, "detail $id failed", e)
            } finally {
                loading = false
            }
        }
    }
}
