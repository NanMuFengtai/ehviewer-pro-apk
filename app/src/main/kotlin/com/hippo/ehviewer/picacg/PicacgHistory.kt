package com.hippo.ehviewer.picacg

import com.hippo.ehviewer.util.AppLog
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import splitties.init.appCtx

private const val TAG = "PicacgHistory"

/**
 * 哔咔的阅读历史/进度。
 *
 * 进度按 **(本子 id, 话)** 记：同一本读到第 2 话第 5 页，和第 1 话的页码互不影响。
 * 和 nhentai 一样不进 Room——哔咔的 id 是字符串，塞进 (SITE, GID) 主键要改迁移，
 * 先单独存 JSON，等数据层真要做「统一历史」再收编。
 */
@Serializable
data class PicacgHistoryEntry(
    val id: String,
    /** 话标识，和 `SourceChapter.id` 一致（"1".."n"）。 */
    val chapter: String,
    val title: String = "",
    val pages: Int = 0,
    val timestamp: Long = 0,
    /** 上次看到第几页（0 基）。 */
    val lastPage: Int = 0,
) {
    val key: String get() = "$id#$chapter"
}

object PicacgHistory {

    private const val MAX = 500

    private val json = Json { ignoreUnknownKeys = true }
    private val file = File(appCtx.filesDir, "picacg/history.json")
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableEntries = MutableStateFlow<List<PicacgHistoryEntry>>(emptyList())

    @Volatile
    private var loaded = false

    val entries: StateFlow<List<PicacgHistoryEntry>> = mutableEntries

    suspend fun load() {
        mutex.withLock { loadLocked() }
    }

    fun record(entry: PicacgHistoryEntry) {
        scope.launch {
            mutex.withLock {
                loadLocked()
                val merged = mutableListOf(entry)
                merged += mutableEntries.value.filter { it.key != entry.key }
                mutableEntries.value = merged.take(MAX)
                saveLocked()
            }
        }
    }

    /** 只更新这一话的页码，不动时间戳顺序以外的字段。 */
    fun saveProgress(id: String, chapter: String, lastPage: Int) {
        scope.launch {
            mutex.withLock {
                loadLocked()
                val existing = mutableEntries.value.firstOrNull { it.key == "$id#$chapter" }
                val updated = existing?.copy(lastPage = lastPage, timestamp = System.currentTimeMillis())
                    ?: PicacgHistoryEntry(
                        id = id,
                        chapter = chapter,
                        timestamp = System.currentTimeMillis(),
                        lastPage = lastPage,
                    )
                mutableEntries.value = (listOf(updated) + mutableEntries.value.filter { it.key != updated.key }).take(MAX)
                saveLocked()
            }
        }
    }

    fun progressOf(id: String, chapter: String): Int = mutableEntries.value.firstOrNull { it.key == "$id#$chapter" }?.lastPage ?: 0

    /**
     * 这本**最近读过**的是哪一话（按时间戳）。
     *
     * 详情页主按钮用它决定续读哪一话：原来固定进第一话，读到第 2 话再回详情会被送回去。
     * 没有记录返回 null。
     */
    fun latestChapter(id: String): String? = mutableEntries.value.filter { it.id == id }.maxByOrNull { it.timestamp }?.chapter

    private fun loadLocked() {
        if (loaded) return
        loaded = true
        runCatching {
            if (!file.isFile) return@runCatching
            mutableEntries.value = json.decodeFromString<List<PicacgHistoryEntry>>(file.readText())
        }.onFailure { AppLog.w(TAG, "读取历史失败", it) }
    }

    private fun saveLocked() {
        runCatching {
            file.parentFile?.mkdirs()
            val part = File(file.parentFile, file.name + ".part")
            part.writeText(json.encodeToString(mutableEntries.value))
            if (!part.renameTo(file)) {
                file.delete()
                if (!part.renameTo(file)) {
                    part.copyTo(file, overwrite = true)
                    part.delete()
                }
            }
        }.onFailure { AppLog.w(TAG, "保存历史失败", it) }
    }
}
