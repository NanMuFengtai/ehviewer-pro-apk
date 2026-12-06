package com.hippo.ehviewer.ui.screen.picacg

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ehviewer.core.source.PopularPeriod
import com.ehviewer.core.source.QueryMode
import com.ehviewer.core.source.SourceGallery
import com.ehviewer.core.source.SourceQuery
import com.ehviewer.core.source.SourceTag
import com.hippo.ehviewer.picacg.PicacgRepository
import com.hippo.ehviewer.picacg.picacgErrorText
import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

const val PICACG_MODE_LATEST = "latest"
const val PICACG_MODE_POPULAR = "popular"
const val PICACG_MODE_CATEGORY = "category"

@Serializable
data class PicacgListArgs(
    val mode: String = PICACG_MODE_LATEST,
    val period: String = "today",
    val initialQuery: String = "",
)

private const val TAG = "PicacgList"

/**
 * 哔咔列表页状态：最新 / 热门 / 分类 / 搜索。
 *
 * 哔咔必须登录，所以进页面先确认登录态：没登录不请求，直接显示「去登录」，
 * 而不是拿一张空列表让用户以为源坏了。
 */
class PicacgListViewModel(private val args: PicacgListArgs) : ViewModel() {

    var items by mutableStateOf<List<SourceGallery>>(emptyList())
        private set

    var loading by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    var hasMore by mutableStateOf(false)
        private set

    var signedIn by mutableStateOf(PicacgRepository.signedIn())
        private set

    var fake by mutableStateOf(PicacgRepository.fakeMode())
        private set

    var period by mutableStateOf(args.period)
        private set

    var category by mutableStateOf("")
        private set

    var categories by mutableStateOf<List<String>>(emptyList())
        private set

    var appliedQuery by mutableStateOf("")
        private set

    var page by mutableIntStateOf(0)
        private set

    private var started = false
    private var job: Job? = null

    fun ensureLoaded() {
        if (started) return
        started = true
        viewModelScope.launch {
            // 冷启动直接进源：token 只在内存里，先尝试用存的账号恢复，再判断登录态
            PicacgRepository.restoreIfNeeded()
            syncLogin()
            if (!signedIn) return@launch
            loadCategoriesIfNeeded()
            reload()
        }
    }

    /** 从账号页回来时刷新：刚登录的话直接把列表拉起来。 */
    fun onResume() {
        val now = PicacgRepository.signedIn()
        fake = PicacgRepository.fakeMode()
        if (now == signedIn) return
        signedIn = now
        if (now) {
            loadCategoriesIfNeeded()
            reload()
        }
    }

    private fun syncLogin() {
        signedIn = PicacgRepository.signedIn()
        fake = PicacgRepository.fakeMode()
    }

    fun reload() {
        if (!PicacgRepository.signedIn()) {
            syncLogin()
            return
        }
        job?.cancel()
        items = emptyList()
        page = 0
        hasMore = false
        error = null
        fetch(next = 0)
    }

    fun loadMore() {
        if (loading || !hasMore) return
        fetch(next = page + 1)
    }

    fun search(text: String) {
        appliedQuery = text.trim()
        category = ""
        reload()
    }

    fun choosePeriod(value: String) {
        if (value == period) return
        period = value
        appliedQuery = ""
        reload()
    }

    fun chooseCategory(value: String) {
        if (value == category) return
        category = value
        appliedQuery = ""
        reload()
    }

    private fun loadCategoriesIfNeeded() {
        if (categories.isNotEmpty()) return
        viewModelScope.launch {
            runCatching { PicacgRepository.source().categories() }
                .onSuccess {
                    categories = it
                    if (category.isBlank()) category = it.firstOrNull().orEmpty()
                }
                .onFailure { AppLog.w(TAG, "分类加载失败", it) }
        }
    }

    private fun fetch(next: Int) {
        if (loading) return
        loading = true
        job = viewModelScope.launch {
            try {
                val result = PicacgRepository.source().list(buildQuery(next))
                items = if (next == 0) result.galleries else items + result.galleries
                page = next
                hasMore = result.hasMore
                error = null
                AppLog.i(TAG, "page $next loaded ${result.galleries.size} more=${result.hasMore}")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = picacgErrorText(e)
                AppLog.w(TAG, "page $next failed", e)
            } finally {
                loading = false
            }
        }
    }

    private fun buildQuery(next: Int): SourceQuery = when {
        appliedQuery.isNotBlank() -> SourceQuery(
            mode = QueryMode.SEARCH,
            text = appliedQuery,
            page = next,
        )
        args.mode == PICACG_MODE_POPULAR && category.isBlank() -> SourceQuery(
            mode = QueryMode.POPULAR,
            period = popularPeriod(period),
            page = next,
        )
        args.mode == PICACG_MODE_CATEGORY -> SourceQuery(
            mode = QueryMode.TAGS,
            tags = listOf(SourceTag("category", category)),
            page = next,
        )
        else -> SourceQuery(mode = QueryMode.LATEST, page = next)
    }

    private fun popularPeriod(value: String): PopularPeriod = when (value) {
        "week" -> PopularPeriod.WEEK
        "month" -> PopularPeriod.MONTH
        "year" -> PopularPeriod.YEAR
        else -> PopularPeriod.TODAY
    }
}
