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
import java.util.concurrent.ConcurrentHashMap

/** حالة شاهدها المستخدم في واتساب، وما زالت على هاتفه. */
data class Status(val uri: Uri, val name: String, val video: Boolean, val at: Long)

/** الحالة تعيش يومًا واحدًا. ما هو أقدم من يومين بقايا مجلد قديم لا يعرفها المستخدم. */
private const val FRESH_MS = 48 * 3600_000L

/** هل يقبل هذا المسار المختار من نافذة النظام؟ مجلد الحالات نفسه، أو مجلد واتساب الذي يحويه. */
fun statusFolderAllowed(documentId: String): Boolean {
    val path = documentId.substringAfter(':').trimEnd('/')
    return path.substringAfterLast('/') == ".Statuses" || path.contains("whatsapp", ignoreCase = true)
}

/** المجلدات التي نمرّ بها بحثًا عن الحالات. لا نفتح غيرها. */
fun statusWalk(name: String): Boolean =
    name == ".Statuses" || name == "Media" || name == "accounts" || name.equals("WhatsApp", true) || name.equals("WhatsApp Business", true) ||
        name.startsWith("com.whatsapp") || name.endsWith("WhatsApp") || (name.isNotEmpty() && name.all(Char::isDigit))

/**
 * أين يكون مجلد الحالات تحت المجلد المختار [root]؟ نسأل عنه بمساره مباشرة، لأن بعض الهواتف لا تذكر المجلدات المخفية في القائمة.
 * الحسابات الإضافية داخل واتساب لها مجلدات مرقمة من 1001.
 */
fun statusGuesses(root: String): List<String> {
    val path = root.trimEnd('/')
    val name = path.substringAfterLast('/').substringAfterLast(':')
    fun media(home: String) = listOf("$home/Media/.Statuses") + (1001..1003).map { "$home/accounts/$it/Media/.Statuses" }
    return when {
        name == ".Statuses" -> listOf(path)
        name == "Media" -> listOf("$path/.Statuses")
        name == "WhatsApp" || name == "WhatsApp Business" -> media(path)
        else -> media("$path/WhatsApp") + media("$path/WhatsApp Business")
    }
}

/** ما وجدناه: [folder] هل رأينا مجلد الحالات أصلًا؟ */
class StatusScan(val folder: Boolean, val items: List<Status>)

fun statusFresh(at: Long, now: Long): Boolean = at <= 0 || now - at < FRESH_MS

/** ما لم يظهر من قبل أولًا، ثم الأحدث. قد يكون واتساب نزّل الحالة قبل أن تشاهدها، فتاريخ ملفها وحده لا يكفي. */
fun statusOrder(all: List<Status>, known: Set<String>?): List<Status> =
    all.sortedWith(compareByDescending<Status> { statusNew(it.name, known) }.thenByDescending { it.at })

/** أول زيارة لا شيء فيها «جديد»: [known] فارغة حتى نعرف ما كان موجودًا. */
fun statusNew(name: String, known: Set<String>?): Boolean = known != null && name !in known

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

    /** يرفض أي مجلد لا يخص واتساب. المجلدات السابقة تبقى: لدى بعضهم واتساب وواتساب الأعمال معًا. */
    fun keep(context: Context, tree: Uri): Boolean {
        if (!allowed(tree)) return false
        val resolver = context.contentResolver
        if (runCatching { resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isFailure) return false
        return true
    }

    /** أندرويد 10 فأقدم: إذن التخزين يكفي، فنقرأ المجلدات المعروفة دون أن يختار المستخدم شيئًا. */
    private val KNOWN = listOf(
        "Android/media/com.whatsapp/WhatsApp/Media/.Statuses",
        "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/.Statuses",
        "WhatsApp/Media/.Statuses",
        "WhatsApp Business/Media/.Statuses",
    )

    /** الحديثة أولًا. وإن كانت كلها قديمة نعرضها: ساعة الملف قد لا تكون وقت مشاهدته. */
    private fun recent(all: List<Status>): List<Status> {
        val now = System.currentTimeMillis()
        // إذنان متداخلان يعطيان الملف نفسه بعنوانين، واسم الحالة عند واتساب لا يتكرر.
        val sorted = all.distinctBy { it.name }.sortedByDescending { it.at }
        return sorted.filter { statusFresh(it.at, now) }.ifEmpty { sorted }
    }

    @Suppress("DEPRECATION")
    fun direct(): StatusScan {
        val home = Environment.getExternalStorageDirectory()
        val folders = KNOWN.map { File(home, it) }.filter { it.isDirectory }
        val items = folders.flatMap { it.listFiles()?.toList().orEmpty() }.mapNotNull { file ->
            val kind = kindOf(extOf(file.name))
            if (kind == Kind.VIDEO || kind == Kind.IMAGE) Status(Uri.fromFile(file), file.name, kind == Kind.VIDEO, file.lastModified()) else null
        }
        return StatusScan(folders.isNotEmpty(), recent(items))
    }

    /** مجلدات الحالات التي وُجدت في آخر بحث كامل، لكل مجلد مسموح. */
    private val folders = ConcurrentHashMap<Uri, Set<String>>()

    /**
     * حالات كل المجلدات التي سمح بها المستخدم. [quick] يقرأ مجلدات الحالات المعروفة وحدها دون بحث،
     * فيظهر ما شوهد للتو خلال لحظة.
     */
    fun list(context: Context, quick: Boolean = false): StatusScan {
        val scans = context.contentResolver.persistedUriPermissions.filter { it.isReadPermission && allowed(it.uri) }.map { permission ->
            val known = folders[permission.uri]
            if (quick && !known.isNullOrEmpty()) again(context, permission.uri, known) else scan(context, permission.uri)
        }
        return StatusScan(scans.any { it.folder }, recent(scans.flatMap { it.items }))
    }

    private fun again(context: Context, tree: Uri, known: Set<String>): StatusScan {
        val found = ArrayList<Status>()
        var any = false
        for (folder in known) if (read(context, tree, folder, found) { _, _ -> }) any = true
        // المجلد اختفى (نُقل واتساب أو أعيد تثبيته): نبحث من جديد.
        return if (any) StatusScan(true, found) else scan(context, tree)
    }

    private fun scan(context: Context, tree: Uri): StatusScan {
        val found = ArrayList<Status>()
        val seen = HashSet<String>()
        val root = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return StatusScan(false, emptyList())
        for (guess in statusGuesses(root)) if (read(context, tree, guess, found) { _, _ -> }) seen += guess
        // ومسارات لا نعرفها: نبحث داخل المجلد المختار.
        walk(context, tree, root, 0, seen, found)
        folders[tree] = seen
        return StatusScan(seen.isNotEmpty(), found)
    }

    private fun walk(context: Context, tree: Uri, folder: String, depth: Int, seen: MutableSet<String>, into: MutableList<Status>) {
        val inside = ArrayList<Pair<String, String>>()
        read(context, tree, folder, null) { id, name -> if (statusWalk(name)) inside += id to name }
        for ((id, name) in inside) when {
            name == ".Statuses" -> if (seen.add(id)) read(context, tree, id, into) { _, _ -> }
            depth < 5 -> walk(context, tree, id, depth + 1, seen, into)
        }
    }

    /** يقرأ مجلدًا واحدًا. تعذّر مجلد لا يضيّع ما وُجد في غيره. يعيد false إن لم يكن موجودًا. */
    private fun read(context: Context, tree: Uri, folder: String, into: MutableList<Status>?, onFolder: (id: String, name: String) -> Unit): Boolean = runCatching {
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        // سؤال عن المجلد نفسه أولًا: قائمة فارغة قد تعني أنه غير موجود.
        context.contentResolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, folder), columns, null, null, null)?.use { if (!it.moveToFirst()) return@runCatching false } ?: return@runCatching false
        context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder), columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val mime = c.getString(2).orEmpty()
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    onFolder(id, name)
                } else if (into != null) {
                    // بعض الهواتف تعطي نوعًا عامًا، فنرجع إلى لاحقة الاسم.
                    val kind = kindOf(extOf(name))
                    val video = mime.startsWith("video/") || kind == Kind.VIDEO
                    if (video || mime.startsWith("image/") || kind == Kind.IMAGE) into += Status(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, video, c.getLong(3))
                }
            }
        }
        true
    }.getOrDefault(false)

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
