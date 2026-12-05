package com.hippo.ehviewer.export

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 导出目标目录（SAF tree URI）的最小封装。
 *
 * 用 DocumentsContract 而不是 okio 的 Path 直接建文件：树 URI 下「新建子文档」这个动作
 * 各家 provider 的 okio 支持不一致，DocumentsContract 才是标准路径。写完再把子文档 URI
 * 转成 okio Path 交给现有的 `SpiderDen.exportAsCbz`（它是按 Path 写的，已经带了 staging 与校验）。
 */
class SafDirectory(private val context: Context, treeUri: Uri) {
    private val resolver = context.contentResolver
    private val treeDocumentId: String = DocumentsContract.getTreeDocumentId(treeUri)
    private val tree: Uri = DocumentsContract.buildTreeDocumentUri(treeUri.authority, treeDocumentId)
    private val rootDocument: Uri = DocumentsContract.buildDocumentUriUsingTree(tree, treeDocumentId)

    /** 目标目录里已有的文件名（用来做同名冲突判断）。 */
    suspend fun names(): Set<String> = withContext(Dispatchers.IO) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeDocumentId)
        val result = mutableSetOf<String>()
        resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                cursor.getString(0)?.let { result += it }
            }
        }
        result
    }

    suspend fun find(name: String): Uri? = withContext(Dispatchers.IO) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeDocumentId)
        resolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_DOCUMENT_ID),
            null,
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getString(0) == name) {
                    return@withContext DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(1))
                }
            }
        }
        null
    }

    suspend fun create(name: String, mimeType: String = MIME_CBZ): Uri? = withContext(Dispatchers.IO) {
        DocumentsContract.createDocument(resolver, rootDocument, mimeType, name)
    }

    suspend fun delete(name: String): Boolean = withContext(Dispatchers.IO) {
        val uri = find(name) ?: return@withContext false
        DocumentsContract.deleteDocument(resolver, uri)
    }

    companion object {
        const val MIME_CBZ = "application/vnd.comicbook+zip"
    }
}
