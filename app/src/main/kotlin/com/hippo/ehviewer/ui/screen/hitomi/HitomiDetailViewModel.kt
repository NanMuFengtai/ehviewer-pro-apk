package com.hippo.ehviewer.ui.screen.hitomi

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ehviewer.core.source.QueryMode
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceGalleryDetail
import com.ehviewer.core.source.SourceQuery
import com.hippo.ehviewer.hitomi.HitomiRepository
import com.hippo.ehviewer.hitomi.hitomiErrorText
import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.launch

private const val TAG = "HitomiDetail"

/** hitomi 详情页状态：详情 + 相关推荐。 */
class HitomiDetailViewModel(private val id: String) : ViewModel() {

    var detail by mutableStateOf<SourceGalleryDetail?>(null)
        private set

    var related by mutableStateOf<List<SourceGallery>>(emptyList())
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
                val loaded = HitomiRepository.detail(id)
                detail = loaded
                AppLog.i(TAG, "detail $id pages=${loaded.pages.size} tags=${loaded.gallery.tags.size}")
                loadRelated()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = hitomiErrorText(e)
                AppLog.w(TAG, "detail $id failed", e)
            } finally {
                loading = false
            }
        }
    }

    private suspend fun loadRelated() {
        related = try {
            HitomiRepository.source().list(
                SourceQuery(mode = QueryMode.RELATED, relatedTo = id, pageSize = 20),
            ).galleries
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLog.w(TAG, "related $id failed", e)
            emptyList()
        }
    }
}
