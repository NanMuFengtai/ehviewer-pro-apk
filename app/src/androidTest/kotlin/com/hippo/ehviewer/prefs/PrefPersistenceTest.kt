package com.hippo.ehviewer.prefs

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ehviewer.core.preferences.edit
import com.hippo.ehviewer.Settings
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeType
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import splitties.init.appCtx

/**
 * DataStore 落盘的确定性入口。
 *
 * 书虫报「阅读模式改了不持久」：进程内读回新值、force-stop 后回旧值。同一进程里
 * `autoNextChapter` 却正常，所以这里把两项**走完全同一条 `withMutableSnapshot` 链路**
 * 各写一次，再看 preferences_pb 的原始字节里有没有对应的 key。
 *
 * 判据不是「读回几」，是 `SNAPSHOT present=` 和 `PB rawContainsKey=`——前者说明内存里提交了，
 * 后者说明真写到文件了。两者不一致才是「没落盘」。
 *
 * ```
 * adb shell am instrument -w \
 *   -e class com.hippo.ehviewer.prefs.PrefPersistenceTest#dumpState \
 *   moe.tarsin.ehviewer.pro.debug.test/androidx.test.runner.AndroidJUnitRunner
 *
 * adb shell am instrument -w \
 *   -e class com.hippo.ehviewer.prefs.PrefPersistenceTest#writeReadingMode \
 *   -e value 6 \
 *   moe.tarsin.ehviewer.pro.debug.test/androidx.test.runner.AndroidJUnitRunner
 * ```
 */
@RunWith(AndroidJUnit4::class)
class PrefPersistenceTest {
    private val tag = "PREF-HARNESS"

    private fun arg(key: String): String? = InstrumentationRegistry.getArguments().getString(key)

    private val pb: File
        get() = File(appCtx.filesDir, "datastore/${appCtx.packageName}_preferences.preferences_pb")

    private fun pbBytes(): ByteArray = if (pb.exists()) pb.readBytes() else ByteArray(0)

    private fun ByteArray.containsSeq(needle: ByteArray): Boolean {
        if (needle.isEmpty() || this.size < needle.size) return false
        outer@ for (i in 0..this.size - needle.size) {
            for (j in needle.indices) {
                if (this[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }

    private fun dump(prefix: String) {
        val snap = runBlocking { Settings.snapshot() }
        val raw = pbBytes()
        val modeName = Settings.readingMode.key.name
        val autoName = Settings.autoNextChapter.key.name
        Log.i(
            tag,
            "$prefix readingMode: present=${snap.contains(Settings.readingMode)} " +
                "value=${snap[Settings.readingMode]} default=${ReadingModeType.DEFAULT.prefValue} " +
                "rawContainsKey=${raw.containsSeq(modeName.toByteArray())}",
        )
        Log.i(
            tag,
            "$prefix autoNext: present=${snap.contains(Settings.autoNextChapter)} " +
                "value=${snap[Settings.autoNextChapter]} " +
                "rawContainsKey=${raw.containsSeq(autoName.toByteArray())}",
        )
        Log.i(
            tag,
            "$prefix pb=${pb.absolutePath} exists=${pb.exists()} size=${raw.size} " +
                "mtime=${java.util.Date(pb.lastModified())}",
        )
    }

    /** 只读：看当前 pb 里到底有哪些 key，不改任何东西。 */
    @Test
    fun dumpState() {
        dump("DUMP")
    }

    /** 写阅读模式，然后立刻看内存和文件。 */
    @Test
    fun writeReadingMode() {
        val target = arg("value")?.toIntOrNull() ?: 6
        dump("BEFORE")
        // blocking=true 内部自己 runBlocking，不能在别的 runBlocking 里调
        Settings.edit(blocking = true) { it[Settings.readingMode] = target }
        dump("AFTER")
        Log.i(tag, "WROTE readingMode=$target")
    }

    /**
     * 照书虫 `mode:N` 的写法：在 Main 线程上调 `withMutableSnapshot`。
     *
     * 他那条路和我上面那条唯一的区别就在这里——`dataStore.edit` 是 suspend，
     * 从 Main 进会切到 DataStore 自己的 IO scope。如果这里也不落盘，才说明代码有问题；
     * 如果落了，那他那边就是环境（pb 被还原/判坏），不是 DataStore。
     */
    @Test
    fun writeReadingModeOnMain() {
        val target = arg("value")?.toIntOrNull() ?: 6
        dump("BEFORE")
        runBlocking(Dispatchers.Main) {
            Settings.withMutableSnapshot { it[Settings.readingMode] = target }
        }
        dump("AFTER")
        Log.i(tag, "WROTE-ON-MAIN readingMode=$target")
    }

    /** 对照项：书虫说这一项同进程读写正常，用来排除「整条链路坏了」。 */
    @Test
    fun writeAutoNext() {
        val target = (arg("value") ?: "1") == "1"
        dump("BEFORE")
        Settings.edit(blocking = true) { it[Settings.autoNextChapter] = target }
        dump("AFTER")
        Log.i(tag, "WROTE autoNext=$target")
    }
}
