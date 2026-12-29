package com.khaled.dalw.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException
import java.io.InputStream

/** حالة شاهدها المستخدم في واتساب، وما زالت على هاتفه. */
data class Status(val uri: Uri, val name: String, val video: Boolean, val at: Long)

/**
 * واتساب يحفظ الحالات المشاهدة في مجلد مخفي. يختاره المستخدم مرة واحدة من نافذة النظام،
 * فلا يحتاج التطبيق إذن الوصول إلى الملفات كلها.
 */
object Statuses {
    private const val PROVIDER = "com.android.externalstorage.documents"
    private const val FOLDER = "Android/media/com.whatsapp/WhatsApp/Media/.Statuses"

    /** تُفتح نافذة اختيار المجلد هنا مباشرة. */
    fun start(): Uri = DocumentsContract.buildDocumentUri(PROVIDER, "primary:$FOLDER")

    /** المجلد الذي منحه المستخدم سابقًا، إن بقي الإذن. */
    fun granted(context: Context): Uri? = context.contentResolver.persistedUriPermissions
        .firstOrNull { it.isReadPermission && it.uri.authority == PROVIDER && it.uri.lastPathSegment?.endsWith(".Statuses") == true }?.uri

    /** يرفض أي مجلد غير مجلد الحالات، فلا يقرأ التطبيق غيره. */
    fun keep(context: Context, tree: Uri): Boolean {
        if (tree.authority != PROVIDER || tree.lastPathSegment?.endsWith(".Statuses") != true) return false
        return runCatching { context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess
    }

    fun list(context: Context, tree: Uri): List<Status> = runCatching {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        context.contentResolver.query(children, columns, null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val mime = c.getString(2) ?: continue
                    if (!mime.startsWith("video/") && !mime.startsWith("image/")) continue
                    add(Status(DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)), c.getString(1) ?: continue, mime.startsWith("video/"), c.getLong(3)))
                }
            }.sortedByDescending { it.at }
        }.orEmpty()
    }.getOrDefault(emptyList())

    /** نسخة في مجلد التنزيلات، لأن واتساب يحذف الحالة بعد يوم. */
    fun save(context: Context, storage: Storage, status: Status): File {
        // ملف لكل عملية: قد يحفظ المستخدم أكثر من حالة في اللحظة نفسها.
        val temp = File.createTempFile("status", null, context.cacheDir)
        try {
            val input: InputStream = context.contentResolver.openInputStream(status.uri) ?: throw IOException("gone")
            input.use { from -> temp.outputStream().use { to -> from.copyTo(to) } }
            return storage.publish(temp, status.name).also { storage.announce(listOf(it)) }
        } finally {
            temp.delete()
        }
    }
}
