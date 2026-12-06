package com.hippo.ehviewer.sync

import java.io.File

/**
 * 同步目录里的临时/备份文件清理。
 *
 * 压实会留 `ops.jsonl.bak`（设置页的「还原上一次压缩」要用），PUT 中断会留 `.tmp`。
 * 这些文件不参与合并，但会在手机上越堆越多，超过 [ORPHAN_TTL_MS] 就删掉。
 *
 * 只认这两种后缀：别的一律不碰（`<deviceId>.ops.jsonl` / `.state.json` 是活的）。
 */
object SyncLogFiles {
    /** 孤儿文件保留 7 天。 */
    const val ORPHAN_TTL_MS: Long = 7L * 24 * 3600 * 1000

    private val ORPHAN_SUFFIXES = listOf(".tmp", ".bak")

    /**
     * @return 删掉了几个
     */
    fun cleanupOrphans(
        directory: File,
        now: Long = System.currentTimeMillis(),
        ttlMs: Long = ORPHAN_TTL_MS,
    ): Int {
        if (!directory.isDirectory) return 0
        val files = directory.listFiles() ?: return 0
        var removed = 0
        files.forEach { file ->
            if (!file.isFile) return@forEach
            if (ORPHAN_SUFFIXES.none { file.name.endsWith(it) }) return@forEach
            if (now - file.lastModified() <= ttlMs) return@forEach
            if (file.delete()) removed++
        }
        return removed
    }
}
