package com.hippo.ehviewer.util

import java.io.File
import java.io.IOException

/**
 * 一块存储区域：能清还是只能看、清之前会影响什么。
 *
 * `cleanable = false` 的那几类不是「懒得做」，是清了会丢数据：
 * 数据库删了整库没了，同步日志里可能有还没推到远端的 op，删了那部分同步历史就回不来。
 */
enum class StorageKind(
    val cleanable: Boolean,
    /** 能不能一按就清——下载类要二次确认，因为删的是书。 */
    val needsConfirm: Boolean = false,
) {
    THUMBNAILS(cleanable = true),
    READER_IMAGE_CACHE(cleanable = true),
    DOWNLOAD_IMAGES(cleanable = true, needsConfirm = true),
    DOWNLOAD_ARCHIVES(cleanable = true, needsConfirm = true),
    DATABASE(cleanable = false),
    SYNC_LOG(cleanable = false),
    APP_LOG(cleanable = true),
    TEMP(cleanable = true),
    OTHER(cleanable = false),
}

data class StorageEntry(val kind: StorageKind, val bytes: Long, val files: Int)

/**
 * 要做统计的目录。抽成参数是为了能在 JVM 单测里传临时目录——
 * 直接读 `appCtx` 的话这段逻辑只能靠设备验，而「算错大小」恰恰是最该单测的。
 *
 * [download] 为 null 表示用户把下载目录放到了 SAF（`content://`），
 * 这一块统计不到，界面上要如实说「无法统计」，不能当成 0。
 */
data class StoragePaths(
    val thumbCache: File,
    /** 阅读器按源分的图片缓存（`cache/image_cache`、`cache/hitomi` 这类），清了下次重新拉。 */
    val readerImageCache: List<File> = emptyList(),
    val download: File?,
    val database: File,
    val syncLog: File,
    val appLog: File,
    val crashLog: File,
    val cacheDir: File,
    val filesDir: File,
)

object StorageUsage {
    /**
     * 逐块统计。`cacheDir` / `filesDir` 是总口径，已知子项从那里面扣，
     * 剩下的进 `OTHER`——这样各项之和一定等于总占用，不会出现「加起来比总数还大」。
     */
    fun measure(paths: StoragePaths): List<StorageEntry> {
        val thumbs = sizeOf(paths.thumbCache)
        val readerCache = paths.readerImageCache.fold(StorageEntry(StorageKind.READER_IMAGE_CACHE, 0L, 0)) { acc, dir ->
            val one = sizeOf(dir)
            StorageEntry(StorageKind.READER_IMAGE_CACHE, acc.bytes + one.bytes, acc.files + one.files)
        }

        val (downloadImages, downloadArchives) = if (paths.download == null) {
            null to null
        } else {
            splitDownload(paths.download)
        }

        // 统计整个 databases 目录：只量 eh.db + -wal + -shm 会比 du 少一个目录项和可能的 journal
        val database = sizeOf(paths.database.parentFile ?: paths.database)
        val syncLog = sizeOf(paths.syncLog)
        val logs = sizeOf(paths.appLog)
        val crashes = sizeOf(paths.crashLog)
        val appLog = StorageEntry(StorageKind.APP_LOG, logs.bytes + crashes.bytes, logs.files + crashes.files)

        val wholeCache = sizeOf(paths.cacheDir)
        val temp = (wholeCache.bytes - thumbs.bytes - readerCache.bytes).coerceAtLeast(0L)
        val tempFiles = (wholeCache.files - thumbs.files - readerCache.files).coerceAtLeast(0)

        val wholeFiles = sizeOf(paths.filesDir)
        val knownFiles = appLog.bytes + syncLog.bytes
        val otherFiles = (wholeFiles.bytes - knownFiles).coerceAtLeast(0L)

        return buildList {
            add(StorageEntry(StorageKind.THUMBNAILS, thumbs.bytes, thumbs.files))
            if (paths.readerImageCache.isNotEmpty()) {
                add(StorageEntry(StorageKind.READER_IMAGE_CACHE, readerCache.bytes, readerCache.files))
            }
            if (downloadImages != null) add(StorageEntry(StorageKind.DOWNLOAD_IMAGES, downloadImages.bytes, downloadImages.files))
            if (downloadArchives != null) add(StorageEntry(StorageKind.DOWNLOAD_ARCHIVES, downloadArchives.bytes, downloadArchives.files))
            add(StorageEntry(StorageKind.DATABASE, database.bytes, database.files))
            add(StorageEntry(StorageKind.SYNC_LOG, syncLog.bytes, syncLog.files))
            add(StorageEntry(StorageKind.APP_LOG, appLog.bytes, appLog.files))
            add(StorageEntry(StorageKind.TEMP, temp, tempFiles))
            add(StorageEntry(StorageKind.OTHER, otherFiles, (wholeFiles.files - appLog.files - syncLog.files).coerceAtLeast(0)))
        }
    }

    fun total(entries: List<StorageEntry>): Long = entries.sumOf { it.bytes }

    /** 清一类，返回真正删掉的大小（清完再量一遍，不按清之前记账）。 */
    fun clean(kind: StorageKind, paths: StoragePaths): StorageEntry {
        val before = measure(paths).firstOrNull { it.kind == kind }
            ?: return StorageEntry(kind, 0L, 0)
        if (!kind.cleanable) return StorageEntry(kind, 0L, 0)
        when (kind) {
            StorageKind.THUMBNAILS -> deleteChildren(paths.thumbCache)
            StorageKind.READER_IMAGE_CACHE -> paths.readerImageCache.forEach { deleteChildren(it) }
            StorageKind.APP_LOG -> {
                deleteChildren(paths.appLog)
                deleteChildren(paths.crashLog)
            }
            StorageKind.TEMP -> {
                // thumb 是 Coil 自己的缓存，属于 THUMBNAILS 那一项，清临时文件时跳过它
                paths.cacheDir.listFiles()?.forEach { child ->
                    // thumb 和阅读器缓存各算一项，清临时文件不能把它们带走
                    if (child.name != paths.thumbCache.name && child !in paths.readerImageCache) deleteTree(child)
                }
            }
            StorageKind.DOWNLOAD_IMAGES, StorageKind.DOWNLOAD_ARCHIVES -> {
                val root = paths.download ?: return StorageEntry(kind, 0L, 0)
                val (images, archives) = splitDownload(root)
                val target = if (kind == StorageKind.DOWNLOAD_IMAGES) images else archives
                // 删到文件级，不删整本书的目录：一个书目录里既有原图也可能有 .cbz，
                // 删目录会把另一类（用户没选的那一项）一起带走。
                val wantArchive = kind == StorageKind.DOWNLOAD_ARCHIVES
                root.walkTopDown()
                    .filter { it.isFile && isArchive(it) == wantArchive }
                    .forEach { it.delete() }
                pruneEmptyDirs(root)
                return StorageEntry(kind, target.bytes, target.files)
            }
            StorageKind.DATABASE, StorageKind.SYNC_LOG, StorageKind.OTHER -> {}
        }
        val after = measure(paths).firstOrNull { it.kind == kind }
        return StorageEntry(kind, (before.bytes - (after?.bytes ?: 0L)).coerceAtLeast(0L), before.files)
    }

    private fun sizeOf(vararg files: File): StorageEntry {
        var bytes = 0L
        var count = 0
        files.forEach { file ->
            if (!file.exists()) return@forEach
            if (file.isFile) {
                bytes += file.length()
                count++
            } else {
                file.walkTopDown().forEach { f ->
                    if (f.isFile) {
                        bytes += f.length()
                        count++
                    }
                }
            }
        }
        return StorageEntry(StorageKind.OTHER, bytes, count)
    }

    private fun sizeOf(file: File, also: List<File>): StorageEntry = sizeOf(*([file] + also).toTypedArray())

    /** 下载目录按文件类型拆两块：`.cbz` 是归档，其余是原图。 */
    private fun splitDownload(root: File): Pair<StorageEntry, StorageEntry> {
        var imageBytes = 0L
        var imageFiles = 0
        var archiveBytes = 0L
        var archiveFiles = 0
        root.walkTopDown().forEach { f ->
            if (!f.isFile) return@forEach
            if (f.name.endsWith(".cbz", ignoreCase = true) || f.name.endsWith(".zip", ignoreCase = true)) {
                archiveBytes += f.length()
                archiveFiles++
            } else {
                imageBytes += f.length()
                imageFiles++
            }
        }
        return StorageEntry(StorageKind.DOWNLOAD_IMAGES, imageBytes, imageFiles) to
            StorageEntry(StorageKind.DOWNLOAD_ARCHIVES, archiveBytes, archiveFiles)
    }

    /** 清完空目录，别在磁盘上留一堆空壳。 */
    private fun pruneEmptyDirs(root: File) {
        root.walkBottomUp().filter { it.isDirectory && it != root }.forEach { dir ->
            if (dir.list()?.isEmpty() == true) dir.delete()
        }
    }

    private fun isArchive(file: File) = file.name.endsWith(".cbz", ignoreCase = true) || file.name.endsWith(".zip", ignoreCase = true)

    private fun deleteChildren(dir: File) {
        dir.listFiles()?.forEach { deleteTree(it) }
    }

    private fun deleteTree(file: File) {
        try {
            if (file.isDirectory) file.deleteRecursively() else file.delete()
        } catch (_: IOException) {
            // 清不掉就留着，下一轮统计会如实反映（不静默吞成 0）
        }
    }
}
