package com.hippo.ehviewer.sync

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ehviewer.core.sync.SyncConflict
import com.ehviewer.core.sync.SyncDeviceList
import com.ehviewer.core.sync.SyncOp
import com.ehviewer.core.sync.SyncOpOrder
import com.ehviewer.core.sync.SyncOpType
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 多设备同步的一致性验证工具（instrumentation）。
 *
 * 为什么要它：并发同步得「两台设备几乎同时推」，靠设置页点按钮既慢又点不准，
 * 一台设备一次七八下，两次同步之间的人为间隔还会把「并发」变成「串行」。
 * 这里把「跑一次同步」「读某本当前值」「读本机日志里这个 slot 的赢家」都变成一条命令：
 *
 * ```
 * adb shell am instrument -w -e class com.hippo.ehviewer.sync.SyncHarnessTest#syncOnce \
 *   moe.tarsin.ehviewer.pro.debug.test/androidx.test.runner.AndroidJUnitRunner
 * ```
 *
 * 只在 debug androidTest 里，不进包。
 */
@RunWith(AndroidJUnit4::class)
class SyncHarnessTest {
    private val tag = "SYNC-HARNESS"

    private fun deviceId(): String = Settings.webDavDeviceId.value ?: "unset"

    /**
     * 配同步参数：`-e url http://10.0.2.2:18096 -e dev <uuid>`。
     *
     * 走 DataStore 的正常 API 写，不走「直接覆盖 preferences_pb」——那条路会被
     * corruptionHandler 判成坏文件重置成空设置（我试过，整份设置没了）。
     */
    @Test
    fun configure() = runBlocking<Unit> {
        val url = argValue("url") ?: "http://10.0.2.2:18096"
        val dev = argValue("dev") ?: deviceId().takeIf { it != "unset" } ?: java.util.UUID.randomUUID().toString()
        Settings.withMutableSnapshot {
            it[Settings.webDavUrl] = url
            it[Settings.webDavDeviceId] = dev
        }
        // Snapshot 写入是异步落盘的，给一次读回确认
        kotlinx.coroutines.delay(300)
        Log.i(tag, "CONFIG url=${Settings.webDavUrl.value} device=${Settings.webDavDeviceId.value} maxSeq=${Settings.webDavMaxSeq.value}")
    }

    /** 跑一次完整同步，把结果和冲突逐条打到 logcat。 */
    @Test
    fun syncOnce() = runBlocking<Unit> {
        val dev = deviceId()
        Log.i(tag, "BEGIN device=$dev url=${Settings.webDavUrl.value}")
        val report = SyncRunner.run()
        Log.i(
            tag,
            buildString {
                append("END device=").append(dev)
                append(" pushed=").append(report.pushedOps)
                append(" pulled=").append(report.pulledOps)
                append(" applied=").append(report.appliedRecords)
                append(" tombstones=").append(report.tombstones)
                append(" devices=").append(report.devices)
                append(" maxSeq=").append(report.maxSeq)
                append(" restored=").append(report.restoredOwnLog)
                append(" conflicts=").append(report.conflicts.size)
            },
        )
        report.conflicts.forEach { c ->
            Log.i(
                tag,
                "CONFLICT slot=${c.entity}|${c.key} winner=${c.winner.dev}@${c.winner.seq} loser=${c.loser.dev}@${c.loser.seq}",
            )
        }
    }

    /**
     * 读某本在库里的当前值——「同步落库之后我这台最终读到的是什么」。
     *
     * `-e gid 900001 -e site eh` 指定，默认 eh:900001。
     */
    @Test
    fun dumpGallery() = runBlocking<Unit> {
        val site = argValue("site") ?: "eh"
        val gid = argValue("gid")?.toLongOrNull() ?: 900001L
        Log.i(tag, "GALLERY site=$site gid=$gid value=${EhDB.testReadGallery(site, gid) ?: "NOT_FOUND"}")
    }

    /**
     * 改一本的标题：造「两台设备各写同一个 slot、内容不同」的并发场景。
     *
     * `-e gid 900001 -e title "A 那边改的"`
     */
    @Test
    fun setTitle() = runBlocking<Unit> {
        val site = argValue("site") ?: "eh"
        val gid = argValue("gid")?.toLongOrNull() ?: 900001L
        val title = argValue("title") ?: error("需要 -e title")
        val rows = EhDB.testSetGalleryTitle(site, gid, title)
        Log.i(tag, "SET-TITLE site=$site gid=$gid title=$title rows=$rows")
    }

    /**
     * 读本机同步日志里某个 slot 的末尾几条 —— 「这台设备自己写下的赢家」。
     *
     * 本机日志只含自己写过的 op，不是全局合并结果；要看全局得配合 sumSync 的 CONFLICT 行。
     */
    @Test
    fun dumpSlot() = runBlocking<Unit> {
        val slot = argValue("slot") ?: "gallery|eh:900001"
        val ops = FileSyncLogStore().loadOps(deviceId())
            .filter { it.slot == slot }
            .sortedWith(SyncOpOrder)
        Log.i(tag, "SLOT $slot ops=${ops.size}")
        ops.takeLast(5).forEach { op ->
            Log.i(tag, "SLOT-OP seq=${op.seq} dev=${op.dev} op=${op.op} d=${op.d}")
        }
        val last = ops.lastOrNull()
        if (last != null) {
            Log.i(tag, "SLOT-LAST dev=${last.dev}@${last.seq} op=${last.op} title=${last.d?.get("title")}")
        }
    }

    /**
     * 灌 N 本确定存在的书（各带一条本地收藏）—— 给 S01 一个**不依赖设备原有数据**的前置。
     *
     * `-e count 5 -e site eh -e gidBase 990001`
     *
     * 之前 e2e 在 CI 上红在 S01「首同步有推送 不成立（[ 0 -gt 0 ]）」：CI 的模拟器是
     * 全新空库，没有任何东西可推；本地能过只因为那台设备碰巧有 113 条数据。
     */
    @Test
    fun seedGalleries() = runBlocking<Unit> {
        val count = argValue("count")?.toIntOrNull() ?: 5
        val site = argValue("site") ?: "eh"
        val gidBase = argValue("gidBase")?.toLongOrNull() ?: 990001L
        val written = EhDB.testSeedGalleries(count, site, gidBase)
        val probe = EhDB.testReadGallery(site, gidBase)
        Log.i(tag, "SEED count=$count site=$site gidBase=$gidBase written=$written probe=($probe)")
    }

    /**
     * 自动同步的调度状态：设模式、按当前设置重排、把 WorkManager 里的任务读回来。
     *
     * `-e mode 0|1|2|3`（0 关闭 / 1 每天 / 2 每 12 小时 / 3 每次启动）。
     * 不带 mode 就只读，不改设置。
     */
    @Test
    fun autoSyncStatus() = runBlocking<Unit> {
        val modeArg = argValue("mode")?.toIntOrNull()
        if (modeArg != null) {
            Settings.webDavAutoSync.value = modeArg
            AutoSyncScheduler.apply(
                InstrumentationRegistry.getInstrumentation().targetContext,
                AutoSyncMode.fromPref(modeArg),
                Settings.webDavAutoSyncWifiOnly.value,
            )
            // DataStore 写入是异步的，给它落盘的时间再读回来
            kotlinx.coroutines.delay(300)
        }
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val wm = androidx.work.WorkManager.getInstance(ctx)
        val periodic = wm.getWorkInfosForUniqueWork(AutoSyncScheduler.PERIODIC_WORK_NAME).get()
        val oneShot = wm.getWorkInfosForUniqueWork(SyncWorker.WORK_NAME).get()
        Log.i(
            tag,
            "AUTOSYNC mode=${AutoSyncMode.fromPref(Settings.webDavAutoSync.value)}" +
                " wifiOnly=${Settings.webDavAutoSyncWifiOnly.value}" +
                " periodic=[${periodic.joinToString { "${it.state}#${it.id}" }}]" +
                " oneShot=[${oneShot.joinToString { "${it.state}#${it.id}" }}]" +
                " lastAuto=${Settings.webDavLastAutoSyncAt.value}" +
                " streak=${Settings.webDavAutoSyncFailStreak.value}" +
                " lastSync=${Settings.webDavLastSyncAt.value}" +
                " lastResult=${Settings.webDavLastResult.value}",
        )
    }

    /** 手动跑一次「每次启动」那条路（等价于冷启动时 Application 调的那一下）。 */
    @Test
    fun autoSyncOnStart() = runBlocking<Unit> {
        AutoSyncScheduler.onAppStart(InstrumentationRegistry.getInstrumentation().targetContext)
        kotlinx.coroutines.delay(500)
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val oneShot = androidx.work.WorkManager.getInstance(ctx).getWorkInfosForUniqueWork(SyncWorker.WORK_NAME).get()
        Log.i(
            tag,
            "AUTOSYNC-ONSTART mode=${AutoSyncMode.fromPref(Settings.webDavAutoSync.value)}" +
                " oneShot=[${oneShot.joinToString { "${it.state}#${it.id}" }}]" +
                " lastAuto=${Settings.webDavLastAutoSyncAt.value}",
        )
    }

    /**
     * 量一次完整同步：请求数、上传字节、下载字节、各步耗时。
     *
     * 为什么要这么做：`ops.jsonl` 长到 1.1 MB 之后，「同步一轮到底花多少」只能靠猜。
     * 这里用一层录制 transport 把每个请求的 method / path / 请求体大小 / 响应体大小 / 耗时
     * 全打出来，再给一行汇总——优化前后跑同一个夹具，三列数字直接对比。
     *
     * `-e label before|after` 只是给日志打个标记，方便从 logcat 里挑出来。
     *
     * ```
     * adb shell am instrument -w -e class com.hippo.ehviewer.sync.SyncHarnessTest#syncStats \
     *   -e label before $R
     * ```
     */
    @Test
    fun syncStats() = runBlocking<Unit> {
        val label = argValue("label") ?: "run"
        val dev = SyncClientFactory.deviceIdOf()
        val store = FileSyncLogStore()
        val ops = store.loadOps(dev)
        val logBytes = com.ehviewer.core.sync.SyncCodec.encodeAll(ops).encodeToByteArray().size
        val baseUrl = Settings.webDavUrl.value.orEmpty().trimEnd('/')
        val inner = OkHttpDavTransport()
        var n = 0
        var up = 0L
        var down = 0L
        var elapsed = 0L
        val recording = object : com.ehviewer.core.sync.DavTransport {
            override suspend fun execute(request: com.ehviewer.core.sync.DavRequest): com.ehviewer.core.sync.DavResponse {
                val t0 = System.currentTimeMillis()
                val response = inner.execute(request)
                val dt = System.currentTimeMillis() - t0
                n += 1
                val reqBytes = request.body?.size ?: 0
                up += reqBytes
                down += response.body.size
                elapsed += dt
                val path = if (baseUrl.isNotEmpty() && request.url.startsWith(baseUrl)) {
                    request.url.removePrefix(baseUrl)
                } else {
                    request.url
                }
                Log.i(
                    tag,
                    "REQ #$n ${request.method} $path req=${reqBytes}B resp=${response.body.size}B" +
                        " ${dt}ms -> ${response.status}",
                )
                return response
            }
        }
        val report = runCatching { SyncRunner.run(recording) }.getOrElse { failure ->
            Log.i(tag, "SYNC-STATS label=$label FAILED ${failure.javaClass.simpleName}: ${failure.message}")
            throw failure
        }
        Log.i(
            tag,
            "SYNC-STATS label=$label ops=${ops.size} logBytes=$logBytes requests=$n" +
                " upload=$up download=$down totalMs=$elapsed" +
                " pushed=${report.pushedOps} pulled=${report.pulledOps} devices=${report.devices}",
        )
    }

    /** 本机日志整体规模（条数、最大 seq）—— 并发测试前后对得上。 */
    @Test
    fun dumpLog() = runBlocking<Unit> {
        val ops = FileSyncLogStore().loadOps(deviceId())
        Log.i(
            tag,
            "LOG device=${deviceId()} ops=${ops.size} maxSeq=${ops.maxOfOrNull { it.seq } ?: 0L} " +
                "maxDev=${ops.maxByOrNull { it.seq }?.dev}",
        )
    }

    /**
     * 往本机日志里注入 N 条 op，把条数顶到压实阈值以上。
     *
     * 压实触发条件是 2000 条 / 4 MB，真机上要攒很久。这里按 [SyncOp] 的形状直接写进
     * 同一份文件——和正常同步写的是同一个格式，所以后面跑 syncOnce 走的是真实压实路径，
     * 不是在测一个替身。
     *
     * `-e count 2500 -e slots 30`
     */
    @Test
    fun injectOps() = runBlocking<Unit> {
        val count = argValue("count")?.toIntOrNull() ?: 2500
        val slots = argValue("slots")?.toIntOrNull() ?: 30
        val deviceId = deviceId()
        val store = FileSyncLogStore()
        val existing = store.loadOps(deviceId)
        var seq = existing.maxOfOrNull { it.seq } ?: 0L
        val now = System.currentTimeMillis()
        val added = buildList {
            repeat(count) { i ->
                seq += 1
                add(
                    SyncOp(
                        seq = seq,
                        dev = deviceId,
                        ts = now,
                        e = "gallery",
                        k = "eh:${100000 + i % slots}",
                        op = SyncOpType.SET,
                        d = buildJsonObject { put("title", "注入$i") },
                    ),
                )
            }
        }
        store.saveOps(deviceId, existing + added)
        Log.i(tag, "INJECT added=$count total=${existing.size + added.size} maxSeq=$seq slots=$slots")
    }

    /** 把压实冷却清零，让下一次同步真的会压（否则 7 天内直接跳过）。 */
    @Test
    fun resetCompactClock() = runBlocking<Unit> {
        Settings.withMutableSnapshot { it[Settings.webDavLastCompactAt] = 0L }
        Log.i(tag, "COMPACT-CLOCK reset")
    }

    /** 设置页此刻会给用户看的冲突列表（slot + winner）。两台比对这一行。 */
    @Test
    fun listConflicts() {
        val raw = Settings.webDavConflicts.value
        val list = if (raw.isNullOrBlank()) emptyList() else json.decodeFromString<List<SyncConflict>>(raw)
        Log.i(tag, "CONFLICTS device=${deviceId()} count=${list.size}")
        list.forEach { c ->
            Log.i(tag, "PENDING slot=${c.entity}|${c.key} winner=${c.winner.dev}@${c.winner.seq} loser=${c.loser.dev}@${c.loser.seq}")
        }
    }

    /**
     * 读远端设备清单，按设置页那套判据打印（与 [SyncDevices.load] 同一条路径）。
     *
     * `-e now 1796601600000` 可以指定「当前时间」，用来测超期判定。
     */
    @Test
    fun dumpDevices() = runBlocking<Unit> {
        val now = argValue("now")?.toLongOrNull() ?: System.currentTimeMillis()
        val self = deviceId()
        val devices = SyncDeviceList.sortForDisplay(SyncDevices.load(self, now), now)
        Log.i(tag, "DEVICES self=$self count=${devices.size}")
        devices.forEach { d ->
            val state = SyncDeviceList.stateOf(d, now)
            val seen = SyncDeviceList.lastSeenAt(d, now)
            Log.i(
                tag,
                "DEVICE id=${SyncDeviceList.shortId(d.deviceId)} bytes=${d.opBytes ?: -1} " +
                    "seen=${seen ?: -1} state=$state deletable=${SyncDeviceList.canDelete(d, now)} self=${d.isSelf}",
            )
        }
    }

    /** 删一台设备的日志，等价于设置页点确认。`-e id <完整 deviceId>` */
    @Test
    fun deleteDevice() = runBlocking<Unit> {
        val target = argValue("id") ?: error("需要 -e id <deviceId>")
        SyncDevices.remove(target, deviceId())
        Log.i(tag, "DELETED device=$target")
    }

    /**
     * 直连 WebDAV 做一次 PUT，把结果（成功/异常类型/文案）打出来。
     *
     * 兼容性验证用：重定向是否跟、方法是否保持、409/423/507 的文案对不对，
     * 都能靠这一条 + 服务端的状态看明白，不用等一整轮同步。
     *
     * `-e path <相对路径>`，默认 `ehviewer-pro/probe.txt`。
     */
    @Test
    fun davPut() = runBlocking<Unit> {
        val path = argValue("path") ?: "ehviewer-pro/probe.txt"
        val client = SyncClientFactory.create()
        val started = System.currentTimeMillis()
        val failure = runCatching { client.put(path, "dav-probe-${System.currentTimeMillis()}".encodeToByteArray()) }
            .exceptionOrNull()
        val elapsed = System.currentTimeMillis() - started
        if (failure == null) {
            Log.i(tag, "DAV-PUT ok path=$path elapsedMs=$elapsed")
        } else {
            val kind = (failure as? com.ehviewer.core.sync.DavException)?.kind?.name ?: failure::class.simpleName
            Log.i(tag, "DAV-PUT fail path=$path kind=$kind elapsedMs=$elapsed msg=${failure.message}")
        }
    }

    /** 读一个远端文件，验证重定向之后的读取路径。`-e path` */
    @Test
    fun davGet() = runBlocking<Unit> {
        val path = argValue("path") ?: "ehviewer-pro/probe.txt"
        val client = SyncClientFactory.create()
        val result = runCatching { client.get(path).decodeToString() }
        result.onSuccess { Log.i(tag, "DAV-GET ok path=$path bytes=${it.length} body=${it.take(40)}") }
            .onFailure {
                val kind = (it as? com.ehviewer.core.sync.DavException)?.kind?.name ?: it::class.simpleName
                Log.i(tag, "DAV-GET fail path=$path kind=$kind msg=${it.message}")
            }
    }

    /**
     * 逐次打印「传输层收到什么、回了什么」的 PUT 探针。
     *
     * 普通 `davPut` 只能看到最终结果；重定向没跟上的时候，到底是 Location 没读到、
     * 还是 resolve 算错了、还是重试把请求退回了原地址，只有把每次请求和响应打出来才分得清。
     *
     * `-e path <相对路径>`
     */
    @Test
    fun davTracePut() = runBlocking<Unit> {
        val path = argValue("path") ?: "trace.txt"
        val inner = OkHttpDavTransport()
        var index = 0
        val recording = object : com.ehviewer.core.sync.DavTransport {
            override suspend fun execute(request: com.ehviewer.core.sync.DavRequest): com.ehviewer.core.sync.DavResponse {
                val n = index++
                val started = System.currentTimeMillis()
                val response = inner.execute(request)
                Log.i(
                    tag,
                    "TRANSPORT #$n ${request.method} ${request.url} -> ${response.status} " +
                        "loc=${response.header("Location")} bytes=${response.body.size} " +
                        "elapsedMs=${System.currentTimeMillis() - started} " +
                        "body=${response.body.take(120).toByteArray().decodeToString().replace("\n", " ")}",
                )
                return response
            }
        }
        val client = com.ehviewer.core.sync.WebDavClient(
            baseUrl = Settings.webDavUrl.value.orEmpty(),
            transport = recording,
        )
        val failure = runCatching { client.put(path, "trace-body".encodeToByteArray()) }.exceptionOrNull()
        Log.i(tag, "TRACE-PUT path=$path requests=$index result=${failure?.message ?: "ok"}")

        // 对照组：完全绕开 Ktor，用 HttpURLConnection 发同样的 PUT。
        // 如果它也能到服务端，说明问题在 Ktor 那一层；如果它也 501，说明是网络/服务端。
        val base = Settings.webDavUrl.value.orEmpty().trimEnd('/')
        val rawUrl = base + "/" + (argValue("rawpath") ?: path).trimStart('/')
        runCatching {
            val conn = java.net.URL(rawUrl).openConnection() as java.net.HttpURLConnection
            conn.requestMethod = "PUT"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/octet-stream")
            conn.connectTimeout = 10_000
            conn.readTimeout = 30_000
            conn.outputStream.use { it.write("raw-body".encodeToByteArray()) }
            Log.i(tag, "RAW-PUT url=$rawUrl status=${conn.responseCode} method=${conn.requestMethod}")
            conn.disconnect()
        }.onFailure { Log.i(tag, "RAW-PUT url=$rawUrl failed=${it::class.simpleName}: ${it.message}") }
    }

    /**
     * 处理一条冲突，等价于设置页点「保留本地/保留远端」。
     *
     * `-e keep local|remote -e slot "gallery|eh:900001"`，不给 slot 就取第一条。
     */
    @Test
    fun resolveConflict() = runBlocking<Unit> {
        val raw = Settings.webDavConflicts.value ?: error("当前没有待处理冲突")
        val list = json.decodeFromString<List<SyncConflict>>(raw)
        val want = argValue("slot")
        val conflict = want?.let { s -> list.firstOrNull { "${it.entity}|${it.key}" == s } } ?: list.first()
        val keepLocal = argValue("keep") == "local"
        val seq = SyncConflictAction.apply(conflict, keepLocal)
        Log.i(
            tag,
            "RESOLVED slot=${conflict.entity}|${conflict.key} keep=${if (keepLocal) "local" else "remote"} " +
                "seq=$seq winnerWas=${conflict.winner.dev}@${conflict.winner.seq}",
        )
    }

    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    private fun argValue(key: String): String? = InstrumentationRegistry.getArguments().getString(key)
}
