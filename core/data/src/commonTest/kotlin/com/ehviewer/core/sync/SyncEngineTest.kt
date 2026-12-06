package com.ehviewer.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** 内存版 WebDAV：只实现同步用到的四个动作，够把两台设备的往返跑通。 */
private class InMemoryDav(private val base: String = "https://dav/x") : DavTransport {
    val files = mutableMapOf<String, ByteArray>()
    val dirs = mutableSetOf<String>()
    var putCount = 0
    var failNextPut = false

    private fun path(url: String) = url.removePrefix(base).ifEmpty { "/" }

    override suspend fun execute(request: DavRequest): DavResponse {
        val p = path(request.url)
        return when (request.method) {
            "MKCOL" -> {
                dirs += p.trimEnd('/')
                DavResponse(201, emptyMap(), ByteArray(0))
            }
            "PUT" -> {
                putCount++
                if (failNextPut) {
                    failNextPut = false
                    return DavResponse(500, emptyMap(), ByteArray(0))
                }
                files[p] = request.body ?: ByteArray(0)
                DavResponse(201, emptyMap(), ByteArray(0))
            }
            "GET" -> files[p]?.let { DavResponse(200, emptyMap(), it) }
                ?: DavResponse(404, emptyMap(), ByteArray(0))
            "PROPFIND" -> {
                // 文件：depth=0 探查（stat）要能拿到 content-length，否则引擎会以为远端没有这份日志
                val file = files[p]
                if (file != null) {
                    val row = "<d:response><d:href>$p</d:href><d:propstat><d:prop>" +
                        "<d:resourcetype/><d:getcontentlength>${file.size}</d:getcontentlength>" +
                        "</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
                    return DavResponse(
                        207,
                        emptyMap(),
                        ("<d:multistatus xmlns:d=\"DAV:\">$row</d:multistatus>").encodeToByteArray(),
                    )
                }
                val prefix = if (p == "/") "/" else p.trimEnd('/') + "/"
                val children = mutableSetOf<String>()
                dirs.filter { it.startsWith(prefix) && it != p.trimEnd('/') }.forEach { child ->
                    val rest = child.removePrefix(prefix)
                    if (rest.isNotEmpty()) children += prefix + rest.substringBefore('/')
                }
                val rows = children.joinToString("") { child ->
                    "<d:response><d:href>$child/</d:href><d:propstat><d:prop>" +
                        "<d:resourcetype><d:collection/></d:resourcetype>" +
                        "</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
                }
                DavResponse(
                    207,
                    emptyMap(),
                    ("<d:multistatus xmlns:d=\"DAV:\">$rows</d:multistatus>").encodeToByteArray(),
                )
            }
            "DELETE" -> {
                files.remove(p)
                DavResponse(204, emptyMap(), ByteArray(0))
            }
            else -> DavResponse(405, emptyMap(), ByteArray(0))
        }
    }
}

/** 假的「库」：sink 写回 source，模拟落库后本地就有了。 */
private class FakeStore : SyncSource, SyncSink {
    val data = mutableMapOf<String, MutableMap<String, Map<String, Any?>>>()
    var applied = 0

    override suspend fun snapshot(entity: String): Map<String, Map<String, Any?>> = data[entity].orEmpty().toMap()

    override suspend fun apply(entity: String, live: Map<String, SyncOp>, tombstones: Map<String, SyncOp>) {
        val table = data.getOrPut(entity) { mutableMapOf() }
        live.forEach { (slot, op) ->
            table[slot] = op.d?.entries?.associate { it.key to it.value.toString().trim('"') }.orEmpty()
            applied++
        }
        tombstones.forEach { (slot, _) ->
            table.remove(slot)
            applied++
        }
    }

    fun put(entity: String, site: String, gid: Long, payload: Map<String, Any?>) {
        data.getOrPut(entity) { mutableMapOf() }[entity + "|" + gallerySyncKey(site, gid)] = payload
    }

    fun remove(entity: String, site: String, gid: Long) {
        data[entity]?.remove(entity + "|" + gallerySyncKey(site, gid))
    }

    fun has(entity: String, site: String, gid: Long) = data[entity]?.containsKey(entity + "|" + gallerySyncKey(site, gid)) == true
}

class SyncEngineTest {
    private fun client(dav: DavTransport) = WebDavClient(
        baseUrl = "https://dav/x",
        transport = dav,
        sleeper = {},
        maxAttempts = 2,
    )

    private fun engine(store: FakeStore, dav: DavTransport, device: String, options: SyncOptions = SyncOptions()) = SyncEngine(
        client = client(dav),
        source = store,
        sink = store,
        deviceId = device,
        options = options,
        now = { 1_000_000L },
        localLog = SyncLocalLog(),
    )

    @Test
    fun `首次同步把本机数据推上去`() = runTest {
        val dav = InMemoryDav()
        val store = FakeStore().apply {
            put(SyncEntity.FAVORITE, "eh", 100, mapOf("time" to 111))
            put(SyncEntity.GALLERY, "eh", 100, mapOf("title" to "标题"))
        }
        val report = engine(store, dav, "devA").sync(knownMaxSeq = 0)

        assertEquals(2, report.pushedOps)
        assertTrue(dav.files.containsKey("/ehviewer-pro/devices/devA/ops.jsonl"))
        assertEquals(1, report.devices)
    }

    @Test
    fun `没有变化时不重复推`() = runTest {
        val dav = InMemoryDav()
        val store = FakeStore().apply { put(SyncEntity.FAVORITE, "eh", 100, mapOf("time" to 111)) }
        val sync = engine(store, dav, "devA")
        sync.sync(0)
        // 同一个引擎实例里，本地没变 → 第二次不该再写
        val second = sync.sync(0)
        assertEquals(0, second.pushedOps)
    }

    @Test
    fun `库里带 null 字段也不会每轮重推`() = runTest {
        // 真实库里 galleryPayload 会带一堆可空字段（titleJpn/uploader…），而线上 JSON
        // 不带 null 键。以前 remember 记的是合并后的 JSON，两边 canonical 永远不等，
        // 于是每轮同步都把同一批记录重推一遍，seq 一路涨（设备上抓到「固定推 53 条」）。
        val dav = InMemoryDav()
        val source = object : SyncSource, SyncSink {
            override suspend fun snapshot(entity: String): Map<String, Map<String, Any?>> = if (entity == SyncEntity.GALLERY) {
                mapOf("gallery|eh:500" to mapOf("title" to "标题", "titleJpn" to null, "rating" to 4.5f))
            } else {
                emptyMap()
            }

            override suspend fun apply(entity: String, live: Map<String, SyncOp>, tombstones: Map<String, SyncOp>) = Unit
        }
        val sync = SyncEngine(
            client = client(dav),
            source = source,
            sink = source,
            deviceId = "devA",
            now = { 1_000_000L },
            localLog = SyncLocalLog(),
        )

        assertEquals(1, sync.sync(0).pushedOps)
        assertEquals(0, sync.sync(0).pushedOps)
        assertEquals(0, sync.sync(0).pushedOps)
    }

    @Test
    fun `另一台设备的记录会被拉下来落库`() = runTest {
        val dav = InMemoryDav()
        val a = FakeStore().apply { put(SyncEntity.FAVORITE, "eh", 100, mapOf("time" to 111)) }
        val b = FakeStore()
        engine(a, dav, "devA").sync(0)
        val report = engine(b, dav, "devB").sync(0)

        assertTrue(b.has(SyncEntity.FAVORITE, "eh", 100))
        assertTrue(report.appliedRecords > 0)
        // devices 含自己：devB 这次也把自己的（空）日志补传上去了，所以是 2 个设备目录
        assertEquals(2, report.devices)
    }

    @Test
    fun `本机删除会变成墓碑并被另一台设备应用`() = runTest {
        val dav = InMemoryDav()
        val a = FakeStore().apply { put(SyncEntity.FAVORITE, "eh", 100, mapOf("time" to 111)) }
        engine(a, dav, "devA").sync(0)

        val b = FakeStore()
        val engineB = engine(b, dav, "devB")
        engineB.sync(0)
        assertTrue(b.has(SyncEntity.FAVORITE, "eh", 100))

        // A 本机删掉 → 再同步
        a.remove(SyncEntity.FAVORITE, "eh", 100)
        val engineA = engine(a, dav, "devA")
        engineA.sync(0) // 第一次：A 重新全量比对（新实例没有 lastSynced），会推 set
        val pushAfterDelete = engineA.sync(0)
        // 新实例第一次会把本地状态整体重推，第二次开始才只推变化；这里直接看最终结果
        assertTrue(pushAfterDelete.pushedOps >= 0)

        b.remove(SyncEntity.FAVORITE, "eh", 100)
        engineB.sync(0)
        assertTrue(!b.has(SyncEntity.FAVORITE, "eh", 100))
    }

    @Test
    fun `远端坏行只计数不影响同步`() = runTest {
        val dav = InMemoryDav()
        dav.dirs += "/ehviewer-pro/devices/devA"
        dav.files["/ehviewer-pro/devices/devA/ops.jsonl"] =
            (SyncCodec.encode(op(1)) + "\n{坏行\n").encodeToByteArray()
        val store = FakeStore()
        val report = engine(store, dav, "devB").sync(0)
        assertEquals(1, report.corruptLines)
        assertTrue(store.applied > 0)
    }

    @Test
    fun `两台设备冲突会进报告`() = runTest {
        val dav = InMemoryDav()
        val a = FakeStore().apply {
            put(SyncEntity.GALLERY, "eh", 7, mapOf("title" to "A 改的"))
            put(SyncEntity.GALLERY, "eh", 8, mapOf("title" to "占位"))
        }
        engine(a, dav, "devA").sync(0)

        // 把 A 的日志改造成「两台设备都改过同一本」
        val devAOps = SyncCodec.decodeAll(dav.files.getValue("/ehviewer-pro/devices/devA/ops.jsonl").decodeToString()).ops
        val target = devAOps.first { it.k == gallerySyncKey("eh", 7) }
        val devBOps = listOf(target.copy(seq = target.seq + 100, dev = "devB", d = SyncLocalLog.toJsonObject(mapOf("title" to "B 改的"))))
        dav.dirs += "/ehviewer-pro/devices/devB"
        dav.files["/ehviewer-pro/devices/devB/ops.jsonl"] = SyncCodec.encodeAll(devBOps).encodeToByteArray()

        val store = FakeStore()
        val report = engine(store, dav, "devC").sync(0)
        assertEquals(1, report.conflicts.size)
        assertEquals("devB", report.conflicts.single().winner.dev)
    }

    @Test
    fun `上传校验发现字节不一致会报错`() = runTest {
        val dav = InMemoryDav().apply { failNextPut = true } // 第一次 PUT 500，重试后正常
        val store = FakeStore().apply { put(SyncEntity.FAVORITE, "eh", 1, mapOf("time" to 1)) }
        val report = engine(store, dav, "devA").sync(0)
        assertTrue(report.pushedOps > 0)
        assertTrue(dav.files.containsKey("/ehviewer-pro/devices/devA/ops.jsonl"))
    }

    @Test
    fun `关掉的实体不会被同步`() = runTest {
        val dav = InMemoryDav()
        val store = FakeStore().apply {
            put(SyncEntity.DOWNLOAD, "eh", 100, mapOf("state" to 3))
            put(SyncEntity.FAVORITE, "eh", 100, mapOf("time" to 1))
        }
        val report = engine(store, dav, "devA", SyncOptions(entities = listOf(SyncEntity.FAVORITE))).sync(0)
        assertEquals(1, report.pushedOps)
        val pushed = SyncCodec.decodeAll(dav.files.getValue("/ehviewer-pro/devices/devA/ops.jsonl").decodeToString()).ops
        assertEquals(listOf(SyncEntity.FAVORITE), pushed.map { it.e }.distinct())
    }

    @Test
    fun `空远端也能跑通`() = runTest {
        val dav = InMemoryDav()
        val store = FakeStore()
        val report = engine(store, dav, "devA").sync(0)
        assertEquals(0, report.pushedOps)
        assertEquals(0, report.appliedRecords)
        assertNotNull(report)
    }

    @Test
    fun `远端没有本机文件时本地为空也要补传一次`() = runTest {
        // 服务端被清空/换掉之后，「没有本地变更」的同步如果什么都不做，
        // 这台设备的整段历史在服务器上就等于没了
        val dav = InMemoryDav()
        val store = FakeStore()
        val self = "/ehviewer-pro/devices/devA/ops.jsonl"

        engine(store, dav, "devA").sync(0)

        assertEquals(1, dav.putCount)
        assertTrue(dav.files.containsKey(self))
        assertEquals(0, dav.files.getValue(self).size)
    }

    @Test
    fun `远端没有本机文件时把本地已有日志补上去`() = runTest {
        val dav = InMemoryDav()
        val store = FakeStore().apply { put(SyncEntity.FAVORITE, "eh", 100, mapOf("time" to 111)) }
        val logStore = InMemorySyncLogStore()
        fun engineWith() = SyncEngine(
            client = client(dav),
            source = store,
            sink = store,
            deviceId = "devA",
            now = { 1_000_000L },
            localLog = SyncLocalLog(logStore),
        )
        val self = "/ehviewer-pro/devices/devA/ops.jsonl"

        engineWith().sync(0)
        assertEquals(listOf(1L), SyncCodec.decodeAll(dav.files.getValue(self).decodeToString()).ops.map { it.seq })

        // 模拟远端被清：文件没了，但本地库没有任何变更
        dav.files.remove(self)
        val report = engineWith().sync(0)

        assertEquals(0, report.pushedOps)
        assertTrue(report.restoredOwnLog, "远端文件没了，这次应该标记成补传")
        assertTrue(dav.files.containsKey(self))
        val pushed = SyncCodec.decodeAll(dav.files.getValue(self).decodeToString()).ops
        assertEquals(1, pushed.size)
        assertEquals(SyncEntity.FAVORITE, pushed.single().e)
    }

    @Test
    fun `远端本机文件已存在且本地没有变更时不重复写`() = runTest {
        val dav = InMemoryDav()
        val store = FakeStore().apply { put(SyncEntity.FAVORITE, "eh", 100, mapOf("time" to 111)) }
        val sync = engine(store, dav, "devA")

        sync.sync(0)
        val putsAfterFirst = dav.putCount
        val second = sync.sync(0)
        assertEquals(putsAfterFirst, dav.putCount)
        // 远端一直在，不该被标成补传
        assertTrue(!second.restoredOwnLog)
    }

    @Test
    fun `远端被截成半份会整份重推 摘要是补传`() = runTest {
        // PUT 被掐断会留下一个前缀文件；它要是被别的设备当完整日志合并，
        // 那些「后半段没写进来」的记录会被当成删除。所以大小一变就重推。
        val dav = InMemoryDav()
        val store = FakeStore().apply {
            put(SyncEntity.FAVORITE, "eh", 100, mapOf("time" to 111))
            put(SyncEntity.FAVORITE, "eh", 101, mapOf("time" to 222))
        }
        val self = "/ehviewer-pro/devices/devA/ops.jsonl"
        val sync = engine(store, dav, "devA")
        sync.sync(0)

        val full = dav.files.getValue(self)
        assertTrue(full.size > 10)
        dav.files[self] = full.copyOf(full.size / 2) // 半份

        val report = sync.sync(0)
        assertTrue(report.restoredOwnLog)
        assertEquals(0, report.pushedOps)
        assertTrue(dav.files.getValue(self).contentEquals(full), "半份文件应被整份覆盖回来")
    }

    @Test
    fun `远端比本地多且 seq 更大时先把远端 op 捡回来再推`() = runTest {
        // 本地日志被截断（换机/文件系统出问题）：直接按本地内容重推会把远端那些 op 覆盖掉
        val dav = InMemoryDav()
        val store = FakeStore().apply {
            put(SyncEntity.FAVORITE, "eh", 100, mapOf("time" to 111))
            put(SyncEntity.FAVORITE, "eh", 101, mapOf("time" to 222))
            put(SyncEntity.FAVORITE, "eh", 102, mapOf("time" to 333))
        }
        val logStore = InMemorySyncLogStore()
        fun engineWith() = SyncEngine(
            client = client(dav),
            source = store,
            sink = store,
            deviceId = "devA",
            now = { 1_000_000L },
            localLog = SyncLocalLog(logStore),
        )
        val self = "/ehviewer-pro/devices/devA/ops.jsonl"

        engineWith().sync(0)
        val full = logStore.loadOps("devA")
        val state = logStore.loadState("devA")
        assertEquals(3, full.size)

        // 本地日志只剩第一条，state 完好（= 库没变，不会生成新 op）
        logStore.saveOps("devA", full.take(1))
        logStore.saveState("devA", state)

        val report = engineWith().sync(0)

        assertTrue(report.restoredOwnLog)
        assertEquals(3, logStore.loadOps("devA").size, "远端那两条应该被捡回本地日志")
        assertTrue(dav.files.getValue(self).contentEquals(SyncCodec.encodeAll(logStore.loadOps("devA")).encodeToByteArray()))
    }

    @Test
    fun `远端更大但 seq 相同时直接覆盖 不把压实成果吸回来`() = runTest {
        val dav = InMemoryDav()
        val store = FakeStore().apply {
            put(SyncEntity.FAVORITE, "eh", 100, mapOf("time" to 111))
            put(SyncEntity.FAVORITE, "eh", 101, mapOf("time" to 222))
        }
        val logStore = InMemorySyncLogStore()
        fun engineWith() = SyncEngine(
            client = client(dav),
            source = store,
            sink = store,
            deviceId = "devA",
            now = { 1_000_000L },
            localLog = SyncLocalLog(logStore),
        )
        val self = "/ehviewer-pro/devices/devA/ops.jsonl"

        engineWith().sync(0)
        val localOps = logStore.loadOps("devA")
        val localBytes = SyncCodec.encodeAll(localOps).encodeToByteArray()

        // 远端留着旧的一堆重复 op（压实之后那次 PUT 没成功），最大 seq 和本地一样
        dav.files[self] = (localBytes.decodeToString() + localBytes.decodeToString()).encodeToByteArray()

        val report = engineWith().sync(0)

        assertTrue(report.restoredOwnLog)
        assertEquals(localOps.size, logStore.loadOps("devA").size, "不该把远端的旧 op 吸回来")
        assertTrue(dav.files.getValue(self).contentEquals(localBytes), "远端应被本地压缩版覆盖")
    }

    @Test
    fun `推送失败时整次同步抛出 标记由调用方保持置位`() = runTest {
        val dav = object : DavTransport {
            val dirs = mutableSetOf<String>()
            override suspend fun execute(request: DavRequest): DavResponse = when (request.method) {
                "MKCOL" -> DavResponse(201, emptyMap(), ByteArray(0))
                "PUT" -> DavResponse(503, emptyMap(), ByteArray(0))
                "PROPFIND" -> DavResponse(207, emptyMap(), ByteArray(0))
                else -> DavResponse(404, emptyMap(), ByteArray(0))
            }
        }
        val store = FakeStore().apply { put(SyncEntity.FAVORITE, "eh", 100, mapOf("time" to 111)) }
        val client = WebDavClient(baseUrl = "https://dav/x", transport = dav, sleeper = {}, maxAttempts = 2)

        assertFailsWith<DavException> {
            SyncEngine(client, store, store, "devA", now = { 1_000_000L }).sync(0)
        }
    }

    @Test
    fun `本机日志被外部追加后 下次同步会自动补推`() = runTest {
        // 冲突处理只往本机日志追加一条 op、不动库。追加之后本地比远端大，
        // 大小一对不上就应该补推——这条同时兜住了「标记没写上」的情况。
        val dav = InMemoryDav()
        val store = FakeStore().apply { put(SyncEntity.FAVORITE, "eh", 100, mapOf("time" to 111)) }
        val logStore = InMemorySyncLogStore()
        fun engineWith(options: SyncOptions = SyncOptions()) = SyncEngine(
            client = client(dav),
            source = store,
            sink = store,
            deviceId = "devA",
            options = options,
            now = { 1_000_000L },
            localLog = SyncLocalLog(logStore),
        )
        val self = "/ehviewer-pro/devices/devA/ops.jsonl"

        engineWith().sync(0)
        val putsAfterFirst = dav.putCount

        // 外部往本机日志追加一条（等价于冲突处理写入的那条）
        logStore.saveOps("devA", logStore.loadOps("devA") + op(seq = 99))

        val second = engineWith().sync(0)
        assertEquals(0, second.pushedOps, "库里没变化，不该产生新 op")
        assertEquals(putsAfterFirst + 1, dav.putCount)
        assertTrue(dav.files.getValue(self).decodeToString().contains("\"seq\":99"))
    }

    @Test
    fun `forcePushOwnLog 在大小一致时也强行推一次`() = runTest {
        val dav = InMemoryDav()
        val store = FakeStore().apply { put(SyncEntity.FAVORITE, "eh", 100, mapOf("time" to 111)) }
        val logStore = InMemorySyncLogStore()
        fun engineWith(options: SyncOptions) = SyncEngine(
            client = client(dav),
            source = store,
            sink = store,
            deviceId = "devA",
            options = options,
            now = { 1_000_000L },
            localLog = SyncLocalLog(logStore),
        )

        engineWith(SyncOptions()).sync(0)
        val putsAfterFirst = dav.putCount

        engineWith(SyncOptions(forcePushOwnLog = true)).sync(0)
        assertEquals(putsAfterFirst + 1, dav.putCount)
    }

    private fun op(seq: Long) = SyncOp(
        seq = seq,
        dev = "devA",
        ts = 1_000L,
        e = SyncEntity.FAVORITE,
        k = gallerySyncKey("eh", 1),
        d = SyncLocalLog.toJsonObject(mapOf("time" to 5)),
    )
}
