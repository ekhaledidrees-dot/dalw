// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.core

import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

val lenient = Json { ignoreUnknownKeys = true; isLenient = true }

fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
fun JsonObject.num(key: String): Double? = str(key)?.toDoubleOrNull()
fun JsonObject.int(key: String): Int = num(key)?.toInt() ?: 0
fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
fun JsonObject.arr(key: String): List<JsonElement> = (this[key] as? JsonArray).orEmpty()

/** صيغة واحدة كما يصفها yt-dlp. غياب الترميز يعني «غير معروف»، والقيمة none تعني «غير موجود». */
class Fmt(o: JsonObject, duration: Double) {
    val id = o.str("format_id") ?: ""
    val url = o.str("url") ?: ""
    val ext = o.str("ext") ?: "mp4"
    private val vcodec = o.str("vcodec")
    private val acodec = o.str("acodec")
    private val protocol = o.str("protocol") ?: "https"
    val storyboard = protocol == "mhtml" || ext == "mhtml"
    val hasVideo = !storyboard && vcodec != "none" && (vcodec != null || kindOf(ext) == Kind.VIDEO)
    val hasAudio = !storyboard && acodec != "none"
    private val w = o.int("width")
    private val h = o.int("height")

    /** الضلع الأقصر: فيديو طولي 1080×1920 هو 1080p. */
    val res = if (w > 0 && h > 0) minOf(w, h) else maxOf(w, h)
    val tbr = o.num("tbr") ?: ((o.num("vbr") ?: 0.0) + (o.num("abr") ?: 0.0))
    val h264 = vcodec != null && (vcodec.startsWith("avc") || vcodec.startsWith("h264"))
    val codec = when {
        h264 -> Codec.H264
        vcodec == null -> null
        vcodec.startsWith("vp9") || vcodec.startsWith("vp09") -> Codec.VP9
        vcodec.startsWith("av01") -> Codec.AV1
        else -> null
    }
    val aac = acodec != null && (acodec.startsWith("mp4a") || acodec.startsWith("aac"))
    val size: Long = (o.num("filesize") ?: o.num("filesize_approx") ?: (tbr * duration * 125)).toLong()
    val exact = o.num("filesize") != null
    val headers: Map<String, String> =
        o.obj("http_headers")?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }?.toMap().orEmpty()

    /** يصلح لمقسّمنا: ملف واحد برابط مباشر، بلا كعكات خاصة بالصيغة. */
    val plain = (protocol == "https" || protocol == "http") && o["fragments"] !is JsonArray && o.str("cookies") == null && url.startsWith("http")
    val drm = o.str("has_drm") == "true"
    val hdr = (o.str("dynamic_range") ?: "SDR") != "SDR"
    private val language = o.num("language_preference") ?: -1.0
    private val preference = o.num("preference") ?: 0.0
    private val note = o.str("format_note")?.lowercase() ?: ""

    /** الأولوية: بلا علامة مائية، ثم ما يشغّله كل هاتف، ثم ما يمكن تقسيمه، ثم الأوضح. */
    val videoScore
        get() = (if (preference < 0 || "watermark" in note) -1000.0 else 0.0) + (if (hdr) -200 else 0) +
            // ترميز غير مذكور لملف mp4 مباشر هو H.264 في الغالب.
            (if (res > 1080) 0 else if (h264) 100 else if (vcodec == null && ext == "mp4") 90 else 0) + (if (plain) 40 else 0) + (if (ext == "mp4") 20 else 0) + tbr / 100_000

    val audioScore
        get() = language * 1000 + (if ("drc" in id || "drc" in note) -300 else 0) + (if (aac) 100 else 0) +
            (if (plain) 40 else 0) + tbr / 1000
}

/** الحجم المحسوب من المعدل المعلن قد يبعد كثيرًا عن الحقيقي، فيُعرض بعلامة تقريب. */
data class Quality(val res: Int, val size: Long, val exact: Boolean = false)

enum class Codec { H264, VP9, AV1 }

data class Sub(val lang: String, val url: String, val auto: Boolean)

class Choice(val parts: List<Fmt>, val ext: String) {
    val size get() = if (parts.all { it.size > 0 }) parts.sumOf { it.size } else 0
    val exact get() = parts.all { it.exact }
    val selector get() = parts.joinToString("+") { it.id }
    val plain get() = parts.all { it.plain }
}

class MediaInfo(val raw: JsonObject) {
    val url = raw.str("webpage_url") ?: raw.str("original_url") ?: raw.str("url") ?: ""
    val title = raw.str("title") ?: raw.str("id") ?: ""
    val duration = raw.num("duration") ?: 0.0
    val thumb = raw.str("thumbnail") ?: raw.arr("thumbnails").lastOrNull()?.let { (it as? JsonObject)?.str("url") }
    val live = raw.str("live_status") == "is_live" || raw.str("is_live") == "true"
    private val all = raw.arr("formats").filterIsInstance<JsonObject>()
        .ifEmpty { if (raw.str("url") != null && raw.str("format_id") != null) listOf(raw) else emptyList() }
        .map { Fmt(it, duration) }.filter { !it.storyboard && it.id.isNotEmpty() }
    val formats = all.filter { !it.drm }
    val drm = all.isNotEmpty() && formats.isEmpty()

    val qualities: List<Quality> by lazy { qualities(emptySet()) }

    fun qualities(small: Set<Codec>): List<Quality> {
        val res = formats.filter { it.hasVideo }.map { it.res }.distinct().sortedDescending()
        return res.filter { it >= 240 }.ifEmpty { res.take(1) }.map { r -> video(r, small).let { Quality(r, it?.size ?: 0, it?.exact == true) } }
    }
    val audioSize by lazy { audio()?.size ?: 0 }
    val hasAudio get() = audio() != null

    val subs: List<Sub> by lazy {
        fun read(key: String, auto: Boolean) = raw.obj(key)?.mapNotNull { (lang, list) ->
            val options = (list as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
            val pick = options.firstOrNull { it.str("ext") == "vtt" } ?: options.firstOrNull { it.str("ext") == "srt" }
            pick?.str("url")?.takeIf { it.startsWith("http") }?.let { Sub(lang, it, auto) }
        }.orEmpty()
        val manual = read("subtitles", false).filter { it.lang != "live_chat" }
        val auto = read("automatic_captions", true).filter { a -> a.lang in setOf("ar", "en") && manual.none { it.lang == a.lang } }
        (manual + auto).sortedBy { if (it.lang.startsWith("ar")) 0 else if (it.lang.startsWith("en")) 1 else 2 }
    }

    /** أفضل فيديو لا يتجاوز الجودة المطلوبة. الصفر يعني الأعلى. */
    fun video(res: Int, small: Set<Codec> = emptySet()): Choice? {
        val videos = formats.filter { it.hasVideo }
        if (videos.isEmpty()) return null
        val want = videos.map { it.res }.filter { res <= 0 || it <= res }.maxOrNull() ?: videos.minOf { it.res }
        val here = videos.filter { it.res == want }
        var v = here.maxBy { it.videoScore }
        if (small.isNotEmpty()) {
            // أصغر ملف يشغّله هذا الهاتف، دون نزول في الدقة ولا قبول علامة مائية أو HDR.
            here.filter { it.codec in small && (it.ext == "mp4" || v.ext != "mp4") && it.plain && it.size > 0 && !it.hdr && it.videoScore > -100 }.minByOrNull { it.size }
                ?.let { if (v.size <= 0 || it.size < v.size) v = it }
        }
        if (v.hasAudio) return Choice(listOf(v), if (v.plain) v.ext else "mp4")
        val a = formats.filter { it.hasAudio && !it.hasVideo }.maxByOrNull { it.audioScore } ?: return Choice(listOf(v), v.ext)
        return Choice(listOf(v, a), if (v.ext == "mp4" && (a.aac || a.ext == "m4a")) "mp4" else "mkv")
    }

    fun audio(): Choice? {
        val a = formats.filter { it.hasAudio && !it.hasVideo }.maxByOrNull { it.audioScore }
            ?: formats.filter { it.hasAudio }.minByOrNull { it.res * 10_000.0 + it.tbr } ?: return null
        return Choice(listOf(a), if (a.hasVideo) "m4a" else a.ext)
    }
}

/** عنصر من قائمة تشغيل، أو فيديو من منشور فيه عدة فيديوهات حين يكون [pick] أكبر من صفر. */
data class Entry(
    val url: String,
    val title: String,
    val thumb: String?,
    val duration: Int,
    val pick: Int = 0,
    /** ملفات المنشور المباشرة حين تُعرف من القائمة نفسها. */
    val direct: List<Attachment> = emptyList(),
    /** محتوى المنشور لا يُعرف إلا بفتحه وقت التنزيل. */
    val later: Boolean = false,
)

sealed interface Extracted {
    class One(val info: MediaInfo) : Extracted
    class Many(val title: String, val entries: List<Entry>) : Extracted
}

fun parseExtract(text: String): Extracted? {
    val root = runCatching { lenient.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
    fun one(o: JsonObject) = MediaInfo(o).takeIf { it.formats.isNotEmpty() || it.drm }?.let { Extracted.One(it) }
    if (root.str("_type") != "playlist") return one(root)
    val flat = ArrayList<JsonObject>()
    fun walk(o: JsonObject) {
        o.arr("entries").filterIsInstance<JsonObject>().forEach { if (it.str("_type") == "playlist") walk(it) else flat += it }
    }
    walk(root)
    if (flat.size == 1 && flat[0].arr("formats").isNotEmpty()) return one(flat[0])
    val entries = flat.mapNotNull { e ->
        val full = e.arr("formats").isNotEmpty()
        val url = (if (full) e.str("webpage_url") else e.str("url") ?: e.str("webpage_url")) ?: return@mapNotNull null
        val thumb = e.str("thumbnail") ?: e.arr("thumbnails").firstOrNull()?.let { (it as? JsonObject)?.str("url") }
        Entry(url, e.str("title") ?: url, thumb, e.int("duration"))
    }
    if (entries.isEmpty()) return null
    // منشور فيه عدة فيديوهات يعطي رابط الصفحة نفسه لكلها، ورقم العنصر يميّزها عند التنزيل.
    val shared = entries.size > 1 && entries.distinctBy { it.url }.size < entries.size
    return Extracted.Many(root.str("title") ?: "", if (shared) entries.mapIndexed { i, e -> e.copy(pick = i + 1) } else entries)
}

data class Pic(
    val url: String,
    val name: String,
    val ext: String,
    val preview: String?,
    val index: Int,
    val referer: String? = null,
) {
    val kind get() = kindOf(ext)
}

/** مجموعة وسائط. [direct] يعني أن روابطها تُنزّل مباشرة، وإلا ينزّلها محرك الصور. */
class Album(val title: String, val pics: List<Pic>, val direct: Boolean)

/** مخرجات gallery-dl -j قائمة رسائل: الرقم 3 ملف، و-1 خطأ. */
fun parseGallery(text: String): Pair<Album?, String?> {
    val list = runCatching { lenient.parseToJsonElement(text) as? JsonArray }.getOrNull() ?: return null to null
    var title = ""
    var error: String? = null
    val pics = ArrayList<Pic>()
    for (row in list.filterIsInstance<JsonArray>()) {
        val meta = row.lastOrNull() as? JsonObject ?: continue
        when ((row[0] as? JsonPrimitive)?.contentOrNull) {
            "3" -> {
                val url = (row[1] as? JsonPrimitive)?.contentOrNull ?: continue
                if (title.isEmpty()) title = listOf("title", "content", "description", "caption", "text").firstNotNullOfOrNull { meta.str(it) } ?: ""
                val ext = (meta.str("extension") ?: extOfUrl(url)).ifEmpty { if (url.startsWith("ytdl:")) "mp4" else "jpg" }
                val video = kindOf(ext) == Kind.VIDEO || url.startsWith("ytdl:")
                val preview = if (video) meta.str("display_url") ?: meta.str("thumbnail") ?: meta.str("preview") else small(url)
                pics += Pic(url, meta.str("filename") ?: "", ext, preview?.takeIf { it.startsWith("http") }, pics.size + 1)
            }
            "-1" -> error = "${meta.str("error")}: ${meta.str("message")}"
        }
    }
    return (if (pics.isEmpty()) null else Album(title.trim().lineSequence().first(), pics, false)) to error
}

/** نسخة مصغرة للمعاينة توفّر البيانات. */
fun small(url: String): String = when {
    "pbs.twimg.com" in url -> url.replace(Regex("name=\\w+"), "name=small")
    "i.pinimg.com/originals/" in url -> url.replace("/originals/", "/236x/")
    else -> url
}

fun troubleOf(log: String): Trouble {
    // تحذيرات yt-dlp تذكر تسجيل الدخول والمهلات حتى حين يكون العطل غيرها، فنحكم على أسطر الخطأ إن وُجدت.
    val errors = log.lineSequence().filter { it.startsWith("ERROR") || "[error]" in it }.joinToString("\n")
    val t = errors.ifEmpty { log }.lowercase()
    fun has(vararg words: String) = words.any { it in t }
    return when {
        has("no space left", "enospc") -> Trouble.SPACE
        has("drm protected", "drm-protected", "has drm") -> Trouble.DRM
        has(
            "unable to resolve host", "failed to resolve", "name resolution", "no address associated", "network is unreachable", "connection refused",
            "timed out", "timeout", "connection reset", "failed to connect", "getaddrinfo", "connectionerror", "unexpected end of stream",
            "connection abort", "remote end closed", "software caused",
        ) -> Trouble.NETWORK
        // رسالة «لست روبوتًا» تنصح بالكعكات وتذكر تسجيل الدخول، وهي رفض مؤقت لا محتوى خاص؛ لذلك تُفحص أولًا.
        has("not a bot", "too many requests", "http error 429", "http 429", "'429", "rate-limit", "rate limit", "blocked by network", "blocked", "http error 403", "http 403") -> Trouble.BLOCKED
        has("login page", "log in", "login", "logged-in", "logged in", "authrequired", "private video", "http 401", "error 401", "'401", "members-only", "confirm your age", "only available for registered") -> Trouble.LOGIN
        has("no video could be found", "unsupported url", "no suitable extractor", "nosuitableextractor", "no video formats", "no media") -> Trouble.UNSUPPORTED
        has("404", "410", "not found", "has been removed", "unavailable", "does not exist", "deleted", "not available", "no longer available") -> Trouble.GONE
        else -> Trouble.UNKNOWN
    }
}

private val FILES = setOf("pdf", "zip", "rar", "7z", "apk", "epub", "docx", "xlsx", "pptx", "doc", "xls", "ppt", "iso", "exe", "srt")
private val META = Regex("<meta\\s[^>]*>", RegexOption.IGNORE_CASE)
private val MEDIA_TAG = Regex("<(?:video|source|audio)\\s[^>]*>", RegexOption.IGNORE_CASE)
private val A_TAG = Regex("<a\\s[^>]*>", RegexOption.IGNORE_CASE)
private val IMG_TAG = Regex("<img\\s[^>]*>", RegexOption.IGNORE_CASE)
private val TITLE_TAG = Regex("<title[^>]*>([^<]*)", RegexOption.IGNORE_CASE)

private fun attr(tag: String, name: String): String? =
    Regex("\\s$name\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }

/** بحث أخير في الصفحة نفسها: وسوم المشاركة وعناصر الفيديو والصور وروابط الملفات. */
fun scanPage(html: String, page: String): Album? {
    val base = runCatching { URI(page) }.getOrNull() ?: return null
    val found = LinkedHashMap<String, String>()
    fun add(raw: String?, fallback: String) {
        val u = raw?.trim()?.replace("&amp;", "&")?.replace(" ", "%20") ?: return
        if (u.isEmpty() || u.startsWith("data:") || u.startsWith("blob:")) return
        val full = runCatching { base.resolve(u).toString() }.getOrNull()?.takeIf { it.startsWith("http") } ?: return
        val ext = extOfUrl(full).takeIf { it in FILES || kindOf(it) != Kind.FILE } ?: fallback
        if (ext.isNotEmpty() && ext != "svg") found.putIfAbsent(full, ext)
    }
    val metas = META.findAll(html).map { it.value }.toList()
    fun meta(vararg names: String) =
        metas.filter { m -> (attr(m, "property") ?: attr(m, "name"))?.lowercase() in names }.mapNotNull { attr(it, "content") }
    // عنوان og:video قد يكون صفحة مشغّل لا ملفًا، فنأخذ ما له لاحقة فيديو فقط.
    meta("og:video", "og:video:url", "og:video:secure_url", "twitter:player:stream").filter { kindOf(extOfUrl(it)) == Kind.VIDEO }.forEach { add(it, "mp4") }
    MEDIA_TAG.findAll(html).forEach { m -> add(attr(m.value, "src"), if (m.value.startsWith("<audio", true)) "mp3" else "mp4") }
    A_TAG.findAll(html).forEach { m -> add(attr(m.value, "href"), "") }
    meta("og:image", "og:image:url", "og:image:secure_url", "twitter:image").forEach { add(it, "jpg") }
    IMG_TAG.findAll(html).forEach { m ->
        val width = attr(m.value, "width")?.toIntOrNull()
        if (width == null || width >= 200) add(attr(m.value, "data-src") ?: attr(m.value, "src"), "jpg")
    }
    if (found.isEmpty()) return null
    val title = meta("og:title").firstOrNull() ?: TITLE_TAG.find(html)?.groupValues?.get(1)?.trim() ?: ""
    val pics = found.entries.take(120).mapIndexed { i, (u, e) ->
        Pic(u, nameFrom(u, null, null).substringBeforeLast('.'), e, u.takeIf { kindOf(e) == Kind.IMAGE }, i + 1, page)
    }
    return Album(unescape(title), pics, true)
}

private fun unescape(s: String) =
    s.replace("&quot;", "\"").replace("&#39;", "'").replace("&#039;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
