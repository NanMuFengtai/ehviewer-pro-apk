package com.ehviewer.core.source.hitomi

import kotlin.time.Clock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 进程内 TTL + LRU 缓存。
 *
 * core 不引 Android 的 LruCache/Synchronized，所有取值都在协程里发生，
 * 所以用 [Mutex] 串行化即可。写入时把 key 挪到队尾，超上限就丢最旧的。
 */
internal class TtlCache<K : Any, V : Any>(
    private val maxSize: Int,
    private val ttlMillis: Long,
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private class Entry<V>(val value: V, val at: Long)

    private val mutex = Mutex()
    private val entries = LinkedHashMap<K, Entry<V>>()

    suspend fun get(key: K): V? = mutex.withLock {
        val entry = entries[key] ?: return@withLock null
        if (clock() - entry.at > ttlMillis) {
            entries.remove(key)
            return@withLock null
        }
        // 命中后挪到队尾，保持「最近最少使用」在队首
        entries.remove(key)
        entries[key] = entry
        entry.value
    }

    suspend fun put(key: K, value: V) = mutex.withLock {
        entries.remove(key)
        entries[key] = Entry(value, clock())
        while (entries.size > maxSize) {
            val oldest = entries.keys.firstOrNull() ?: break
            entries.remove(oldest)
        }
    }

    suspend fun clear() = mutex.withLock { entries.clear() }
}
