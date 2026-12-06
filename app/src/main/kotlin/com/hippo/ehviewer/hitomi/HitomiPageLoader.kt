package com.hippo.ehviewer.hitomi

import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.files.delete
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.sendTo
import com.ehviewer.core.model.GalleryInfo.Companion.NOT_FAVORITED
import com.ehviewer.core.model.SiteKey
import com.ehviewer.core.source.SourceGalleryDetail
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.gallery.PageLoader
import com.hippo.ehviewer.image.ImageSource
import com.hippo.ehviewer.image.PathSource
import com.hippo.ehviewer.util.AppLog
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import okio.Path

/** 在飞 + 排队的请求上限，网络卡死时不能无限堆协程。 */
private const val MAX_QUEUED_REQUESTS = 12

private const val TAG = "HitomiPageLoader"

/**
 * hitomi 的阅读器页加载器。
 *
 * 复用 E 站的 [PageLoader]，只替换取图：详情里已经带着带 Referer 头的 webp 地址，
 * 下载到 `cacheDir/hitomi/<id>/<页号>.webp`；404 时刷新一次 gg.js 再试。
 */
class HitomiPageLoader(
    scope: CoroutineScope,
    initial: SourceGalleryDetail,
    startPage: Int,
) : PageLoader(scope, null, startPage, initial.pages.size) {

    private var detail: SourceGalleryDetail = initial
    private val jobs = ConcurrentHashMap<Int, Job>()

    private val galleryId: String get() = detail.gallery.id

    override val title: String
        get() = detail.gallery.title.ifBlank { "hitomi #${detail.gallery.id}" }

    override val autoSaveProgress: Boolean get() = true

    override val supportsManualRefresh: Boolean get() = true

    override fun getImageExtension(index: Int): String? = "webp"

    /**
     * hitomi 没有账号也没有网络历史接口，进度直接落 Room（site=hitomi）。
     * 基类的 saveProgress 只在 info != null 时写库，这里 info 是 null，所以必须自己落。
     *
     * [autoSaveProgress] 打开：翻一屏就写一次，阅读器被系统杀掉也不会丢进度。
     *
     * 注意 PROGRESS 的 (SITE, GID) 外键指向 GALLERIES：hitomi 的这本没进元数据表时，
     * 直接 upsert PROGRESS 会抛 SQLiteConstraintException，所以先补一行最小元数据。
     * 写库失败只记日志，绝不让它把阅读器（和它的 coroutineScope）带崩。
     */
    override fun saveReadProgress(index: Int) {
        val gid = galleryId.toLongOrNull() ?: return
        launchProgressWrite {
            runCatching {
                if (!EhDB.syncGalleryExists(SiteKey.HITOMI, gid)) {
                    EhDB.putGalleryInfo(galleryRow(gid))
                }
                EhDB.putReadProgress(SiteKey.HITOMI, gid, index)
            }.onFailure {
                AppLog.w(TAG, "save progress $gid=$index failed", it)
            }
        }
    }

    /** PROGRESS 外键需要的最小 GALLERIES 行；标题/页数在重新读这本时还能用上。 */
    private fun galleryRow(gid: Long) = GalleryEntity(
        gid = gid,
        token = galleryId,
        title = detail.gallery.title.ifBlank { "hitomi #$gid" },
        titleJpn = null,
        thumbKey = null,
        category = 0,
        posted = null,
        uploader = null,
        rating = 0f,
        simpleTags = null,
        pages = detail.pages.size,
        simpleLanguage = null,
        favoriteSlot = NOT_FAVORITED,
        site = SiteKey.HITOMI,
    )

    override fun save(index: Int, file: Path): Boolean = runCatching {
        val source = HitomiImages.pageFile(galleryId, index)
        if (!source.exists()) return false
        file.delete()
        source sendTo file
        true
    }.getOrDefault(false)

    override fun onRequest(index: Int, force: Boolean, orgImg: Boolean) {
        if (index !in detail.pages.indices) {
            notifyPageFailed(index, "Invalid page")
            return
        }
        if (force) {
            jobs.remove(index)?.cancel()
            HitomiImages.pageFile(galleryId, index).delete()
        }
        if (jobs[index]?.isActive == true) return
        if (jobs.size >= MAX_QUEUED_REQUESTS) return
        val job = scope.launch {
            try {
                HitomiImages.ensure(galleryId, index, detail.pages[index])
                notifySourceReady(index)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 图片 404 多半是 gg.js 的 w1/w2 映射轮换了：刷新一次详情再试
                val retried = runCatching {
                    val fresh = HitomiRepository.detail(galleryId, refreshImages = true)
                    if (index < fresh.pages.size) {
                        detail = fresh
                        HitomiImages.ensure(galleryId, index, fresh.pages[index])
                    } else {
                        null
                    }
                }.getOrNull()
                if (retried != null) {
                    notifySourceReady(index)
                } else {
                    notifyPageFailed(index, hitomiErrorText(e))
                }
            }
        }
        jobs[index] = job
        job.invokeOnCompletion { jobs.remove(index, job) }
    }

    override fun prefetchPages(pages: List<Int>, bounds: IntRange) {
        pages.forEach { onRequest(it) }
    }

    override fun isRequestInFlight(index: Int): Boolean = jobs[index]?.isActive == true || isDecoding(index)

    override fun cancelAllRequests() {
        val snapshot = jobs.values.toList()
        jobs.clear()
        snapshot.forEach { it.cancel() }
    }

    override fun openSource(index: Int): ImageSource = object : PathSource {
        override val source = HitomiImages.pageFile(galleryId, index)
        override val type = "webp"
        override fun close() = Unit
    }
}

/** 打开阅读器前把详情（含页表）拉齐。 */
suspend inline fun <T> useHitomiPageLoader(
    id: String,
    startPage: Int,
    crossinline block: suspend (PageLoader) -> T,
): T = coroutineScope {
    val detail = HitomiRepository.detail(id)
    require(detail.pages.isNotEmpty()) { "hitomi 这本没有可读的页" }
    block(HitomiPageLoader(this, detail, startPage))
}
