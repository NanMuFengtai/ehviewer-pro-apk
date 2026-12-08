package com.hippo.ehviewer.download.source

import com.ehviewer.core.files.exists
import com.ehviewer.core.files.isDirectory
import com.ehviewer.core.files.list
import com.ehviewer.core.files.metadataOrNull
import com.ehviewer.core.files.openInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path
import okio.buffer
import okio.source

/**
 * 下载目录的只读访问。
 *
 * 抽这一层的唯一目的是**能在普通单测里读真实目录**：Android 的
 * `SystemFileSystem.sink()/source()` 是 `TODO()`（见 `AndroidFileSystem.kt`），
 * 所以生产路径要走 core 的 `openInputStream` 那套；JVM 单测则直接给 okio 的
 * `FileSystem.SYSTEM`，两边共用同一个 [ChapterStore]。
 */
interface StoreIo {
    fun listNames(dir: Path): List<String>
    fun isDirectory(path: Path): Boolean
    fun exists(path: Path): Boolean
    fun readText(file: Path): String?

    /** 文件字节数；读不到（不存在/无权限）返回 null。 */
    fun size(path: Path): Long?
}

/** 生产实现：core 的扩展（Android 上可用），JVM 单测别用这个。 */
object AndroidStoreIo : StoreIo {
    override fun listNames(dir: Path): List<String> = runCatching { dir.list().map { it.name } }.getOrDefault(emptyList())

    override fun isDirectory(path: Path): Boolean = path.isDirectory

    override fun exists(path: Path): Boolean = path.exists()

    override fun readText(file: Path): String? = runCatching {
        file.openInputStream().use { it.readBytes().decodeToString() }
    }.getOrNull()

    // 别用 core 的 metadataOrNull：Android 的 SystemFileSystem 在那边是 TODO()，
    // 它会把这里变成「永远读不到大小」，补齐和校验就静默失效了
    override fun size(path: Path): Long? = runCatching {
        java.io.File(path.toString()).takeIf { it.isFile }?.length()
    }.getOrNull()
}

/** 单测用：纯 okio。 */
class FileSystemStoreIo(private val fileSystem: FileSystem) : StoreIo {
    override fun listNames(dir: Path): List<String> = runCatching { fileSystem.listOrNull(dir).orEmpty().map { it.name } }.getOrDefault(emptyList())

    override fun isDirectory(path: Path): Boolean = runCatching { fileSystem.metadataOrNull(path)?.isDirectory == true }.getOrDefault(false)

    override fun exists(path: Path): Boolean = runCatching { fileSystem.exists(path) }.getOrDefault(false)

    override fun readText(file: Path): String? = runCatching {
        fileSystem.source(file).buffer().use { it.readUtf8() }
    }.getOrNull()

    override fun size(path: Path): Long? = runCatching { fileSystem.metadataOrNull(path)?.size }.getOrNull()
}

/** 给 suspend 的调用点用：读目录不占主线程。 */
suspend fun <T> StoreIo.onIo(block: () -> T): T = withContext(Dispatchers.IO) { block() }
