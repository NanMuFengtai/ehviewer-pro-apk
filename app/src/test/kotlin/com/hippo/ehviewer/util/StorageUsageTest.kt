package com.hippo.ehviewer.util

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 存储统计与清理。
 *
 * 判据就是码匠要的那几条：各项之和 = 总量、清理只删对应项、清完的字节数是真删掉的量。
 * 全部在临时目录上跑，不碰设备。
 */
class StorageUsageTest {
    private lateinit var root: File
    private lateinit var paths: StoragePaths

    private fun file(path: String, size: Int): File = File(root, path).apply {
        parentFile?.mkdirs()
        writeBytes(ByteArray(size))
    }

    @Before
    fun setUp() {
        root = Files.createTempDirectory("storage-usage").toFile()
        // 缓存：thumb 两项，temp 与导出的临时文件各一项
        file("cache/thumb/a.bin", 100)
        file("cache/thumb/b.bin", 200)
        file("cache/temp/x", 300)
        file("cache/export-1.db", 700)
        // 阅读器缓存按源分目录，和缩略图、临时文件是三个不同的桶
        file("cache/image_cache/a", 600)
        file("cache/hitomi/b", 800)
        // 应用私有文件：日志、崩溃、同步日志、标签翻译
        file("files/logs/2026.log", 200)
        file("files/crash/c1.log", 50)
        file("files/sync/dev1.ops.jsonl", 400)
        file("files/tag-translations/t", 50)
        // 数据库（含 -wal）
        file("databases/eh.db", 3000)
        file("databases/eh.db-wal", 100)
        // 下载：一本书里有原图和归档各一份，还有一份清单
        file("download/书A/01-第一话/1.jpg", 1000)
        file("download/书A/01-第一话/pages.json", 10)
        file("download/书A/1.cbz", 5000)

        paths = StoragePaths(
            thumbCache = File(root, "cache/thumb"),
            readerImageCache = listOf(File(root, "cache/image_cache"), File(root, "cache/hitomi")),
            download = File(root, "download"),
            database = File(root, "databases/eh.db"),
            syncLog = File(root, "files/sync"),
            appLog = File(root, "files/logs"),
            crashLog = File(root, "files/crash"),
            cacheDir = File(root, "cache"),
            filesDir = File(root, "files"),
        )
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun List<StorageEntry>.bytesOf(kind: StorageKind) = first { it.kind == kind }.bytes

    /** 每一类都落在该落的地方，数字是逐文件累加的。 */
    @Test
    fun measuresEachKind() {
        val entries = StorageUsage.measure(paths)
        assertEquals(300, entries.bytesOf(StorageKind.THUMBNAILS))
        assertEquals(1400, entries.bytesOf(StorageKind.READER_IMAGE_CACHE))
        assertEquals(1010, entries.bytesOf(StorageKind.DOWNLOAD_IMAGES))
        assertEquals(5000, entries.bytesOf(StorageKind.DOWNLOAD_ARCHIVES))
        assertEquals(3100, entries.bytesOf(StorageKind.DATABASE))
        assertEquals(400, entries.bytesOf(StorageKind.SYNC_LOG))
        assertEquals(250, entries.bytesOf(StorageKind.APP_LOG))
        assertEquals(1000, entries.bytesOf(StorageKind.TEMP))
        assertEquals(50, entries.bytesOf(StorageKind.OTHER))
        assertEquals(300 + 1400 + 1010 + 5000 + 3100 + 400 + 250 + 1000 + 50, StorageUsage.total(entries))
    }

    /** 各项之和必须等于总占用，不能出现「加起来比总数还大」。 */
    @Test
    fun entriesSumToTotalOfBothRoots() {
        val entries = StorageUsage.measure(paths)
        val fromDisk = File(root, "cache").walkTopDown().plus(File(root, "files").walkTopDown())
            .filter { it.isFile }.sumOf { it.length() } +
            File(root, "databases").walkTopDown().filter { it.isFile }.sumOf { it.length() } +
            File(root, "download").walkTopDown().filter { it.isFile }.sumOf { it.length() }
        assertEquals(fromDisk, StorageUsage.total(entries))
    }

    /** 清理只删这一类，别的类一个字节都不动。 */
    @Test
    fun cleanThumbnailsOnly() {
        val before = StorageUsage.measure(paths)
        val cleaned = StorageUsage.clean(StorageKind.THUMBNAILS, paths)
        assertEquals(300, cleaned.bytes)
        assertEquals(0, StorageUsage.measure(paths).bytesOf(StorageKind.THUMBNAILS))
        // 临时文件和下载都没被带走
        assertEquals(before.bytesOf(StorageKind.TEMP), StorageUsage.measure(paths).bytesOf(StorageKind.TEMP))
        assertEquals(before.bytesOf(StorageKind.DOWNLOAD_ARCHIVES), StorageUsage.measure(paths).bytesOf(StorageKind.DOWNLOAD_ARCHIVES))
        // 保留 thumb 目录本身，Coil 下次直接往里写
        assertTrue(paths.thumbCache.isDirectory)
    }

    /** 清原图不能连 .cbz 一起删——它们在同一个书目录里。 */
    @Test
    fun cleanImagesKeepsArchives() {
        val cleaned = StorageUsage.clean(StorageKind.DOWNLOAD_IMAGES, paths)
        assertEquals(1010, cleaned.bytes)
        assertEquals(0, StorageUsage.measure(paths).bytesOf(StorageKind.DOWNLOAD_IMAGES))
        assertEquals(5000, StorageUsage.measure(paths).bytesOf(StorageKind.DOWNLOAD_ARCHIVES))
        assertTrue(File(root, "download/书A/1.cbz").exists())
        assertFalse(File(root, "download/书A/01-第一话/1.jpg").exists())
    }

    /** 反过来也一样：清归档不能把原图删了。 */
    @Test
    fun cleanArchivesKeepsImages() {
        val cleaned = StorageUsage.clean(StorageKind.DOWNLOAD_ARCHIVES, paths)
        assertEquals(5000, cleaned.bytes)
        assertEquals(1010, StorageUsage.measure(paths).bytesOf(StorageKind.DOWNLOAD_IMAGES))
        assertFalse(File(root, "download/书A/1.cbz").exists())
        assertTrue(File(root, "download/书A/01-第一话/1.jpg").exists())
    }

    /** 清日志只清 logs + crash，同步日志（可能有没推上去的 op）必须留着。 */
    @Test
    fun cleanAppLogKeepsSyncLog() {
        val cleaned = StorageUsage.clean(StorageKind.APP_LOG, paths)
        assertEquals(250, cleaned.bytes)
        assertEquals(0, StorageUsage.measure(paths).bytesOf(StorageKind.APP_LOG))
        assertEquals(400, StorageUsage.measure(paths).bytesOf(StorageKind.SYNC_LOG))
    }

    /** 清临时文件跳过 thumb，那是另一个桶。 */
    @Test
    fun cleanTempKeepsThumbnails() {
        val cleaned = StorageUsage.clean(StorageKind.TEMP, paths)
        assertEquals(1000, cleaned.bytes)
        assertEquals(0, StorageUsage.measure(paths).bytesOf(StorageKind.TEMP))
        assertEquals(300, StorageUsage.measure(paths).bytesOf(StorageKind.THUMBNAILS))
        // 阅读器缓存也是单独的桶，不能被「清临时文件」带走
        assertEquals(1400, StorageUsage.measure(paths).bytesOf(StorageKind.READER_IMAGE_CACHE))
    }

    /** 清阅读器缓存只清那几个源目录，缩略图和临时文件不受影响。 */
    @Test
    fun cleanReaderCacheOnly() {
        val cleaned = StorageUsage.clean(StorageKind.READER_IMAGE_CACHE, paths)
        assertEquals(1400, cleaned.bytes)
        assertEquals(0, StorageUsage.measure(paths).bytesOf(StorageKind.READER_IMAGE_CACHE))
        assertEquals(300, StorageUsage.measure(paths).bytesOf(StorageKind.THUMBNAILS))
        assertEquals(1000, StorageUsage.measure(paths).bytesOf(StorageKind.TEMP))
    }

    /** 不可清的类调用 clean 什么都不做，也不会把数字算成「已释放」。 */
    @Test
    fun inCleanableKindsAreNoOp() {
        listOf(StorageKind.DATABASE, StorageKind.SYNC_LOG, StorageKind.OTHER).forEach { kind ->
            val cleaned = StorageUsage.clean(kind, paths)
            assertEquals(0, cleaned.bytes)
        }
        assertEquals(3100, StorageUsage.measure(paths).bytesOf(StorageKind.DATABASE))
        assertEquals(400, StorageUsage.measure(paths).bytesOf(StorageKind.SYNC_LOG))
    }

    /** 下载目录在 SAF 上时统计不到：对应两项直接不出现，而不是显示成 0。 */
    @Test
    fun downloadOnSafIsAbsent() {
        val entries = StorageUsage.measure(paths.copy(download = null))
        assertNull(entries.firstOrNull { it.kind == StorageKind.DOWNLOAD_IMAGES })
        assertNull(entries.firstOrNull { it.kind == StorageKind.DOWNLOAD_ARCHIVES })
        assertTrue(entries.isNotEmpty())
    }

    /** 空目录 / 不存在的目录不能抛，也不能把负数额算进去。 */
    @Test
    fun missingDirectoriesAreZero() {
        val empty = StoragePaths(
            thumbCache = File(root, "nope/thumb"),
            download = File(root, "nope/download"),
            database = File(root, "nope/eh.db"),
            syncLog = File(root, "nope/sync"),
            readerImageCache = emptyList(),
            appLog = File(root, "nope/logs"),
            crashLog = File(root, "nope/crash"),
            cacheDir = File(root, "nope"),
            filesDir = File(root, "nope2"),
        )
        val entries = StorageUsage.measure(empty)
        assertTrue(entries.all { it.bytes >= 0 && it.files >= 0 })
        assertEquals(0, StorageUsage.total(entries))
    }
}
