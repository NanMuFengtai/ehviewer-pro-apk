package com.ehviewer.core.sync

/**
 * 本机数据的读取侧：把当前库里的状态变成一组 op。
 *
 * 抽成接口是为了引擎本身不依赖 Room——这样合并、推送、冲突统计都能在纯 JVM 测试里跑。
 */
interface SyncSource {
    /** 当前库里该同步的全部记录，key 是 [SyncOp.slot]，value 是载荷。 */
    suspend fun snapshot(entity: String): Map<String, Map<String, Any?>>
}

/** 应用侧：把合并结果写回库。 */
interface SyncSink {
    suspend fun apply(entity: String, live: Map<String, SyncOp>, tombstones: Map<String, SyncOp>)
}

data class SyncOptions(
    /** 要同步的实体；按拍板默认：收藏/画廊/进度/历史开，下载与设置关 */
    val entities: List<String> = listOf(
        SyncEntity.GALLERY,
        SyncEntity.FAVORITE,
        SyncEntity.PROGRESS,
        SyncEntity.HISTORY,
    ),
    /** 历史只留最近 N 条，避免越同步越大 */
    val historyLimit: Int = 500,
    /** 远端根目录 */
    val remoteRoot: String = "ehviewer-pro",
    /** 上传后读回校验（防服务端静默截断） */
    val verifyUpload: Boolean = true,
    /**
     * 没有本地变更也把本机日志整体推一次。
     *
     * 给「外部往本机日志追加过 op」的场景用（冲突处理时写的那条）。不推的话，那条 op
     * 只活在本地：下一次合并看不到它，赢家还是旧的那条，冲突会立刻重现。
     * WebDAV 没有 append，只能整份 PUT，所以代价和普通推送一样。
     */
    val forcePushOwnLog: Boolean = false,
)

data class SyncReport(
    val pushedOps: Int,
    val pulledOps: Int,
    val appliedRecords: Int,
    val tombstones: Int,
    val conflicts: List<SyncConflict>,
    val corruptLines: Int,
    val devices: Int,
    val maxSeq: Long,
    /** 这次同步顺手补传了本机日志（远端文件缺失或为空）——首装/服务端被清空时会出现 */
    val restoredOwnLog: Boolean = false,
) {
    val ok: Boolean get() = pushedOps >= 0
}

/**
 * 一次同步 = 推本机日志 + 拉所有设备日志 + 合并 + 落库。
 *
 * 远端布局（每个设备一个文件，只由自己写，避免 WebDAV 没有 CAS 导致的互相覆盖）：
 * ```
 * <remoteRoot>/devices/<deviceId>/ops.jsonl
 * ```
 * 一行一条 [SyncOp]。追加写，读的时候整份读回来（op 量级是千条，几十 KB 的事）。
 */
class SyncEngine(
    private val client: WebDavClient,
    private val source: SyncSource,
    private val sink: SyncSink,
    private val deviceId: String,
    private val options: SyncOptions = SyncOptions(),
    private val now: () -> Long = { 0 },
    private val localLog: SyncLocalLog = SyncLocalLog(),
) {
    /**
     * @param knownMaxSeq 本机目前见过最大的 seq（上一次同步的 [SyncReport.maxSeq]）
     */
    suspend fun sync(knownMaxSeq: Long): SyncReport {
        val root = options.remoteRoot.trim('/')
        client.ensureCollection("$root/devices")

        // 1. 本机变更 → 新 op
        val localOps = localLog.collectLocalChanges(source, options, deviceId, knownMaxSeq, now())
        val ownPath = "$root/devices/$deviceId/ops.jsonl"
        // 远端本机文件不存在或为空 → 无论本地有没有变更都补传一次。
        // 不补的话，服务端被清空/换掉之后，「没有本地变更」的同步就永远是「推 0、拉 0」，
        // 这台设备的整段同步历史在服务器上等于被抹掉了，新设备再也拿不到。
        // 本地日志为空也推一个空文件：表示「这台设备在，而且没有未同步的改动」。
        val remoteOwnMissing = runCatching { client.stat(ownPath) }
            .fold(onSuccess = { it == null || it.contentLength == 0L }, onFailure = { false })
        // 推必须在拉之前：冲突处理追加的那条 op 要先落到远端，这次合并才看得见它把赢家换掉
        if (localOps.isNotEmpty() || options.forcePushOwnLog || remoteOwnMissing) {
            client.ensureCollection("$root/devices/$deviceId")
            client.put(
                path = ownPath,
                bytes = SyncCodec.encodeAll(localLog.allOps(deviceId)).encodeToByteArray(),
                verify = options.verifyUpload,
            )
        }

        // 2. 拉所有设备的日志
        //    PROPFIND depth=1 会把请求的集合本身也列进来（Nextcloud/群晖都这样），
        //    要把它剔掉，否则 devices 计数会多 1、还会去读 devices/ops.jsonl 这种不存在的路径。
        val selfPath = "/$root/devices"
        val deviceDirs = client.list("$root/devices", depth = 1)
            .filter { it.isCollection && it.path.trimEnd('/') != selfPath.trimEnd('/') }
        val remoteOps = ArrayList<SyncOp>()
        var corrupt = 0
        deviceDirs.forEach { dir ->
            val path = "${dir.path}/ops.jsonl"
            val text = runCatching { client.get(path).decodeToString() }.getOrElse {
                if (it is DavException && it.kind == DavException.Kind.NOT_FOUND) return@forEach
                throw it
            }
            val decoded = SyncCodec.decodeAll(text)
            corrupt += decoded.corruptLines
            remoteOps += decoded.ops
        }

        // 3. 合并（本机日志也在里面，所以结果是全局一致的）
        val merged = SyncMerge.merge(remoteOps, now())
        options.entities.forEach { entity ->
            val live = merged.live.filterKeys { it.startsWith("$entity|") }.mapKeys { it.key }
            val tomb = merged.tombstones.filterKeys { it.startsWith("$entity|") }
            if (live.isNotEmpty() || tomb.isNotEmpty()) {
                sink.apply(entity, live, tomb)
            }
        }

        // 4. 记下这次落库之后库里的真实状态，下次只推真正变过的
        localLog.remember(deviceId, source, options)

        return SyncReport(
            pushedOps = localOps.size,
            pulledOps = remoteOps.size,
            appliedRecords = merged.live.size,
            tombstones = merged.tombstones.size,
            conflicts = merged.conflicts,
            corruptLines = corrupt,
            devices = deviceDirs.size,
            maxSeq = maxOf(merged.maxSeq, knownMaxSeq),
            restoredOwnLog = remoteOwnMissing && localOps.isEmpty(),
        )
    }
}
