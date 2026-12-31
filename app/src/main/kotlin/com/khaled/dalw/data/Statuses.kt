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
import com.khaled.dalw.R
import com.khaled.dalw.dalw
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/** حالة شاهدها المستخدم في واتساب، وما زالت على هاتفه. */
data class Status(val uri: Uri, val name: String, val video: Boolean, val at: Long, val size: Long = 0, /** كم نزل منها عند واتساب بالمئة. */ val part: Int = 100)

/** الحالة تعيش يومًا واحدًا. ما هو أقدم من يومين بقايا مجلد قديم لا يعرفها المستخدم. */
private const val FRESH_MS = 48 * 3600_000L

/** واتساب العادي وواتساب الأعمال: لكل منهما مجلده وإذنه. */
val WHATSAPPS = listOf("com.whatsapp", "com.whatsapp.w4b")

/** أي من التطبيقات المثبتة [installed] لا يغطيه إذن من [granted]؟ حالاته لا تظهر حتى يُسمح لمجلده. */
fun statusMissing(installed: List<String>, granted: List<String>): List<String> = installed.filter { app ->
    val home = "Android/media/$app"
    granted.none { id ->
        val path = id.substringAfter(':').trimEnd('/')
        path == "Android/media" || path == home || path.startsWith("$home/")
    }
}

/** هل يقبل هذا المسار المختار من نافذة النظام؟ مجلد الحالات نفسه، أو مجلد واتساب الذي يحويه. */
fun statusFolderAllowed(documentId: String): Boolean {
    val path = documentId.substringAfter(':').trimEnd('/')
    // المجلد الأب يغطي التطبيقين معًا، ولا نفتح فيه إلا مجلدي واتساب.
    return path == "Android/media" || path.substringAfterLast('/') == ".Statuses" || path.contains("whatsapp", ignoreCase = true)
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
        path.substringAfter(':') == "Android/media" -> WHATSAPPS.flatMap { statusGuesses("$path/$it") }
        name == ".Statuses" -> listOf(path)
        name == "Media" -> listOf("$path/.Statuses")
        name == "WhatsApp" || name == "WhatsApp Business" -> media(path)
        else -> media("$path/WhatsApp") + media("$path/WhatsApp Business")
    }
}

/**
 * الفيديو لا يصل إلى مجلد الحالات حتى يكتمل. قبل ذلك هو في مجلد .Shared باسم «س.tmp»،
 * وبجانبه «س.chk.tmp» يبدأ بحجمه الكامل. يعيد س لاسم الملف نفسه، وnull لغيره.
 */
fun streamStem(name: String): String? = name.removeSuffix(".tmp").takeIf { it != name && it.isNotEmpty() && '.' !in it }

/** الحجم الكامل من أول ثمانية بايتات في ملف المتابعة. null إن لم يكن معقولًا. */
fun streamTotal(head: ByteArray): Long? {
    if (head.size < 8) return null
    var n = 0L
    for (i in 0 until 8) n = (n shl 8) or (head[i].toLong() and 0xFF)
    return n.takeIf { it in 10_000..(2L shl 30) }
}

fun streamPart(size: Long, total: Long): Int = if (size >= total) 100 else (size * 100 / total).toInt().coerceIn(0, 99)

/** الفيديو نفسه في المكانين لحظة انتقاله: يكفي واحد. */
fun statusOnce(all: List<Status>): List<Status> {
    val sizes = all.filter { it.video && streamStem(it.name) == null }.map { it.size }.toSet()
    return all.filter { streamStem(it.name) == null || it.part < 100 || it.size !in sizes }
}

/** مجلد حالات مهما كان اسمه في نسخ واتساب القادمة: .Statuses أو ما يشبهه. */
fun statusHome(name: String): Boolean = name.contains("status", ignoreCase = true)

/** ملف باسم غير مألوف (tmp مثلًا): ننتظر أن يهدأ قبل أن نعرضه، فقد يكون واتساب يكتبه الآن. */
fun statusSettled(at: Long, now: Long): Boolean = at <= 0 || now - at !in 0..1000

/** واتساب يترك صورة مصغرة بجانب الفيديو بالاسم نفسه: الفيديو هو الحالة، لا صورته. */
fun statusVideosFirst(all: List<Status>): List<Status> {
    fun base(s: Status) = s.name.trimStart('.').substringBefore('.')
    val videos = all.filter { it.video }.map(::base).toSet()
    return all.filter { it.video || base(it) !in videos }
}

/** ملف بلا لاحقة ولا نوع معروف: أول بايتاته تقول ما هو. null لغير الصور والفيديو. */
fun statusKind(head: ByteArray): Kind? {
    fun at(i: Int, text: String) = head.size >= i + text.length && text.indices.all { head[i + it] == text[it].code.toByte() }
    return when {
        head.size > 2 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() -> Kind.IMAGE
        at(1, "PNG") || at(0, "GIF8") || (at(0, "RIFF") && at(8, "WEBP")) -> Kind.IMAGE
        at(4, "ftyp") -> if (at(8, "heic") || at(8, "mif1") || at(8, "avif")) Kind.IMAGE else Kind.VIDEO
        else -> null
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
    /** نسخ واتساب الحديثة قد تقسم الحالات على مجلدات داخل المجلد نفسه. */
    private const val DEEP = 2

    private const val PROVIDER = "com.android.externalstorage.documents"

    private fun installed(context: Context) = WHATSAPPS.filter { runCatching { context.packageManager.getPackageInfo(it, 0) }.isSuccess }

    private fun grants(context: Context) = context.contentResolver.persistedUriPermissions.filter { it.isReadPermission && allowed(it.uri) }

    /** تطبيقات واتساب المثبتة التي لم يُسمح لمجلدها بعد. */
    fun missing(context: Context): List<String> = statusMissing(installed(context), grants(context).map { DocumentsContract.getTreeDocumentId(it.uri) })

    /** تُفتح نافذة اختيار المجلد هنا مباشرة. المجلد المخفي لا يظهر فيها، لذلك نقف على مجلد واتساب. */
    fun start(context: Context): Uri {
        // من عنده الاثنان وسمح لأحدهما تُفتح له نافذة الآخر.
        val app = missing(context).firstOrNull() ?: installed(context).firstOrNull() ?: WHATSAPPS[0]
        return DocumentsContract.buildDocumentUri(PROVIDER, "primary:Android/media/$app")
    }

    private fun allowed(tree: Uri): Boolean =
        tree.authority == PROVIDER && runCatching { statusFolderAllowed(DocumentsContract.getTreeDocumentId(tree)) }.getOrDefault(false)

    /** آخر مجلد منحه المستخدم، إن بقي الإذن. */
    fun granted(context: Context): Uri? = grants(context).maxByOrNull { it.persistedTime }?.uri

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
        val sorted = statusOnce(statusVideosFirst(all.distinctBy { it.name })).sortedByDescending { it.at }
        return sorted.filter { statusFresh(it.at, now) }.ifEmpty { sorted }
    }

    @Suppress("DEPRECATION")
    fun direct(): StatusScan {
        val home = Environment.getExternalStorageDirectory()
        val folders = KNOWN.flatMap { path ->
            val main = File(home, path)
            // حسابات إضافية داخل واتساب نفسه.
            val more = main.parentFile?.parentFile?.resolve("accounts")?.listFiles().orEmpty().map { File(it, "Media/.Statuses") }
            listOf(main) + more
        }.filter { it.isDirectory }
        val items = folders.flatMap { it.walkTopDown().maxDepth(DEEP + 1).filter(File::isFile).toList() }.mapNotNull { file ->
            val kind = kindOf(extOf(file.name))
            if (kind == Kind.VIDEO || kind == Kind.IMAGE) Status(Uri.fromFile(file), file.name, kind == Kind.VIDEO, file.lastModified(), file.length()) else null
        }
        return StatusScan(folders.isNotEmpty(), recent(items))
    }

    /** مجلدات الحالات التي وُجدت في آخر بحث كامل، لكل مجلد مسموح. */
    private val folders = ConcurrentHashMap<Uri, Set<String>>()

    /** مجلدات .Shared، حيث تنزل الفيديوهات قبل أن تكتمل. */
    private val streams = ConcurrentHashMap<Uri, Set<String>>()
    private val totals = ConcurrentHashMap<Uri, Long>()

    /**
     * حالات كل المجلدات التي سمح بها المستخدم. [quick] يقرأ مجلدات الحالات المعروفة وحدها دون بحث،
     * فيظهر ما شوهد للتو خلال لحظة.
     */
    fun list(context: Context, quick: Boolean = false): StatusScan {
        val scans = grants(context).map { permission ->
            val known = folders[permission.uri]
            if (quick && !known.isNullOrEmpty()) again(context, permission.uri, known) else scan(context, permission.uri)
        }
        return StatusScan(scans.any { it.folder }, recent(scans.flatMap { it.items }))
    }

    private fun again(context: Context, tree: Uri, known: Set<String>): StatusScan {
        val found = ArrayList<Status>()
        // مجلد اختفى أو تعذّرت قراءته (نُقل واتساب أو أعيد تثبيته): نبحث من جديد.
        if (!known.all { read(context, tree, it, found) { _, _ -> } }) return scan(context, tree)
        streams[tree].orEmpty().forEach { stream(context, tree, it, found) }
        return StatusScan(true, found)
    }

    private fun scan(context: Context, tree: Uri): StatusScan {
        val found = ArrayList<Status>()
        val seen = HashSet<String>()
        val root = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return StatusScan(false, emptyList())
        for (guess in statusGuesses(root)) gather(context, tree, guess, 0, seen, found)
        // ومسارات لا نعرفها: نبحث داخل المجلد المختار.
        val pools = HashSet<String>()
        walk(context, tree, root, 0, seen, pools, found)
        folders[tree] = seen
        streams[tree] = pools
        pools.forEach { stream(context, tree, it, found) }
        return StatusScan(seen.isNotEmpty(), found)
    }

    /** الفيديوهات التي يفتحها المستخدم الآن في واتساب، ونسبة ما نزل من كل منها. */
    private fun stream(context: Context, tree: Uri, folder: String, into: MutableList<Status>) = runCatching {
        class Entry(val id: String, val at: Long, val size: Long)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_SIZE,
        )
        val files = HashMap<String, Entry>()
        val now = System.currentTimeMillis()
        context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder), columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (name.endsWith(".tmp") && now - c.getLong(2) < 24 * 3600_000L) files[name] = Entry(c.getString(0), c.getLong(2), c.getLong(3))
            }
        }
        for ((name, file) in files) {
            val stem = streamStem(name) ?: continue
            val check = files["$stem.chk.tmp"] ?: continue
            if (file.size <= 0) continue
            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, file.id)
            if (sniff(context, uri) != Kind.VIDEO) continue
            val side = DocumentsContract.buildDocumentUriUsingTree(tree, check.id)
            val total = totals[side] ?: context.contentResolver.openInputStream(side)?.use { input ->
                streamTotal(ByteArray(8).also { input.read(it) })
            }?.also { totals[side] = it } ?: continue
            into += Status(uri, name, true, file.at, file.size, streamPart(file.size, total))
        }
    }

    /** مجلد الحالات وما بداخله. */
    private fun gather(context: Context, tree: Uri, folder: String, depth: Int, seen: MutableSet<String>, into: MutableList<Status>) {
        if (folder in seen) return
        val inside = ArrayList<String>()
        if (!read(context, tree, folder, into) { id, _ -> inside += id }) return
        seen += folder
        if (depth < DEEP) for (id in inside) gather(context, tree, id, depth + 1, seen, into)
    }

    private fun walk(context: Context, tree: Uri, folder: String, depth: Int, seen: MutableSet<String>, pools: MutableSet<String>, into: MutableList<Status>) {
        val inside = ArrayList<Pair<String, String>>()
        read(context, tree, folder, null) { id, name -> if (name == ".Shared") pools += id else if (statusWalk(name) || statusHome(name) || folder.endsWith("/accounts")) inside += id to name }
        for ((id, name) in inside) when {
            statusHome(name) -> gather(context, tree, id, 0, seen, into)
            depth < 5 -> walk(context, tree, id, depth + 1, seen, pools, into)
        }
    }

    /** نتيجة النظر في محتوى الملفات المجهولة، فلا نعيده كل ثانيتين. */
    private val sniffed = ConcurrentHashMap<Uri, Kind>()

    private fun sniff(context: Context, file: Uri): Kind = sniffed.getOrPut(file) {
        runCatching {
            context.contentResolver.openInputStream(file)?.use { input ->
                val head = ByteArray(16)
                val n = input.read(head)
                statusKind(head.copyOf(maxOf(n, 0)))
            }
        }.getOrNull() ?: Kind.FILE
    }

    /** يقرأ مجلدًا واحدًا. تعذّر مجلد لا يضيّع ما وُجد في غيره. يعيد false إن لم يكن موجودًا. */
    private fun read(context: Context, tree: Uri, folder: String, into: MutableList<Status>?, onFolder: (id: String, name: String) -> Unit): Boolean = runCatching {
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_SIZE,
        )
        // سؤال عن المجلد نفسه أولًا: قائمة فارغة قد تعني أنه غير موجود.
        context.contentResolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, folder), columns, null, null, null)?.use { if (!it.moveToFirst()) return@runCatching false } ?: return@runCatching false
        context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder), columns, null, null, null).let { it ?: return@runCatching false }.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val mime = c.getString(2).orEmpty()
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    onFolder(id, name)
                } else if (into != null && name != ".nomedia" && (c.isNull(4) || c.getLong(4) > 0)) {
                    // بعض الهواتف تعطي نوعًا عامًا، فنرجع إلى لاحقة الاسم، ثم إلى محتوى الملف.
                    val plain = mime.startsWith("video/") || mime.startsWith("image/")
                    val kind = kindOf(extOf(name)).takeIf { plain || it != Kind.FILE } ?: if (statusSettled(c.getLong(3), System.currentTimeMillis())) sniff(context, DocumentsContract.buildDocumentUriUsingTree(tree, id)) else Kind.FILE
                    val video = mime.startsWith("video/") || kind == Kind.VIDEO
                    if (video || mime.startsWith("image/") || kind == Kind.IMAGE) into += Status(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, video, c.getLong(3), c.getLong(4))
                }
            }
        }
        true
    }.getOrDefault(false)

    /**
     * فحص يرسله المستخدم حين لا تظهر حالة شاهدها: أين كتب واتساب خلال الساعة الأخيرة، وبأي نوع وحجم.
     * بلا أسماء الملفات ولا محتواها.
     */
    fun report(context: Context): String = buildString {
        val now = System.currentTimeMillis()
        appendLine("statuses sdk=${android.os.Build.VERSION.SDK_INT} ${android.os.Build.MANUFACTURER} installed=${installed(context)} missing=${missing(context)}")
        val kept = context.dalw.statuses.list()
        val live = list(context).items.map { it.name }.toSet()
        appendLine("caught=${kept.size} already deleted by WhatsApp=${kept.count { it.name !in live }}")
        for (app in installed(context)) appendLine("$app ${runCatching { context.packageManager.getPackageInfo(app, 0).versionName }.getOrNull()}")
        for (grant in grants(context)) {
            val root = DocumentsContract.getTreeDocumentId(grant.uri)
            val shown = scan(context, grant.uri).items
            appendLine("GRANT $root shown=${shown.size} videos=${shown.count { it.video }} streaming=${shown.filter { it.part < 100 }.map { it.part }}")
            inspect(context, grant.uri, root, 0, now, this)
        }
    }

    private fun inspect(context: Context, tree: Uri, folder: String, depth: Int, now: Long, out: StringBuilder) {
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_SIZE,
        )
        val inside = ArrayList<String>()
        val lines = ArrayList<Pair<Long, String>>()
        var files = 0
        val state = runCatching {
            context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder), columns, null, null, null).use { c ->
                if (c == null) return@runCatching "null"
                while (c.moveToNext()) {
                    if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                        inside += c.getString(0)
                        continue
                    }
                    files++
                    val age = (now - c.getLong(3)) / 60_000
                    if (age > 60 && !statusHome(folder)) continue
                    val name = c.getString(1).orEmpty()
                    val head = runCatching {
                        context.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)))?.use { ByteArray(12).also { b -> it.read(b) } }
                    }.getOrNull()
                    // الحروف والأرقام تُخفى، ويبقى شكل الاسم ولاحقته.
                    val shape = name.substringBefore('.').length.toString() + (if ('.' in name) "." + name.substringAfter('.').take(20) else "")
                    lines += age to "  ${age}m ${c.getLong(4) / 1024}KB $shape ${c.getString(2)} ${head?.joinToString("") { "%02x".format(it) }}"
                }
                "ok"
            }
        }.getOrElse { it.javaClass.simpleName }
        if (state != "ok" || lines.isNotEmpty() || statusHome(folder) || depth < 3) out.appendLine("${folder.substringAfter("media/")} [$state] dirs=${inside.size} files=$files")
        lines.sortedBy { it.first }.take(25).forEach { out.appendLine(it.second) }
        if (depth < 7) for (id in inside) inspect(context, tree, id, depth + 1, now, out)
    }

    /** نسخة في مجلد التنزيلات، لأن واتساب يحذف الحالة بعد يوم. */
    fun save(context: Context, storage: Storage, status: Status): File {
        // ملف لكل عملية: قد يحفظ المستخدم أكثر من حالة في اللحظة نفسها.
        val temp = File.createTempFile("status", null, context.cacheDir)
        try {
            // حذفه واتساب للتو؟ عندنا نسخته المؤقتة.
            val input: InputStream = try {
                context.contentResolver.openInputStream(status.uri)
            } catch (_: IOException) {
                context.dalw.statuses.list().firstOrNull { it.name == status.name }?.let { context.contentResolver.openInputStream(it.uri) }
            } ?: throw IOException("gone")
            input.use { from -> temp.outputStream().use { to -> from.copyTo(to) } }
            // اسم يُفهم في المعرض بدل رمز واتساب الطويل.
            val ext = extOf(status.name).takeIf { kindOf(it) != Kind.FILE } ?: if (status.video) "mp4" else "jpg"
            val time = java.text.SimpleDateFormat("yyyy-MM-dd HH-mm", java.util.Locale.US).format(java.util.Date(if (status.at > 0) status.at else System.currentTimeMillis()))
            val name = "${context.getString(R.string.status_one)} $time.$ext"
            return storage.publish(temp, name).also { storage.announce(listOf(it)) }
        } finally {
            temp.delete()
        }
    }
}
