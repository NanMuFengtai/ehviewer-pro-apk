package com.hippo.ehviewer.export

import com.ehviewer.core.export.ExportReason
import java.io.FileNotFoundException
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 失败归类。
 *
 * 为什么单独测：`TargetUnavailableException` 是 `IOException` 的子类，`when` 里顺序一换，
 * 「目标目录不可写」就变成「读取失败」——都是失败，但界面上的下一步完全不同
 * （一个要去重选目录，一个要重新下载）。
 */
class ExportReasonTest {
    @Test
    fun targetUnavailableHasItsOwnReason() {
        assertEquals(ExportReason.TARGET_UNAVAILABLE, reasonFor(TargetUnavailableException("目标目录不存在")))
    }

    /** 这就是设备上那个 `FileNotFoundException: Missing file for primary:Download/EhExport`。 */
    @Test
    fun targetUnavailableWinsOverItsIoSupertype() {
        val error = TargetUnavailableException(
            "目标目录不可写：x.cbz",
            FileNotFoundException("Missing file for primary:Download/EhExport"),
        )
        assertEquals(ExportReason.TARGET_UNAVAILABLE, reasonFor(error))
    }

    @Test
    fun missingCbzSourceIsSourceFailure() {
        assertEquals(ExportReason.NO_SOURCE, reasonFor(IllegalStateException("Missing CBZ source: /x")))
    }

    @Test
    fun noSpaceIsSpaceFailure() {
        assertEquals(ExportReason.NO_SPACE, reasonFor(IOException("write failed: ENOSPC")))
        assertEquals(ExportReason.NO_SPACE, reasonFor(IOException("No space left on device")))
    }

    @Test
    fun plainIoErrorIsReadFailure() {
        assertEquals(ExportReason.IO_READ, reasonFor(IOException("broken pipe")))
    }

    @Test
    fun unknownFallsBackToTargetWrite() {
        assertEquals(ExportReason.TARGET_WRITE, reasonFor(IllegalArgumentException("weird")))
    }
}
