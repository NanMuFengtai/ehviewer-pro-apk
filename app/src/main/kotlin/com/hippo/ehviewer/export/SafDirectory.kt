package com.hippo.ehviewer.export

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 目标目录不在了：被删、权限丢了、或者选中的根本不是目录。
 *
 * 单独一个类型，是因为这类失败**不是用户取消**，要能一路传上去标成「写入目标失败」。
 */
class TargetUnavailableException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * 导出目标目录（SAF tree URI）的最小封装。
 *
 * 用 DocumentsContract 而不是 okio 的 Path 直接建文件：树 URI 下「新建子文档」这个动作
 * 各家 provider 的 okio 支持不一致，DocumentsContract 才是标准路径。写完再把子文档 URI
 * 转成 okio Path 交给现有的 `SpiderDen.exportAsCbz`（它是按 Path 写的，已经带了 staging 与校验）。
 *
 * **目录被删之后 `query` 返回 null 而不是抛异常**——设备上实测：
 * `rootQuery cursorNull=true`、`childQuery cursorNull=true`、`create` 抛
 * `FileNotFoundException: Missing file for primary:Download/EhExport`。
 * 所以「查名字」这一步不能把 null cursor 当空目录，否则要等到 create 才炸，
 * 而那个异常会被上层当成取消。见 [TargetUnavailableException]。
 */
class SafDirectory(private val context: Context, treeUri: Uri) {
    private val resolver = context.contentResolver
    private val treeDocumentId: String = DocumentsContract.getTreeDocumentId(treeUri)
    private val tree: Uri = DocumentsContract.buildTreeDocumentUri(treeUri.authority, treeDocumentId)
    private val rootDocument: Uri = DocumentsContract.buildDocumentUriUsingTree(tree, treeDocumentId)

    /** 目标目录还在不在。这是唯一能在动手写之前就问出来的方式。 */
    suspend fun exists(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            resolver
                .query(rootDocument, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { it.count > 0 } ?: false
        }.getOrDefault(false)
    }

    /** 目标目录里已有的文件名（用来做同名冲突判断）。 */
    suspend fun names(): Set<String> = withContext(Dispatchers.IO) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeDocumentId)
        val cursor = resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?: throw TargetUnavailableException("目标目录不存在：$treeDocumentId")
        val result = mutableSetOf<String>()
        cursor.use {
            while (it.moveToNext()) {
                it.getString(0)?.let { name -> result += name }
            }
        }
        result
    }

    suspend fun find(name: String): Uri? = withContext(Dispatchers.IO) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeDocumentId)
        val cursor = resolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_DOCUMENT_ID),
            null,
            null,
            null,
        ) ?: throw TargetUnavailableException("目标目录不存在：$treeDocumentId")
        cursor.use {
            while (it.moveToNext()) {
                if (it.getString(0) == name) {
                    return@withContext DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(1))
                }
            }
        }
        null
    }

    /** 新建一个子文档。目录被删时这里抛 [FileNotFoundException]，转成 [TargetUnavailableException]。 */
    suspend fun create(name: String, mimeType: String = MIME_CBZ): Uri? = withContext(Dispatchers.IO) {
        try {
            DocumentsContract.createDocument(resolver, rootDocument, mimeType, name)
        } catch (e: FileNotFoundException) {
            throw TargetUnavailableException("目标目录不可写：$name", e)
        }
    }

    /**
     * 删掉一个已有文件。
     *
     * 目录已经不在了就当「没删到」返回 false，不往上抛——`delete` 的语义本来就是
     * 「删不掉也不要紧」（覆盖策略准备重写、取消后续跑都不该因为这一步失败）。
     */
    suspend fun delete(name: String): Boolean = withContext(Dispatchers.IO) {
        val uri = try {
            find(name)
        } catch (e: TargetUnavailableException) {
            return@withContext false
        } ?: return@withContext false
        DocumentsContract.deleteDocument(resolver, uri)
    }

    companion object {
        const val MIME_CBZ = "application/vnd.comicbook+zip"
    }
}
