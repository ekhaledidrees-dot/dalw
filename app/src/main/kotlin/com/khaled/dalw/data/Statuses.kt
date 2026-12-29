// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import com.khaled.dalw.core.Kind
import com.khaled.dalw.core.extOf
import com.khaled.dalw.core.kindOf
import java.io.File
import java.io.IOException
import java.io.InputStream

/** حالة شاهدها المستخدم في واتساب، وما زالت على هاتفه. */
data class Status(val uri: Uri, val name: String, val video: Boolean, val at: Long)

/** الحالة تعيش يومًا واحدًا. ما هو أقدم من يومين بقايا مجلد قديم لا يعرفها المستخدم. */
private const val FRESH_MS = 48 * 3600_000L

/** هل يقبل هذا المسار المختار من نافذة النظام؟ مجلد الحالات نفسه، أو مجلد واتساب الذي يحويه. */
fun statusFolderAllowed(documentId: String): Boolean {
    val path = documentId.substringAfter(':').trimEnd('/')
    if (path.substringAfterLast('/') == ".Statuses") return true
    return path.startsWith("Android/media/com.whatsapp") || path.substringAfterLast('/') in setOf("WhatsApp", "WhatsApp Business")
}

/** المجلدات التي نمرّ بها بحثًا عن الحالات. لا نفتح غيرها. */
fun statusWalk(name: String): Boolean =
    name == ".Statuses" || name == "Media" || name == "accounts" || name == "WhatsApp" || name == "WhatsApp Business" ||
        name.startsWith("com.whatsapp") || (name.isNotEmpty() && name.all(Char::isDigit))

fun statusFresh(at: Long, now: Long): Boolean = at <= 0 || now - at < FRESH_MS

/**
 * واتساب يحفظ الحالات المشاهدة في مجلد مخفي. يختار المستخدم مجلد واتساب مرة واحدة من نافذة النظام،
 * ونبحث داخله عن مجلد الحالات، فلا يحتاج التطبيق إذن الوصول إلى الملفات كلها.
 */
object Statuses {
    private const val PROVIDER = "com.android.externalstorage.documents"

    /** تُفتح نافذة اختيار المجلد هنا مباشرة. المجلد المخفي لا يظهر فيها، لذلك نقف على مجلد واتساب. */
    fun start(context: Context): Uri {
        fun installed(name: String) = runCatching { context.packageManager.getPackageInfo(name, 0) }.isSuccess
        val app = if (!installed("com.whatsapp") && installed("com.whatsapp.w4b")) "com.whatsapp.w4b" else "com.whatsapp"
        return DocumentsContract.buildDocumentUri(PROVIDER, "primary:Android/media/$app")
    }

    private fun allowed(tree: Uri): Boolean =
        tree.authority == PROVIDER && runCatching { statusFolderAllowed(DocumentsContract.getTreeDocumentId(tree)) }.getOrDefault(false)

    /** آخر مجلد منحه المستخدم، إن بقي الإذن. */
    fun granted(context: Context): Uri? = context.contentResolver.persistedUriPermissions
        .filter { it.isReadPermission && allowed(it.uri) }.maxByOrNull { it.persistedTime }?.uri

    /** يرفض أي مجلد لا يخص واتساب، ويلغي إذن المجلد السابق. */
    fun keep(context: Context, tree: Uri): Boolean {
        if (!allowed(tree)) return false
        val resolver = context.contentResolver
        if (runCatching { resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isFailure) return false
        resolver.persistedUriPermissions.filter { it.uri != tree && allowed(it.uri) }.forEach {
            runCatching { resolver.releasePersistableUriPermission(it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        return true
    }

    /** أندرويد 10 فأقدم: إذن التخزين يكفي، فنقرأ المجلدات المعروفة دون أن يختار المستخدم شيئًا. */
    private val KNOWN = listOf(
        "Android/media/com.whatsapp/WhatsApp/Media/.Statuses",
        "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/.Statuses",
        "WhatsApp/Media/.Statuses",
        "WhatsApp Business/Media/.Statuses",
    )

    @Suppress("DEPRECATION")
    fun direct(): List<Status> = runCatching {
        val home = Environment.getExternalStorageDirectory()
        val now = System.currentTimeMillis()
        KNOWN.flatMap { File(home, it).listFiles()?.toList().orEmpty() }.mapNotNull { file ->
            val kind = kindOf(extOf(file.name))
            if ((kind == Kind.VIDEO || kind == Kind.IMAGE) && statusFresh(file.lastModified(), now)) {
                Status(Uri.fromFile(file), file.name, kind == Kind.VIDEO, file.lastModified())
            } else {
                null
            }
        }.sortedByDescending { it.at }
    }.getOrDefault(emptyList())

    fun list(context: Context, tree: Uri): List<Status> = runCatching {
        val found = ArrayList<Status>()
        val root = DocumentsContract.getTreeDocumentId(tree)
        walk(context, tree, root, root.substringAfterLast('/').substringAfterLast(':') == ".Statuses", 0, System.currentTimeMillis(), found)
        found.sortedByDescending { it.at }
    }.getOrDefault(emptyList())

    private fun walk(context: Context, tree: Uri, folder: String, statuses: Boolean, depth: Int, now: Long, into: MutableList<Status>) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        context.contentResolver.query(children, columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val mime = c.getString(2) ?: continue
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (!statuses && depth < 5 && statusWalk(name)) walk(context, tree, id, name == ".Statuses", depth + 1, now, into)
                } else if (statuses && (mime.startsWith("video/") || mime.startsWith("image/")) && statusFresh(c.getLong(3), now)) {
                    into.add(Status(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, mime.startsWith("video/"), c.getLong(3)))
                }
            }
        }
    }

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
