package com.hippo.ehviewer.ui.screen.htmanga

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ehviewer.core.source.SourceGalleryDetail
import com.hippo.ehviewer.htmanga.HtmangaRepository
import com.hippo.ehviewer.htmanga.htmangaErrorText
import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.launch

private const val TAG = "HtmangaDetail"

/** 绅士漫画详情：一次拉详情 + 整本图片表（阅读器直接用）。 */
class HtmangaDetailViewModel(private val id: String) : ViewModel() {

    var detail by mutableStateOf<SourceGalleryDetail?>(null)
        private set

    var loading by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    private var started = false

    fun ensureLoaded() {
        if (started) return
        started = true
        fetch()
    }

    fun reload() = fetch()

    private fun fetch() {
        if (loading) return
        loading = true
        error = null
        viewModelScope.launch {
            try {
                val loaded = HtmangaRepository.detail(id)
                detail = loaded
                AppLog.i(TAG, "detail $id pages=${loaded.pages.size} tags=${loaded.gallery.tags.size}")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = htmangaErrorText(e)
                AppLog.w(TAG, "detail $id failed", e)
            } finally {
                loading = false
            }
        }
    }
}
