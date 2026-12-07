package com.hippo.ehviewer.export

import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ehviewer.core.export.ConflictPolicy
import com.ehviewer.core.export.ExportItem
import com.ehviewer.core.export.ExportItemState
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.download.DownloadManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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

    /** 模拟器上 Download 目录的标准 tree URI；真实授权过一次就能直接建文档。 */
    private val defaultUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload"

    private fun arg(key: String): String? = InstrumentationRegistry.getArguments().getString(key)

    private fun targetUri(): Uri = Uri.parse(arg("uri") ?: defaultUri)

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
