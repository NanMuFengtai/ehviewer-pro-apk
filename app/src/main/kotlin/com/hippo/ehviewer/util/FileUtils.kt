/*
 * Copyright (C) 2015 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hippo.ehviewer.util

import android.os.SystemClock
import com.ehviewer.core.files.SystemFileSystem
import com.ehviewer.core.files.read
import com.ehviewer.core.files.write
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.rethrowCloseCauseIfNeeded
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.Sink
import okio.Path
import okio.buffer

object FileUtils {
    // Workaround for filename length limit on some devices
    // https://github.com/FooIbar/EhViewer/issues/2607
    private const val MAX_FILENAME_BYTES = 200

    fun ensureDirectory(file: File?) = file?.let { if (it.exists()) it.isDirectory else it.mkdirs() } == true

    /**
     * Convert byte to human readable string.
     *
     * @param bytes the bytes to convert
     * @return the human readable string
     */
    fun humanReadableByteCount(bytes: Long): String {
        val units = "KMGTPE"
        var exp = -1
        var result = bytes.toDouble()
        while (result >= 1024.0 && exp < units.length - 1) {
            exp++
            result /= 1024.0
        }
        return if (exp == -1) "$bytes B" else "%.1f %siB".format(result, units[exp])
    }

    fun cleanupDirectory(dir: File?, maxFiles: Int = 10) {
        dir?.listFiles()?.let { files ->
            files.sortByDescending { it.lastModified() }
            files.forEachIndexed { index, file ->
                if (index >= maxFiles) file.delete()
            }
        }
    }

    private fun isValidFatFilenameChar(c: Char) = when (c.code) {
        in 0x00..0x1F,
        '"'.code,
        '*'.code,
        '/'.code,
        ':'.code,
        '<'.code,
        '>'.code,
        '?'.code,
        '\\'.code,
        '|'.code,
        0x7F,
        -> false
        else -> true
    }

    /**
     * Mutate the given filename to make it valid for a FAT filesystem,
     * replacing any invalid characters with "_".
     *
     * @param name the original filename
     */
    // From https://cs.android.com/android/platform/superproject/main/+/main:frameworks/base/core/java/android/os/FileUtils.java;l=1142;drc=7b647e4ea0e92f33c19b315eaed364ee067ba0aa
    fun sanitizeFilename(name: String): String {
        // Windows does not support filenames ending with a space or a period
        val name = name.trimEnd(' ', '.')
        check(name.isNotEmpty()) { "Invalid filename" }
        return buildString(name.length) {
            name.forEach {
                if (isValidFatFilenameChar(it)) {
                    append(it)
                } else {
                    append('_')
                }
            }
            if (sizeInBytes > MAX_FILENAME_BYTES) {
                while (sizeInBytes > MAX_FILENAME_BYTES - 3) {
                    deleteCharAt(length / 2)
                }
                insert(length / 2, "...")
            }
        }
    }

    private val StringBuilder.sizeInBytes
        get() = toString().toByteArray().size

    /**
     * Get extension from filename
     *
     * @param filename the complete filename
     * @return null for can't find extension
     */
    fun getExtensionFromFilename(filename: String?) = filename?.substringAfterLast('.', "")?.ifEmpty { null }

    /**
     * Get name from filename
     *
     * @param filename the complete filename
     * @return null for start with . dot
     */
    fun getNameFromFilename(filename: String?) = filename?.substringBeforeLast('.')?.ifEmpty { null }
}

/**
 * 把响应体写进文件。
 *
 * [stallTimeoutMs] 大于 0 时启用「断流检测」：连接看着还在，但连续这么久一个字节都没来，
 * 就判定卡死直接抛异常交给上层重发。图片卡住不动、重进阅读器又好了，基本都是这个形态——
 * 连接没断，只是数据不再往下走，任何基于总时长的超时都救不了。
 *
 * [onChunk] 每收到一段数据回调一次，返回 false 就中止下载。用来做「进度太慢」判定：
 * 有些连接不死，但被限速到几 KB/s，光看"有没有数据"永远等不到头。
 */
@OptIn(InternalAPI::class)
suspend fun ByteReadChannel.copyTo(
    file: Path,
    stallTimeoutMs: Long = 0,
    onChunk: ((downloaded: Long, elapsedMs: Long) -> Boolean)? = null,
): Long {
    val startedAt = SystemClock.elapsedRealtime()
    var total = 0L
    file.write {
        while (!isClosedForRead) {
            val n = transferFrom(readBuffer)
            if (n > 0) {
                total += n
                if (onChunk != null) {
                    val elapsed = SystemClock.elapsedRealtime() - startedAt
                    if (!onChunk(total, elapsed)) {
                        throw IOException("下载速度过低，主动放弃这条连接")
                    }
                }
                continue
            }
            if (stallTimeoutMs > 0) {
                val got = withTimeoutOrNull(stallTimeoutMs) { awaitContent() }
                if (got == null) throw IOException("网络 ${stallTimeoutMs}ms 没有收到新数据")
            } else {
                awaitContent()
            }
        }
        rethrowCloseCauseIfNeeded()
    }
    return total
}

/** 断点续传用：把剩下的字节追加到已有文件末尾，不截断前面的内容。 */
@OptIn(InternalAPI::class)
suspend fun ByteReadChannel.appendTo(file: Path) {
    SystemFileSystem.appendingSink(file).buffer().use { sink ->
        val bytes = ByteArray(64 * 1024)
        while (true) {
            coroutineContext.ensureActive()
            if (!awaitContent()) break
            val size = readAvailable(bytes, 0, bytes.size)
            if (size < 0) break
            if (size == 0) continue
            sink.write(bytes, 0, size)
        }
        rethrowCloseCauseIfNeeded()
        coroutineContext.ensureActive()
    }
}

/** 对已经落盘的文件算 sha1，续传来的文件没法边写边算，只能下完后整体校验一次。 */
internal fun Path.sha1Hex(): String {
    val digest = MessageDigest.getInstance("SHA-1")
    java.io.File(toString()).inputStream().use { input ->
        val bytes = ByteArray(64 * 1024)
        while (true) {
            val size = input.read(bytes)
            if (size < 0) break
            digest.update(bytes, 0, size)
        }
    }
    return digest.digest().toHexString()
}

/** Hash the same bytes that are written; the caller still owns and closes the sink. */
@OptIn(InternalAPI::class)
internal suspend fun ByteReadChannel.copyWithSha1(sink: Sink): String {
    val digest = MessageDigest.getInstance("SHA-1")
    val bytes = ByteArray(64 * 1024)
    while (true) {
        coroutineContext.ensureActive()
        if (!awaitContent()) break
        val size = readAvailable(bytes, 0, bytes.size)
        if (size < 0) break
        if (size == 0) throw IOException("Image response read made no progress")
        sink.write(bytes, 0, size)
        digest.update(bytes, 0, size)
    }
    rethrowCloseCauseIfNeeded()
    coroutineContext.ensureActive()
    return digest.digest().toHexString()
}
