package com.ehviewer.core.preferences

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toPath

/**
 * preferences 文件损坏时的降级。
 *
 * 之前的病：没有 `corruptionHandler`，`CorruptionException` 没人接，**每次启动都崩**，
 * 用户只能清应用数据。现在的行为是「设置回默认、App 还能用」。
 *
 * 覆盖两层：
 * 1. [DataStoreCorruption.fallback]：返回空设置、记一行带文件名的日志（可单测的部分）；
 * 2. 同一段坏字节在不带 handler 的真 DataStore 上确实抛异常——证明这段字节是坏的，
 *    上面那条不是「什么也没测到」。
 *
 * 注意：DataStore「把坏文件替换成空文件」那一步依赖文件替换语义，
 * 主机测试跑在 Windows 文件系统上不可靠（真机 Android 上已用 logcat + 启动成功验过，
 * 见提交说明）。所以这里不拿真 DataStore 断言替换结果。
 */
class CorruptPreferencesTest {

    private fun corruptBytes(): ByteArray = // 结构上像 preferences（外层 entry 0x0a），里面的 Value 是空消息 → "Value not set"
        byteArrayOf(0x0a, 0x04, 0x0a, 0x01, 0x6b, 0x12, 0x00)

    @Test
    fun fallbackReturnsEmptyPreferencesAndLogs() {
        val logged = mutableListOf<String>()
        val original = DataStoreCorruption.logger
        DataStoreCorruption.logger = { name, _ -> logged += name }
        try {
            val prefs = DataStoreCorruption.fallback("test_preferences", IllegalStateException("boom"))
            assertTrue(prefs.asMap().isEmpty(), "降级必须是空设置")
            assertEquals(listOf("test_preferences"), logged, "必须记一行日志（排查靠它认出是 prefs 坏了）")
        } finally {
            DataStoreCorruption.logger = original
        }
    }

    @Test
    fun sameBytesDoCorruptWithoutHandler() = runBlocking {
        val file = File.createTempFile("corrupt", ".preferences_pb").apply {
            writeBytes(corruptBytes())
            deleteOnExit()
        }
        // 不带 handler：这段字节必须让 DataStore 抛异常（对照，证明字节真的坏）
        val store = PreferenceDataStoreFactory.createWithPath(produceFile = { file.absolutePath.toPath() })
        var corrupted = false
        try {
            store.data.first()
        } catch (_: Throwable) {
            corrupted = true
        }
        assertTrue(corrupted, "这段字节必须触发 CorruptionException，否则上面的降级测试证明不了什么")
    }
}
