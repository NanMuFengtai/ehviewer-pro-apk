package com.hippo.ehviewer.sync

import com.ehviewer.core.sync.DavException
import com.ehviewer.core.sync.SyncDeviceInfo
import com.ehviewer.core.sync.SyncDeviceList
import com.hippo.ehviewer.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 远端 `devices/` 下的设备清单。
 *
 * 只有两个动作：列出来、删掉一台。所有「能不能删」「怎么排」「怎么脱敏」的判断
 * 都在 core 的 [SyncDeviceList] 里，这里只负责把它接到 WebDAV 上。
 */
object SyncDevices {
    /**
     * 读远端设备列表。
     *
     * 每个设备目录额外做一次 `stat(ops.jsonl)` 拿大小和 `Last-Modified`——不下载文件内容：
     * 本机那份已经上兆，为了列个清单把所有人的日志都拉一遍不合适。
     *
     * 设备目录在但 `ops.jsonl` 不存在（PUT 之前中断）时，`opBytes = null`，年龄按目录自己的
     * `Last-Modified` 算，照样能判超期。
     */
    suspend fun load(
        selfId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): List<SyncDeviceInfo> = withContext(Dispatchers.IO) {
        val client = SyncClientFactory.create()
        val root = SyncClientFactory.rootOf()
        val devicesPath = "$root/devices"
        val dirs = runCatching { client.list(devicesPath, depth = 1) }
            .getOrElse { error ->
                // 还没同步过、远端没有 devices 目录：这不是错误，就是「一台都没有」
                if (error is DavException && error.kind == DavException.Kind.NOT_FOUND) return@withContext emptyList()
                throw error
            }
            .filter { it.isCollection }
            // PROPFIND depth=1 会把请求的集合自己也列进来，剔掉
            .filter { it.path.trimEnd('/') != "/$devicesPath".trimEnd('/') }
        dirs.map { dir ->
            val deviceId = dir.name
            val ops = runCatching { client.stat(SyncDeviceList.opsPath(root, deviceId)) }.getOrNull()
            SyncDeviceInfo(
                deviceId = deviceId,
                opBytes = ops?.contentLength,
                lastModified = ops?.lastModified ?: dir.lastModified,
                isSelf = deviceId == selfId,
            )
        }
    }

    /**
     * 删掉一台设备的日志。
     *
     * 先删 `ops.jsonl`（真正丢数据的只有它），再尽力删空目录——目录删不掉不算失败，
     * 清单是按 `ops.jsonl` 判的，空目录不会变成幽灵设备。
     *
     * 本机不在这里拦：UI 用 [SyncDeviceList.canDelete] 已经过滤了，但万一有别的调用方，
     * 底层再挡一次更安全。
     */
    suspend fun remove(
        deviceId: String,
        selfId: String,
    ) = withContext(Dispatchers.IO) {
        require(deviceId.isNotBlank()) { "设备 id 为空" }
        require(deviceId != selfId) { "不能删除本机设备" }
        val client = SyncClientFactory.create()
        val root = SyncClientFactory.rootOf()
        client.delete(SyncDeviceList.opsPath(root, deviceId))
        runCatching { client.delete(SyncDeviceList.dirPath(root, deviceId)) }
        Unit
    }
}
