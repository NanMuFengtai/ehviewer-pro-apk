package com.hippo.ehviewer.sync

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ehviewer.core.sync.SyncConflict
import com.ehviewer.core.sync.SyncDeviceList
import com.ehviewer.core.sync.SyncOpOrder
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import kotlinx.coroutines.runBlocking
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
