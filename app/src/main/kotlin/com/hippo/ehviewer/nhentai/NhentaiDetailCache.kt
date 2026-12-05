package com.hippo.ehviewer.nhentai

import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * nhentai 详情缓存。
 *
 * 详情接口一次就返回全部页表，重复请求纯属浪费：从阅读器返回、从历史再点进来、
 * 阅读器自己拿页表，都应该复用同一份。
 *
 * 只放内存，12 条 LRU，30 分钟过期 —— 够覆盖一次使用流程，又不会吃到旧数据。
 */
object NhentaiDetailCache {
    private const val MAX_ENTRIES = 12
    private const val TTL_MS = 30 * 60 * 1000L

    private data class Entry(val detail: NhentaiApi.Detail, val at: Long)

    private val lock = Any()
    private val map = object : LinkedHashMap<Long, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Entry>?): Boolean = size > MAX_ENTRIES
    }

    fun get(id: Long): NhentaiApi.Detail? = synchronized(lock) {
        val entry = map[id] ?: return null
        if (System.currentTimeMillis() - entry.at > TTL_MS) {
            map.remove(id)
            null
        } else {
            entry.detail
        }
    }

    fun put(detail: NhentaiApi.Detail) {
        synchronized(lock) { map[detail.id] = Entry(detail, System.currentTimeMillis()) }
    }

    fun invalidate(id: Long) {
        synchronized(lock) { map.remove(id) }
    }

    /** 正在预热的 id，避免同一个本子被连点几次时重复请求。 */
    private val warming = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private val warmScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 点击时预热。
     *
     * 列表点进详情有 220ms 的转场，这段时间用来把详情接口的请求发出去、写进缓存；
     * 网络正常时进到详情页就已经有数据，不用对着转圈等。
     * 失败就算了，详情页自己还会再请求一次。
     */
    fun warm(id: Long) {
        if (get(id) != null) return
        if (!warming.add(id)) return
        warmScope.launch {
            runCatching { NhentaiApi.detail(id) }
                .onSuccess { put(it) }
                .onFailure { AppLog.w("NhentaiDetailCache", "预热 $id 失败：${it.message}") }
            warming.remove(id)
        }
    }
}
