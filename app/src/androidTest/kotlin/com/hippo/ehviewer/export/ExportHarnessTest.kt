package com.hippo.ehviewer.export

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ehviewer.core.database.model.ExportJobState
import com.ehviewer.core.export.ConflictPolicy
import com.ehviewer.core.export.ExportItem
import com.ehviewer.core.export.ExportItemState
import com.ehviewer.core.export.ExportReason
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.download.downloadDir
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import splitties.init.appCtx

/**
 * 批量导出的确定性入口。
 *
 * 多选 UI + SAF 目录选择器在模拟器上点一次要七八步，而且点歪了就是「目录没选中」，
 * 分不清是导出的问题还是手抖。这里把「建任务 → 跑 → 取消 → 续跑」都做成一条
 * `am instrument`，**前置只需要一次 SAF 授权**（用系统选择器选过一次目录之后，
 * 持久权限就在了，之后同一个 tree URI 可以直接用）。
 *
 * ```
 * adb shell am instrument -w \
 *   -e class com.hippo.ehviewer.export.ExportHarnessTest#exportBatch \
 *   -e items eh:900001,eh:900002 -e uri <tree-uri> \
 *   moe.tarsin.ehviewer.pro.debug.test/androidx.test.runner.AndroidJUnitRunner
 * ```
 */
@RunWith(AndroidJUnit4::class)
class ExportHarnessTest {
    private val tag = "EXPORT-HARNESS"

    private fun arg(key: String): String? = InstrumentationRegistry.getArguments().getString(key)

    /**
     * 导出目标。
     *
     * 没传 `-e uri` 时退化到 app 自己的外部目录 `getExternalFilesDir/export-test/`：
     * 之前默认是 Download 的 tree URI，那个必须先有人在 UI 里选过一次目录，否则
     * `SecurityException: requires that you obtain access using ACTION_OPEN_DOCUMENT`。
     * 取消再续、批量这些判据本来就不关心目标在哪，只要是个能写的目录。
     *
     * 验「目标目录被删」时必须显式传 `-e uri <tree-uri>`——那个语义只有 SAF 有。
     */
    private fun targetUri(): Uri = arg("uri")?.let(Uri::parse)
        ?: Uri.fromFile(File(appCtx.getExternalFilesDir(null), "export-test"))

    /** `-e items eh:900001,hitomi:4383994` → [ExportItem] */
    private suspend fun items(): List<ExportItem> {
        val spec = arg("items") ?: error("需要 -e items site:gid,...")
        return spec.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { token ->
                val parts = token.split(':')
                if (parts.size != 2) return@mapNotNull null
                val site = parts[0]
                val gid = parts[1].toLongOrNull() ?: return@mapNotNull null
                val info = DownloadManager.getDownloadInfo(site, gid) ?: return@mapNotNull null
                ExportItem(
                    site = site,
                    gid = gid,
                    title = info.galleryInfo.title.orEmpty(),
                    dirname = info.dirname,
                    pages = info.pages,
                )
            }
    }

    private fun line(result: ExportResult): String = "total=${result.total} done=${result.done} skipped=${result.skipped} failed=${result.failed} " +
        "cancelled=${result.cancelled} failures=${result.failures}"

    /**
     * 建任务并跑完。
     *
     * `-e items … -e policy 0|1|2`（0 跳过 / 1 覆盖 / 2 重命名，默认 2）
     */
    @Test
    fun exportBatch() = runBlocking<Unit> {
        withContext<Unit>(Dispatchers.IO) {
            val list = items()
            Log.i(tag, "ITEMS n=${list.size} ${list.map { "${it.site}:${it.gid}" }}")
            val policy = ConflictPolicy.fromValue(arg("policy")?.toIntOrNull() ?: 2)
            val jobId = ExportRunner.createJob(list, targetUri(), policy)
            val started = System.currentTimeMillis()
            val result = ExportRunner.run(appCtx, jobId)
            Log.i(tag, "BATCH job=$jobId ${line(result)} elapsedMs=${System.currentTimeMillis() - started}")
        }
    }

    /**
     * 导出到一半取消，然后把没完成的重新排队续跑。
     *
     * `-e items … -e cancelAfterMs 2000`
     */
    @Test
    fun exportCancelAndResume() = runBlocking<Unit> {
        withContext<Unit>(Dispatchers.IO) {
            val list = items()
            Log.i(tag, "ITEMS n=${list.size} ${list.map { "${it.site}:${it.gid}" }}")
            val policy = ConflictPolicy.fromValue(arg("policy")?.toIntOrNull() ?: 2)
            val jobId = ExportRunner.createJob(list, targetUri(), policy)
            val cancelAfter = arg("cancelAfterMs")?.toLongOrNull() ?: 2_000L
            val job = launch {
                runCatching { ExportRunner.run(appCtx, jobId) }
            }
            delay(cancelAfter)
            job.cancel()
            job.join()

            val afterCancel = EhDB.loadExportJob(jobId)
            Log.i(tag, "CANCEL job=$jobId state=${afterCancel?.state} snapshot=${states(afterCancel)}")

            if (afterCancel != null) {
                val retried = ExportRunner.prepareRetry(afterCancel)
                val result = ExportRunner.run(appCtx, retried.id)
                Log.i(tag, "RESUME job=$jobId ${line(result)}")
                val finished = EhDB.loadExportJob(jobId)
                Log.i(tag, "FINAL job=$jobId state=${finished?.state} snapshot=${states(finished)}")
            }
        }
    }

    /** 只建任务不跑，用来构造「取消后停在半路」的状态。`-e items …` */
    @Test
    fun createOnly() = runBlocking<Unit> {
        withContext<Unit>(Dispatchers.IO) {
            val list = items()
            val policy = ConflictPolicy.fromValue(arg("policy")?.toIntOrNull() ?: 2)
            val jobId = ExportRunner.createJob(list, targetUri(), policy)
            Log.i(tag, "CREATED job=$jobId n=${list.size}")
        }
    }

    /** 只看某个任务的状态快照。`-e job <id>` */
    @Test
    fun dumpJob() = runBlocking<Unit> {
        withContext<Unit>(Dispatchers.IO) {
            val id = arg("job")?.toLongOrNull() ?: error("需要 -e job <id>")
            val job = EhDB.loadExportJob(id)
            Log.i(tag, "JOB id=$id state=${job?.state} snapshot=${states(job)}")
        }
    }

    /** 设置导出的两个开关。`-e delete true|false -e policy 0|1|2` */
    @Test
    fun setExportOptions() = runBlocking<Unit> {
        val delete = arg("delete")?.toBooleanStrictOrNull()
        val policy = arg("policy")?.toIntOrNull()
        Settings.withMutableSnapshot { snapshot ->
            delete?.let { snapshot[Settings.exportDeleteSource] = it }
            policy?.let { snapshot[Settings.exportConflictPolicy] = it }
        }
        delay(300)
        Log.i(
            tag,
            "OPTS deleteSource=${Settings.exportDeleteSource.value} policy=${Settings.exportConflictPolicy.value}",
        )
    }

    /**
     * 查一条下载记录还在不在——「打包后删源图」之后阅读器要回落到「未下载」，
     * 前提就是这条记录和目录一起没了。`-e site htmanga -e gid 990003`
     */
    @Test
    fun downloadState() = runBlocking<Unit> {
        withContext<Unit>(Dispatchers.IO) {
            val site = arg("site") ?: error("需要 -e site")
            val gid = arg("gid")?.toLongOrNull() ?: error("需要 -e gid")
            val info = DownloadManager.getDownloadInfo(site, gid)
            Log.i(
                tag,
                "DL site=$site gid=$gid present=${info != null} " +
                    "dirname=${info?.dirname} state=${info?.state} pages=${info?.pages}",
            )
        }
    }

    /**
     * 探测目标目录到底「还在不在」。
     *
     * `SafDirectory.names()` 里 `resolver.query` 返回 null 时**不会抛**，于是「目录被删」
     * 看起来和「空目录」一样，后面才会在 `create` 上炸，被 `catch (Throwable)` 当成取消。
     * 这里把 query 的原始结果打出来：cursor 是不是 null、有几行、抛了什么。`-e uri <tree-uri>`
     */
    @Test
    fun probeTarget() = runBlocking<Unit> {
        withContext<Unit>(Dispatchers.IO) {
            val uri = targetUri()
            Log.i(tag, "PROBE tree=$uri")
            val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(uri) }
            Log.i(tag, "PROBE treeDocumentId=${treeDocId.getOrNull()} err=${treeDocId.exceptionOrNull()?.javaClass?.simpleName}")

            runCatching {
                val id = treeDocId.getOrThrow()
                val tree = DocumentsContract.buildTreeDocumentUri(uri.authority, id)
                val root = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                val cursor = appCtx.contentResolver.query(root, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
                Log.i(tag, "PROBE rootQuery cursorNull=${cursor == null} rows=${cursor?.use { it.count }}")
            }.onFailure { Log.i(tag, "PROBE rootQuery THREW ${it.javaClass.name}: ${it.message}") }

            runCatching {
                val id = treeDocId.getOrThrow()
                val tree = DocumentsContract.buildTreeDocumentUri(uri.authority, id)
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
                val cursor = appCtx.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                Log.i(tag, "PROBE childQuery cursorNull=${cursor == null} rows=${cursor?.use { it.count }}")
            }.onFailure { Log.i(tag, "PROBE childQuery THREW ${it.javaClass.name}: ${it.message}") }

            runCatching {
                val created = SafDirectory(appCtx, uri).create("probe-${System.currentTimeMillis()}.cbz", ExportTarget.MIME_CBZ)
                Log.i(tag, "PROBE create uri=$created")
            }.onFailure { Log.i(tag, "PROBE create THREW ${it.javaClass.name}: ${it.message}") }
        }
    }

    /**
     * 目标目录被删之后再导出：必须是「失败」，不是「取消」，而且源文件一点不动。
     *
     * 前置：先 `adb shell rm -rf /sdcard/Download/EhExport`。这里会先检查目录确实不在，
     * 还在就 throw——免得拿上一次的结果当结论。断言直接决定 instrument 的 OK/FAIL。
     */
    @Test
    fun exportToMissingDir() = runBlocking<Unit> {
        withContext<Unit>(Dispatchers.IO) {
            val list = items()
            check(targetUri().scheme != ContentResolver.SCHEME_FILE) {
                "这个用例验的是 SAF 目录被删后的行为；退化模式（file://）没有这个语义，请传 -e uri <tree-uri>"
            }
            val dir = openExportTarget(appCtx, targetUri())
            check(!dir.exists()) { "先删掉目标目录再跑：adb shell rm -rf /sdcard/Download/EhExport" }

            val jobId = ExportRunner.createJob(list, targetUri(), ConflictPolicy.RENAME)
            val result = ExportRunner.run(appCtx, jobId)
            Log.i(tag, "MISSING-DIR job=$jobId ${line(result)}")

            assertEquals("cancelled 必须是 false", false, result.cancelled)
            assertEquals("每条都要 FAILED", list.size, result.failed)
            assertEquals("不应该有成功的", 0, result.done)
            assertEquals("原因要指向「重选目录」", mapOf(ExportReason.TARGET_UNAVAILABLE to list.size), result.failures)
            assertEquals("任务应收尾", ExportJobState.FINISHED, EhDB.loadExportJob(jobId)?.state)

            // 源文件一点不动：记录还在、下载目录还在
            list.forEach { item ->
                val info = DownloadManager.getDownloadInfo(item.site, item.gid)
                assertNotNull("源记录 ${item.site}:${item.gid}", info)
                val source = info!!.downloadDir?.toFile()
                assertTrue("源目录 ${item.site}:${item.gid}", source != null && source.exists())
            }
            // 目标侧没有垃圾：目录没被重新建出来
            assertFalse("目标目录不该被重建", dir.exists())
        }
    }

    /** 把快照压成一行「gid:状态」便于比对。 */
    private fun states(job: com.ehviewer.core.database.model.ExportJobEntity?): String {
        if (job == null) return "null"
        val snapshot = runCatching {
            kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                .decodeFromString<com.ehviewer.core.export.ExportSnapshot>(job.itemsJson)
        }.getOrNull() ?: return "unparsable"
        return snapshot.items.joinToString(",") { record ->
            val mark = when (record.state) {
                ExportItemState.DONE -> "D"
                ExportItemState.FAILED -> "F"
                ExportItemState.SKIPPED -> "S"
                else -> "P"
            }
            "${record.item.site}:${record.item.gid}=$mark"
        }
    }
}
