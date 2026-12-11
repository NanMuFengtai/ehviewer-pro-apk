package com.hippo.ehviewer.ui.reader

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 阅读器的调试控制通道。
 *
 * 为什么要它：`input tap` 在这台模拟器上控不住时序——想在 3/3 停住，连点三次左缘，
 * 自动衔接 2 秒就跳下一话、跳完又回到 1，分不清「点了三下」还是「跳了两次」。
 * 这里把「翻到末屏」「等待 N 秒」「碰屏」「读当前话与屏号」直接接到 Compose 状态上，
 * 动作本身走和真实触摸完全相同的代码路径（[Handle.touch] 调的就是 pointerInput 里那个函数）。
 *
 * **为什么不用 `am instrument`**：instrumentation 一启动就会
 * `Force stopping ... due to start instr`、把 app 进程杀掉从头起，阅读器状态没了——
 * 那就正好测不到「在阅读器里等 3 秒」这类时序。所以改用常驻在 app 进程里的广播；
 * 实测日志见 `docs/READER-GESTURES.md`。
 */
object ReaderHarness {
    /** 广播 action：`adb shell am broadcast -a moe.tarsin.ehviewer.pro.READER_HARNESS -e steps "..."`。 */
    const val ACTION = "moe.tarsin.ehviewer.pro.READER_HARNESS"

    /** 阅读器注册进来的控制句柄；切话会重建阅读器，中间可能短暂为 null。 */
    @Volatile
    var handle: Handle? = null
        private set

    interface Handle {
        /** 一行快照，供日志和判据用。 */
        fun snapshot(): ReaderHarnessSnapshot

        /** 翻到第 screen 屏（0 基，双页时单位是屏）。 */
        fun turnToScreen(screen: Int)

        /** 翻到最后一屏。 */
        fun lastScreen()

        /** 切到第 index 话（0 基）。 */
        fun switchChapter(index: Int)

        /** 打开/收起顶栏（打开会让倒计时取消）。 */
        fun toggleAppBar()

        /** 等价于用户碰一下屏幕（取消倒计时 + 取消下一话预加载）。 */
        fun touch()

        /** 呼出统一快捷操作条（等价于长按页面）。 */
        fun openQuickBar()

        /** 收起统一快捷操作条（等价于点画面 / 按返回）。 */
        fun closeQuickBar()

        /** 按 id 点快捷条上的动作：`favorite` / `download` / `share` / `switch_source` / `detail`。 */
        fun clickQuickAction(id: String): Boolean
    }

    internal fun attach(value: Handle) {
        handle = value
    }

    internal fun detach(value: Handle) {
        if (handle === value) handle = null
    }
}

/**
 * 接收 `am broadcast` 的步骤串并执行。
 *
 * 步骤（逗号分隔，一次广播里跑完，不受 adb 往返影响）：
 * `state` / `last` / `prev` / `goto:N` / `touch` / `appbar` / `mode:N` / `enter:N`（1 基）/ `wait:3`。
 */
class ReaderHarnessReceiver : BroadcastReceiver() {
    private val tag = "READER-HARNESS"

    /** 步骤执行用进程级 scope：广播回调整体不能占主线程 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onReceive(context: Context, intent: Intent) {
        val steps = intent.getStringExtra("steps") ?: "state"
        val autoNext = intent.getStringExtra("autoNext")
        val pid = android.os.Process.myPid()
        scope.launch {
            if (autoNext != null) {
                withContext(Dispatchers.Main) {
                    Settings.withMutableSnapshot { it[Settings.autoNextChapter] = autoNext == "1" }
                }
                delay(250)
                AppLog.i(tag, "pid=$pid SET autoNext=${runCatching { Settings.autoNextChapter.value }.getOrNull()}")
            }
            AppLog.i(tag, "pid=$pid BEGIN steps=$steps")
            if (ReaderHarness.handle == null) {
                AppLog.w(tag, "pid=$pid NO-READER 阅读器没挂上：先手动（或 adb tap）进一本多话本")
                return@launch
            }
            steps.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { step ->
                when {
                    step == "state" -> logState(pid)
                    step == "last" -> {
                        withContext(Dispatchers.Main) { ReaderHarness.handle?.lastScreen() }
                        delay(400)
                    }
                    step == "prev" -> {
                        val screen = snapshotOnMain()?.screen ?: 0
                        if (screen > 0) {
                            withContext(Dispatchers.Main) { ReaderHarness.handle?.turnToScreen(screen - 1) }
                        }
                        delay(400)
                    }
                    step == "touch" -> {
                        withContext(Dispatchers.Main) { ReaderHarness.handle?.touch() }
                        delay(300)
                    }
                    step == "appbar" -> {
                        withContext(Dispatchers.Main) { ReaderHarness.handle?.toggleAppBar() }
                        delay(300)
                    }
                    step == "quickbar" -> {
                        withContext(Dispatchers.Main) { ReaderHarness.handle?.openQuickBar() }
                        delay(400)
                    }
                    step == "quickclose" -> {
                        withContext(Dispatchers.Main) { ReaderHarness.handle?.closeQuickBar() }
                        delay(300)
                    }
                    step.startsWith("quick:") -> {
                        val id = step.substringAfter(':')
                        val clicked = withContext(Dispatchers.Main) {
                            ReaderHarness.handle?.clickQuickAction(id) ?: false
                        }
                        // 收藏要跑网络/本地写库，多等一会儿再看 state
                        delay(if (clicked) 1_500 else 300)
                        AppLog.i(tag, "pid=$pid QUICK $id clicked=$clicked")
                    }
                    step == "waitattach" -> {
                        val ok = awaitHandle(15_000)
                        if (!ok) AppLog.w(tag, "pid=$pid NO-READER 等 15 秒没挂上")
                    }
                    step.startsWith("mode:") -> {
                        // 切阅读模式：进度审计要按 单页/双页/条漫 各跑一遍
                        val mode = step.substringAfter(':').toIntOrNull() ?: 2
                        withContext(Dispatchers.Main) {
                            Settings.withMutableSnapshot { it[Settings.readingMode] = mode }
                        }
                        delay(1200)
                        val readBack = withContext(Dispatchers.Default) { Settings.readingMode.value }
                        AppLog.i(tag, "pid=$pid MODE $mode -> $readBack")
                    }
                    step == "settings" -> {
                        val line = buildString {
                            append("mode=").append(readSetting { it[Settings.readingMode] })
                            append(" cover=").append(readSetting { it[Settings.twoPageCoverAlone] })
                            append(" brightness=").append(readSetting { it[Settings.readerBrightness] })
                            append(" customBrightness=").append(readSetting { it[Settings.readerCustomBrightness] })
                            append(" volume=").append(readSetting { it[Settings.readWithVolumeKeys] })
                            append(" nav=").append(readSetting { it[Settings.readerPagerNav] })
                            append(" edge=").append(readSetting { it[Settings.readerTapZoneEdge] })
                            append(" autoNext=").append(readSetting { it[Settings.autoNextChapter] })
                        }
                        AppLog.i(tag, "pid=$pid SETTINGS $line")
                    }
                    step.startsWith("set:") -> {
                        val body = step.removePrefix("set:")
                        val key = body.substringBefore('=')
                        val value = body.substringAfter('=', "")
                        val applied = applySetting(key, value)
                        delay(900)
                        AppLog.i(tag, "pid=$pid SET $key=$value ok=$applied")
                    }
                    step == "probe-mode" -> {
                        // 设置改了阅读器没响应时，先分清是 flow 没 emit 还是 Compose 没重组
                        val seen = mutableListOf<Int>()
                        val job = scope.launch {
                            Settings.readingMode.valueFlow().take(3).collect { seen += it }
                        }
                        delay(500)
                        val before = withContext(Dispatchers.Default) { Settings.readingMode.value }
                        val target = if (before == 6) 4 else 6
                        Settings.withMutableSnapshot { it[Settings.readingMode] = target }
                        delay(2500)
                        job.cancel()
                        val after = withContext(Dispatchers.Default) { Settings.readingMode.value }
                        AppLog.i(tag, "pid=$pid PROBE mode wrote=$target emits=$seen stored=$after")
                    }
                    step.startsWith("goto:") -> {
                        val page = (step.substringAfter(':').toIntOrNull() ?: 1) - 1
                        withContext(Dispatchers.Main) { ReaderHarness.handle?.turnToScreen(page) }
                        delay(400)
                    }
                    step.startsWith("wait:") -> {
                        val seconds = step.substringAfter(':').toDoubleOrNull() ?: 1.0
                        AppLog.i(tag, "pid=$pid WAIT ${seconds}s")
                        delay((seconds * 1000).toLong())
                    }
                    step.startsWith("enter:") -> {
                        val index = (step.substringAfter(':').toIntOrNull() ?: 1) - 1
                        val current = snapshotOnMain()?.chapterIndex
                        if (current != index) {
                            withContext(Dispatchers.Main) { ReaderHarness.handle?.switchChapter(index) }
                            awaitHandle(15_000)
                            delay(600)
                        } else {
                            AppLog.i(tag, "pid=$pid SKIP enter:${index + 1} 已经在这一话")
                        }
                    }
                    else -> AppLog.w(tag, "pid=$pid UNKNOWN step=$step")
                }
            }
            logState(pid)
            AppLog.i(tag, "pid=$pid END")
        }
    }

    private suspend fun <T> readSetting(block: (com.ehviewer.core.preferences.Snapshot) -> T): T = withContext(Dispatchers.Default) { block(Settings.snapshot()) }

    private suspend fun applySetting(key: String, value: String): Boolean = runCatching {
        withContext(Dispatchers.Main) {
            when (key) {
                "mode" -> Settings.withMutableSnapshot { it[Settings.readingMode] = value.toInt() }
                "cover" -> Settings.withMutableSnapshot { it[Settings.twoPageCoverAlone] = value.toBoolean() }
                "brightness" -> Settings.withMutableSnapshot { it[Settings.readerBrightness] = value.toInt() }
                "customBrightness" -> Settings.withMutableSnapshot { it[Settings.readerCustomBrightness] = value.toBoolean() }
                "volume" -> Settings.withMutableSnapshot { it[Settings.readWithVolumeKeys] = value.toBoolean() }
                "nav" -> Settings.withMutableSnapshot { it[Settings.readerPagerNav] = value.toInt() }
                "edge" -> Settings.withMutableSnapshot { it[Settings.readerTapZoneEdge] = value.toInt() }
                "autoNext" -> Settings.withMutableSnapshot { it[Settings.autoNextChapter] = value.toBoolean() }
                else -> error("unknown key $key")
            }
        }
    }.isSuccess

    private suspend fun snapshotOnMain(): ReaderHarnessSnapshot? = withContext(Dispatchers.Main) { ReaderHarness.handle?.snapshot() }

    private suspend fun logState(pid: Int) {
        val snapshot = snapshotOnMain()
        AppLog.i(tag, "pid=$pid STATE ${snapshot?.format() ?: "no-reader"}")
    }

    private suspend fun awaitHandle(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (ReaderHarness.handle != null) return true
            delay(100)
        }
        return false
    }
}

/** 阅读器当前状态的一行快照。 */
data class ReaderHarnessSnapshot(
    val chapterIndex: Int,
    val chapterCount: Int,
    val chapterTitle: String,
    val screen: Int,
    val screenCount: Int,
    val atEnd: Boolean,
    val appBarVisible: Boolean,
    val countdownMs: Long,
    val fired: Boolean,
    val cancelReason: String?,
    val readingMode: String,
    /** 阅读器认为「落库页」（0 基）；切话/退出存的就是它。 */
    val savedPage: Int,
    /** 当前窗口亮度覆盖值（0f..1f）；null = 跟随系统。 */
    val brightness: Float?,
    /**
     * 快捷操作条的一行状态：`hidden` 或
     * `visible:favorite:on:sel,download:on,share:on,switch_source:off,detail:on`
     * （`:sel` 只有收藏会带）。默认 hidden，老的单测不用跟着改。
     */
    val quickBar: String = "hidden",
) {
    /** `chapter=2/2 title=第二话 screen=3/3 atEnd=true countdown=0ms fired=false reason=碰屏` */
    fun format(): String = buildString {
        append("chapter=").append(chapterIndex + 1).append('/').append(chapterCount)
        append(" title=").append(chapterTitle.ifBlank { "-" })
        append(" screen=").append(screen + 1).append('/').append(screenCount)
        append(" atEnd=").append(atEnd)
        append(" appBar=").append(appBarVisible)
        append(" countdown=").append(countdownMs).append("ms")
        append(" fired=").append(fired)
        append(" reason=").append(cancelReason ?: "-")
        append(" mode=").append(readingMode)
        append(" savedPage=").append(savedPage + 1)
        append(" brightness=").append(brightness ?: "-")
        append(" quickBar=").append(quickBar)
    }
}

/**
 * 快捷条状态压成一行，给 `state` 步和日志判据用。
 *
 * 顺序就是组件里的固定顺序，五处共用；`:sel` 只有收藏会带（已收藏）。
 */
internal fun quickBarStateOf(visible: Boolean, actions: List<com.hippo.ehviewer.ui.common.QuickAction>): String {
    if (!visible) return "hidden"
    return actions.joinToString(prefix = "visible:", separator = ",") { action ->
        buildString {
            append(action.id.name.lowercase())
            append(if (action.enabled) ":on" else ":off")
            if (action.selected) append(":sel")
        }
    }
}
