// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.core

import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.putJsonArray
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.ByteString.Companion.encodeUtf8

/*
 * حسابات وقنوات ومنشورات لا تعطيها المحركات بلا تسجيل دخول، فنقرأ صفحاتها العامة.
 * هذه صفحات داخلية تتغير، وكل موقع معزول هنا ليسهل إصلاحه.
 */

class Attachment(val url: String, val video: Boolean, val preview: String? = null)

/** منشور في قائمة. [media] فارغة حين لا تُعرف إلا بفتح المنشور وحده. */
class Post(val url: String, val title: String, val thumb: String?, val media: List<Attachment> = emptyList())

sealed interface Profile {
    val name: String

    data class Instagram(override val name: String) : Profile
    data class X(override val name: String) : Profile

    /** قناة، أو رسالة واحدة منها حين [message] أكبر من صفر. */
    data class Telegram(override val name: String, val message: Long = 0) : Profile
}

private val NOT_INSTAGRAM = setOf("p", "reel", "reels", "stories", "explore", "accounts", "tv", "direct", "share", "about", "legal")
private val NOT_X = setOf("home", "search", "explore", "i", "hashtag", "settings", "messages", "notifications", "intent", "share", "login", "signup", "compose", "tos", "privacy")

private fun parts(url: String): Pair<String, List<String>>? {
    val u = runCatching { URI(url.trim()) }.getOrNull() ?: return null
    val host = u.host?.lowercase()?.removePrefix("www.")?.removePrefix("mobile.")?.removePrefix("m.") ?: return null
    return host to (u.path ?: "").split('/').filter { it.isNotEmpty() }
}

fun profileOf(url: String): Profile? {
    val (host, path) = parts(url) ?: return null
    val first = path.firstOrNull() ?: return null
    return when (host) {
        "instagram.com" -> Profile.Instagram(first).takeIf {
            first.lowercase() !in NOT_INSTAGRAM && first.matches(Regex("[A-Za-z0-9._]{1,30}")) && (path.size == 1 || path.size == 2 && path[1] == "reels")
        }
        "x.com", "twitter.com" -> Profile.X(first).takeIf {
            first.lowercase() !in NOT_X && first.matches(Regex("[A-Za-z0-9_]{1,15}")) && (path.size == 1 || path.size == 2 && path[1] == "media")
        }
        "t.me", "telegram.me" -> {
            val rest = if (first == "s") path.drop(1) else path
            val name = rest.firstOrNull()?.takeIf { it.matches(Regex("[A-Za-z][A-Za-z0-9_]{3,31}")) && it != "joinchat" }
            when {
                name == null || rest.size > 2 -> null
                rest.size == 1 -> Profile.Telegram(name)
                else -> rest[1].toLongOrNull()?.let { Profile.Telegram(name, it) }
            }
        }
        else -> null
    }
}

/** رابط قناة يوتيوب العارية يعطي تبويباتها لا فيديوهاتها. */
fun channelVideos(url: String): String {
    val (host, path) = parts(url) ?: return url
    if (host != "youtube.com" || path.isEmpty()) return url
    val bare = path.size == 1 && path[0].startsWith("@") || path.size == 2 && path[0] in setOf("channel", "c", "user")
    return if (bare) url.substringBefore('?').trimEnd('/') + "/videos" else url
}

/** منشور فيسبوك قد يحمل صورًا. روابط المقاطع الصريحة ليست منها. */
fun isFacebookPost(url: String): Boolean {
    val (host, path) = parts(url) ?: return false
    if (host != "facebook.com" || path.isEmpty()) return false
    return "posts" in path || "photos" in path || "permalink" in path || path[0] in setOf("permalink.php", "story.php", "photo", "photo.php") ||
        // زر المشاركة في تطبيق فيسبوك يعطي share/p أو share وحدها.
        path[0] == "share" && path.size >= 2 && path[1] !in setOf("v", "r", "g") ||
        path.take(2) == listOf("media", "set") || "set=pcb." in url
}

/** رقم الصورة في رابط يدل على صورة بعينها. */
fun facebookPhotoId(url: String): String? {
    val (_, path) = parts(url) ?: return null
    Regex("[?&]fbid=(\\d+)").find(url)?.let { return it.groupValues[1] }
    return if ("photos" in path) path.lastOrNull { it.length > 5 && it.all(Char::isDigit) } else null
}

// ---------- قراءة JSON داخل الصفحات ----------

private val socialJson = Json { isLenient = true; ignoreUnknownKeys = true }

private fun parse(text: String): JsonElement? = runCatching { socialJson.parseToJsonElement(text) }.getOrNull()

private operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)
private val JsonElement?.text: String? get() = (this as? JsonPrimitive)?.contentOrNull
private val JsonElement?.items: List<JsonElement> get() = (this as? JsonArray) ?: emptyList()

private fun JsonElement.objects(): Sequence<JsonObject> = sequence {
    val pending = ArrayDeque<JsonElement>()
    pending.add(this@objects)
    while (pending.isNotEmpty()) {
        when (val e = pending.removeFirst()) {
            is JsonObject -> {
                yield(e)
                pending.addAll(0, e.values.filter { it !is JsonPrimitive })
            }
            is JsonArray -> pending.addAll(0, e.filter { it !is JsonPrimitive })
            else -> Unit
        }
    }
}

/** كتل `<script type="application/json">`. بحث نصي: التعبيرات النمطية تفيض على صفحات بهذا الحجم. */
internal fun jsonBlocks(html: String, marker: String): Sequence<JsonElement> = sequence {
    var at = 0
    while (true) {
        val tag = html.indexOf("<script type=\"application/json\"", at)
        if (tag < 0) return@sequence
        val start = html.indexOf('>', tag) + 1
        val end = html.indexOf("</script>", start)
        if (start <= 0 || end < 0) return@sequence
        at = end
        val body = html.substring(start, end)
        if (marker in body) parse(body)?.let { yield(it) }
    }
}

private fun headline(text: String?, fallback: String) =
    text?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }?.take(80) ?: fallback

// ---------- إنستغرام ----------

private fun instagramMedia(o: JsonElement): Attachment? {
    val image = o["image_versions2"]["candidates"].items.firstOrNull()["url"].text ?: o["display_uri"].text
    val video = o["video_versions"].items.firstOrNull()["url"].text
    return when {
        video != null -> Attachment(video, true, image)
        image != null -> Attachment(image, false, o["display_uri"].text ?: image)
        else -> null
    }
}

/** صفحة المنشور العامة: كل صوره وفيديوهاته بدقتها الكاملة. */
fun parseInstagramPost(html: String, code: String): Post? {
    val post = jsonBlocks(html, "xig_polaris_media").flatMap { it.objects() }
        .mapNotNull { it["xig_polaris_media"]["if_not_gated_logged_out"] as? JsonObject }
        .firstOrNull() ?: return null
    val media = post["carousel_media"].items.ifEmpty { listOf(post) }.mapNotNull(::instagramMedia)
    if (media.isEmpty()) return null
    val title = headline(post["caption"]["text"].text, "instagram $code")
    return Post("https://www.instagram.com/p/$code/", title, post["display_uri"].text ?: media[0].preview, media)
}

private class Timeline(val posts: List<Post>, val next: String?, val userId: String?)

private fun timeline(holder: JsonObject): Timeline {
    val line = holder["polaris_ordered_timeline_connection"]
    val posts = line["edges"].items.mapNotNull { edge ->
        val node = edge["node"]
        val code = node["code"].text ?: return@mapNotNull null
        Post("https://www.instagram.com/p/$code/", headline(node["caption"]["text"].text, code), node["display_uri"].text)
    }
    val page = line["page_info"]
    val next = page["end_cursor"].text?.takeIf { (page["has_next_page"] as? JsonPrimitive)?.booleanOrNull == true }
    return Timeline(posts, next, holder["id"].text)
}

// ---------- إكس ----------

fun parseFxTwitter(json: String): Pair<List<Post>, String?> {
    val root = parse(json) ?: return emptyList<Post>() to null
    val posts = root["results"].items.mapNotNull { t ->
        val photos = t["media"]["photos"].items.mapNotNull { p -> p["url"].text?.let { Attachment(it, false, it.substringBefore('?') + "?name=small") } }
        val videos = t["media"]["videos"].items.mapNotNull { v -> v["url"].text?.let { Attachment(it, true, v["thumbnail_url"].text) } }
        val media = photos + videos
        val url = t["url"].text
        if (media.isEmpty() || url == null) null else Post(url, headline(t["text"].text, url.substringAfterLast('/')), media[0].preview, media)
    }
    return posts to root["cursor"]["bottom"].text
}

/** صفحة التضمين الرسمية: نحو عشرين منشورًا فقط. */
fun parseSyndication(html: String): List<Post> {
    val tag = html.indexOf("id=\"__NEXT_DATA__\"")
    if (tag < 0) return emptyList()
    val start = html.indexOf('>', tag) + 1
    val data = parse(html.substring(start, html.indexOf("</script>", start).coerceAtLeast(start))) ?: return emptyList()
    return data["props"]["pageProps"]["timeline"]["entries"].items.mapNotNull { e ->
        val tweet = e["content"]["tweet"]
        val path = tweet["permalink"].text ?: return@mapNotNull null
        val media = tweet["extended_entities"]["media"].items.mapNotNull { m ->
            val image = m["media_url_https"].text
            val video = m["video_info"]["variants"].items.filter { it["content_type"].text == "video/mp4" }
                .maxByOrNull { (it["bitrate"] as? JsonPrimitive)?.intOrNull ?: 0 }["url"].text
            when {
                video != null -> Attachment(video, true, image)
                image != null -> Attachment("$image?name=orig", false, "$image?name=small")
                else -> null
            }
        }
        if (media.isEmpty()) null else Post("https://x.com$path", headline(tweet["full_text"].text ?: tweet["text"].text, path.substringAfterLast('/')), media[0].preview, media)
    }
}

// ---------- تلغرام ----------

private val BACKGROUND = Regex("background-image:url\\('([^']+)'\\)")

private fun unescape(s: String) = s.replace("&amp;", "&").replace("&#39;", "'").replace("&#33;", "!").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">")

/** صفحة المعاينة العامة للقناة. تعيد المنشورات من الأحدث، ورقم الصفحة الأقدم. */
fun parseTelegram(html: String): Pair<List<Post>, Long?> {
    val blocks = html.split("tgme_widget_message_wrap").drop(1)
    val posts = blocks.mapNotNull { block ->
        val id = Regex("data-post=\"([^\"]+)\"").find(block)?.groupValues?.get(1) ?: return@mapNotNull null
        fun styled(cls: String): List<String> = block.split("<").filter { cls in it }.mapNotNull { BACKGROUND.find(it)?.groupValues?.get(1) }
        val photos = styled("tgme_widget_message_photo_wrap").map { Attachment(it, false, it) }
        val covers = styled("tgme_widget_message_video_thumb")
        val videos = Regex("<video[^>]*\\ssrc=\"([^\"]+)\"").findAll(block).map { unescape(it.groupValues[1]) }.distinct()
            .mapIndexed { i, v -> Attachment(v, true, covers.getOrNull(i)) }.toList()
        val media = photos + videos
        if (media.isEmpty()) return@mapNotNull null
        val words = Regex("tgme_widget_message_text[^>]*>(.*?)</div>", RegexOption.DOT_MATCHES_ALL).find(block)?.groupValues?.get(1)
            ?.replace("<br/>", "\n")?.replace(Regex("<[^>]+>"), "")
        Post("https://t.me/$id", headline(words?.let(::unescape), id.replace('/', ' ')), media[0].preview, media)
    }
    val older = Regex("data-before=\"(\\d+)\"").find(html)?.groupValues?.get(1)?.toLongOrNull()
    return posts.asReversed() to older
}

// ---------- فيسبوك ----------

fun facebookSetId(url: String): String? {
    val text = runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
    return listOf("set=pcb\\.(\\d+)", "/posts/(\\d+)", "story_fbid=(\\d+)", "/permalink/(\\d+)").firstNotNullOfOrNull { Regex(it).find(text)?.groupValues?.get(1) }
}

/** صور الألبوم: رقم كل صورة ورابطها بحجم العرض. */
fun parseFacebookSet(html: String): List<Pair<String, String>> =
    jsonBlocks(html, "\"album\"").flatMap { it.objects() }
        .flatMap { it["album"]["media"]["edges"].items.asSequence() }
        .mapNotNull { e -> (e["node"]["id"].text ?: return@mapNotNull null) to (e["node"]["image"]["uri"].text ?: return@mapNotNull null) }
        .distinctBy { it.first }.toList()

fun parseFacebookPhoto(html: String, id: String): String? =
    jsonBlocks(html, id).flatMap { it.objects() }
        .filter { it["id"].text == id }
        .mapNotNull { o -> listOf("image", "viewer_image", "photo_image").mapNotNull { k -> (o[k] as? JsonObject)?.takeIf { it["uri"].text != null } }.firstOrNull() }
        .maxByOrNull { (it["width"] as? JsonPrimitive)?.intOrNull ?: 0 }["uri"].text

/** منشور كما في صفحته. [total] عدد مرفقاته، و[media] ما تعرضه الصفحة منها، و[photo] رقم صورة وحيدة تعرضها الصفحة مصغّرة. */
class FacebookPost(val title: String, val media: List<Attachment>, val total: Int, val set: String?, val photo: String? = null)

private val FACEBOOK_VIDEO = listOf("browser_native_hd_url", "playable_url_quality_hd", "browser_native_sd_url", "playable_url")

/** صفحة المنشور تحمل معه منشورات غيره، فلا نقرأ إلا مرفقات صاحب الصفحة. */
fun parseFacebookPost(html: String): FacebookPost? {
    val node = jsonBlocks(html, "\"node_v2\"").flatMap { it.objects() }.firstNotNullOfOrNull { it["node_v2"] as? JsonObject } ?: return null
    val holders = node["attachments"].items.mapNotNull { it["styles"]["attachment"] }
    val albums = holders.mapNotNull { h -> h["all_subattachments"]?.takeIf { it["nodes"].items.isNotEmpty() } }
    val media = holders.flatMap { h -> h["all_subattachments"]["nodes"].items.mapNotNull { it["media"] }.ifEmpty { listOfNotNull(h["media"]) } }
    val found = media.mapNotNull { m ->
        val small = m["image"]["uri"].text ?: m["photo_image"]["uri"].text
        val video = if (m["__typename"].text == "Video") m.objects().firstNotNullOfOrNull { o -> FACEBOOK_VIDEO.firstNotNullOfOrNull { o[it].text } } else null
        val photo = m["viewer_image"]["uri"].text ?: m["photo_image"]["uri"].text ?: small
        when {
            video != null -> Attachment(video, true, small)
            m["__typename"].text == "Photo" && photo != null -> Attachment(photo, false, small ?: photo)
            else -> null
        }
    }.distinctBy { it.url }
    if (found.isEmpty()) return null
    val words = node.objects().firstNotNullOfOrNull { (it["message"] as? JsonObject)?.get("text").text }
    val total = albums.sumOf { (it["count"] as? JsonPrimitive)?.intOrNull ?: 0 }
    return FacebookPost(headline(words, ""), found, total, Regex("\"mediaset_token\":\"pcb\\.(\\d+)").find(html)?.groupValues?.get(1),
        media.singleOrNull()?.takeIf { it["__typename"].text == "Photo" && it["viewer_image"]["uri"].text == null }?.get("id").text)
}

/** رابط المنشور الأصلي من صفحة تضمينه. */
fun parseFacebookEmbed(html: String): String? =
    Regex("https://www\\.facebook\\.com/([\\w.-]+)/posts/(pfbid\\w+|\\d+)(?=[\"?&/])").find(html.replace("\\/", "/"))?.let { "https://www.facebook.com/${it.groupValues[1]}/posts/${it.groupValues[2]}" }

// ---------- سناب شات ----------

private val SPOTLIGHT = Regex("/spotlight/([\\w-]{10,})")
private val LINKED_DATA = Regex("<script[^>]*application/ld\\+json[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL)

private val PERIOD = Regex("PT(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?")

/**
 * المقطع العام معلن في بيانات schema.org داخل صفحته، بفيديو وصوت في ملف واحد.
 * [page] عنوانها بعد التحويل: لا نقبل مقطعًا غير المطلوب.
 */
fun parseSpotlight(html: String, page: String, size: (String) -> Long = { 0 }): MediaInfo? {
    val id = SPOTLIGHT.find(page)?.groupValues?.get(1) ?: return null
    val video = LINKED_DATA.findAll(html)
        .mapNotNull { runCatching { lenient.parseToJsonElement(it.groupValues[1]) as? JsonObject }.getOrNull() }
        .firstOrNull { it["@type"].text == "VideoObject" && id in it["url"].text.orEmpty() } ?: return null
    val file = video["contentUrl"].text?.takeIf { it.startsWith("https://") } ?: return null
    val length = PERIOD.matchEntire(video["duration"].text.orEmpty())?.groupValues?.drop(1)?.fold(0) { sum, n -> sum * 60 + (n.toIntOrNull() ?: 0) } ?: 0
    fun side(name: String) = video[name].text?.filter { it.isDigit() }?.toIntOrNull() ?: 0
    return snapVideo(id, video["name"].text?.ifBlank { null } ?: "snapchat_${id.takeLast(8)}", page, file, video["thumbnailUrl"].text, length, side("width"), side("height"), size)
}

private fun snapVideo(id: String, title: String, page: String, file: String, thumb: String?, length: Int, width: Int, height: Int, size: (String) -> Long) =
    MediaInfo(buildJsonObject {
        put("id", id)
        put("title", title)
        put("webpage_url", page)
        put("duration", length)
        thumb?.let { put("thumbnail", it) }
        putJsonArray("formats") {
            addJsonObject {
                put("format_id", "snap")
                put("url", file)
                put("ext", "mp4")
                size(file).let { if (it > 0) put("filesize", it) }
                put("protocol", "https")
                put("vcodec", "avc1")
                put("acodec", "mp4a")
                put("width", if (width > 0) width else 540)
                put("height", if (height > 0) height else 960)
            }
        }
    })

// ---------- ستوري سناب ----------

/** ما في رابط سناب: [video] حين يكون فيديو واحدًا، وإلا فملفاته في [post]. */
class Snap(val post: Post, val video: MediaInfo?)

private val FLIGHT = Regex("self\\.__next_f\\.push\\(\\[1,(\".*?\")\\]\\)</script>", RegexOption.DOT_MATCHES_ALL)

/** بيانات الصفحة مقطّعة على عدة وسوم، فنجمعها نصًا واحدًا. */
private fun flight(html: String): String = FLIGHT.findAll(html)
    .joinToString("") { runCatching { (lenient.parseToJsonElement(it.groupValues[1]) as? JsonPrimitive)?.content }.getOrNull().orEmpty() }

/** المصفوفة التي تبدأ عند [at]، بعدّ الأقواس خارج النصوص. */
private fun arrayAt(text: String, at: Int): String? {
    var depth = 0
    var quoted = false
    var i = at
    while (i < text.length) {
        val c = text[i]
        if (quoted) {
            if (c == '\\') i++ else if (c == '"') quoted = false
        } else {
            when (c) {
                '"' -> quoted = true
                '[', '{' -> depth++
                ']', '}' -> if (--depth == 0) return text.substring(at, i + 1)
            }
        }
        i++
    }
    return null
}

private class Story(val current: Boolean, val items: List<JsonObject>)

private fun stories(data: String): List<Story> {
    val marker = "\"playback\":{\"kind\":\"story\",\"sequence\":{\"items\":"
    val found = mutableListOf<Story>()
    var at = data.indexOf(marker)
    while (at >= 0) {
        val start = at + marker.length
        val items = arrayAt(data, start)?.let { runCatching { lenient.parseToJsonElement(it) as? JsonArray }.getOrNull() }
            ?.mapNotNull { it as? JsonObject }?.filter { it["src"].text?.startsWith("https://") == true }.orEmpty()
        // الستوري الحالي هو مدخل الصفحة نفسه، وما سواه مقتطفات محفوظة.
        val current = data.substring((at - 400).coerceAtLeast(0), at).contains("\"entry\":{")
        if (items.isNotEmpty()) found += Story(current, items)
        at = data.indexOf(marker, start)
    }
    return found
}

/** مقاطع سبوتلايت المعلنة في صفحة الحساب. */
private fun publicSpotlights(data: String): List<Attachment> =
    Regex("\\{\"@context\":\"https://schema.org\",\"@type\":\"VideoObject\"").findAll(data)
        .mapNotNull { m -> arrayAt(data, m.range.first)?.let { runCatching { lenient.parseToJsonElement(it) as? JsonObject }.getOrNull() } }
        .mapNotNull { v -> v["contentUrl"].text?.takeIf { it.startsWith("https://") }?.let { Attachment(it, true, v["thumbnailUrl"].text) } }
        .distinctBy { it.url }.toList()

/**
 * ستوري الحساب العام من بيانات صفحته: المقطع المطلوب وحده إن سمّاه الرابط، وإلا الستوري الحالي،
 * وإلا مقاطع سبوتلايت المعلنة، وإلا المقتطفات المحفوظة.
 */
fun parseSnapStory(html: String, page: String, size: (String) -> Long = { 0 }): Snap? {
    val data = flight(html)
    val all = stories(data)
    val (_, path) = parts(page) ?: return null
    val asked = path.lastOrNull().orEmpty()
    val one = all.asSequence().flatMap { it.items }.firstOrNull { it["id"].text == asked }
    val name = path.firstOrNull { it.startsWith("@") } ?: "snapchat"
    val chosen = one?.let(::listOf) ?: all.firstOrNull { it.current }?.items
    val media = chosen?.map { Attachment(it["src"].text!!, it["kind"].text == "video", it["posterSrc"].text ?: it["src"].text) }
        ?: publicSpotlights(data).ifEmpty { all.flatMap { it.items }.take(SNAP_LIMIT).map { Attachment(it["src"].text!!, it["kind"].text == "video", it["posterSrc"].text ?: it["src"].text) } }
    if (media.isEmpty()) return null
    val post = Post(page, name, media.first().preview, media)
    val single = media.singleOrNull()?.takeIf { it.video }
    // اسم الملف من رقم المقطع نفسه، لا من الرابط الذي قد يكون رابط حساب.
    val id = chosen?.singleOrNull()?.get("id").text ?: single?.url?.substringBefore('?')?.substringAfterLast('/')?.substringBefore('.') ?: asked
    return Snap(post, single?.let { snapVideo(id.takeLast(16), "${name.removePrefix("@")}_${id.takeLast(8)}", page, it.url, it.preview, 0, 0, 0, size) })
}

private const val SNAP_LIMIT = 60

// ---------- ثريدز ----------

private val THREAD = Regex("/(?:post|t)/([A-Za-z0-9_-]{8,})")

/** رابط منشور ثريدز: صريح، أو من زر المشاركة. */
fun isThread(url: String): Boolean {
    val (host, _) = parts(url) ?: return false
    return host in setOf("threads.com", "threads.net") && (THREAD.containsMatchIn(url) || "/share/" in url)
}

/** منشور ثريدز: [video] حين يكون فيديو واحدًا بدقاته، وإلا فملفاته في [post]. */
class Thread(val post: Post, val video: MediaInfo?)

private val REPRESENTATION = Regex("<Representation ([^>]*)>.*?<BaseURL>([^<]+)</BaseURL>", RegexOption.DOT_MATCHES_ALL)
private val ATTRIBUTE = Regex("([A-Za-z]+)=\"([^\"]*)\"")

private fun side(o: JsonElement?, name: String) = (o[name] as? JsonPrimitive)?.intOrNull ?: 0

private fun threadVideo(post: JsonObject, code: String, title: String, page: String, size: (String) -> Long): MediaInfo? {
    val plain = post["video_versions"].items.filter { it["url"].text != null }.maxByOrNull { side(it, "width") } ?: return null
    val sound = (post["has_audio"] as? JsonPrimitive)?.booleanOrNull != false
    val manifest = post["video_dash_manifest"].text.orEmpty()
    val length = PERIOD.find(manifest.substringAfter("mediaPresentationDuration=\"", "").substringBefore('.') + "S")?.groupValues?.drop(1)?.fold(0) { sum, n -> sum * 60 + (n.toIntOrNull() ?: 0) } ?: 0
    return MediaInfo(buildJsonObject {
        put("id", code)
        put("title", title)
        put("webpage_url", page)
        put("duration", length)
        post["image_versions2"]["candidates"].items.firstOrNull()["url"].text?.let { put("thumbnail", it) }
        putJsonArray("formats") {
            addJsonObject {
                val url = plain["url"].text!!
                put("format_id", "threads")
                put("url", url)
                put("ext", "mp4")
                size(url).let { if (it > 0) put("filesize", it) }
                put("protocol", "https")
                put("vcodec", "avc1")
                put("acodec", if (sound) "mp4a" else "none")
                put("width", side(plain, "width").let { if (it > 0) it else side(post, "original_width") })
                put("height", side(plain, "height").let { if (it > 0) it else side(post, "original_height") })
            }
            // دقات أعلى أو أخف: كل واحدة ملف كامل، والصوت في ملف وحده.
            REPRESENTATION.findAll(manifest).forEach { r ->
                val a = ATTRIBUTE.findAll(r.groupValues[1]).associate { it.groupValues[1] to it.groupValues[2] }
                val file = unescape(r.groupValues[2]).takeIf { it.startsWith("https://") } ?: return@forEach
                val video = a["mimeType"] == "video/mp4"
                if (!video && a["mimeType"] != "audio/mp4") return@forEach
                addJsonObject {
                    put("format_id", a["id"] ?: return@addJsonObject)
                    put("url", file)
                    put("ext", if (video) "mp4" else "m4a")
                    a["FBContentLength"]?.toLongOrNull()?.let { put("filesize", it) }
                    a["bandwidth"]?.toLongOrNull()?.let { put("tbr", it / 1000) }
                    put("protocol", "https")
                    put("vcodec", if (video) a["codecs"] ?: "avc1" else "none")
                    put("acodec", if (video) "none" else a["codecs"] ?: "mp4a")
                    if (video) {
                        put("width", a["width"]?.toIntOrNull() ?: 0)
                        put("height", a["height"]?.toIntOrNull() ?: 0)
                    }
                }
            }
        }
    })
}

/** بيانات المنشور العام داخل صفحته. في الصفحة منشورات أخرى، فلا نأخذ إلا المطلوب، أو ما اقتبسه حين يكون نصًا فقط. */
fun parseThread(html: String, page: String, size: (String) -> Long = { 0 }): Thread? {
    val code = THREAD.find(page)?.groupValues?.get(1) ?: return null
    val asked = jsonBlocks(html, code).flatMap { it.objects() }
        .firstOrNull { it["code"].text == code && ("image_versions2" in it || "carousel_media" in it || "video_versions" in it) } ?: return null
    fun media(o: JsonElement?) = o["carousel_media"].items.ifEmpty { listOfNotNull(o) }.mapNotNull(::instagramMedia)
    val quoted = asked["text_post_app_info"]["share_info"]["quoted_post"] as? JsonObject
    val post = if (media(asked).isEmpty() && quoted != null) quoted else asked
    val files = media(post)
    if (files.isEmpty()) return null
    val title = headline(asked["caption"]["text"].text, "threads_$code")
    val video = if (files.size == 1 && files[0].video) threadVideo(if (post["carousel_media"].items.size == 1) post["carousel_media"].items[0] as JsonObject else post, code, title, page, size) else null
    return Thread(Post(page, title, files[0].preview, files), video)
}

// ---------- الشبكة ----------

private const val DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36"

/** زائر جديد بكعكات مؤقتة لا تُحفظ. موقع واحد لكل زائر، فلا حاجة إلى مطابقة النطاقات. */
private class Visitor : Interceptor {
    private val held = java.util.concurrent.ConcurrentHashMap<String, String>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = if (held.isEmpty()) chain.request() else chain.request().newBuilder().header("Cookie", held.entries.joinToString("; ") { "${it.key}=${it.value}" }).build()
        val response = chain.proceed(request)
        response.headers("Set-Cookie").forEach { line ->
            val pair = line.substringBefore(';')
            val name = pair.substringBefore('=', "").trim()
            if (name.isNotEmpty()) held[name] = pair.substringAfter('=').trim()
        }
        return response
    }

    operator fun get(name: String) = held[name]
}

class Social(private val http: OkHttpClient) {
    private class Reply(val code: Int, val url: String, val body: String)

    private fun OkHttpClient.read(request: Request): Reply = newCall(request).execute().use { Reply(it.code, it.request.url.toString(), it.body.string()) }

    /** ترويسات متصفح يفتح صفحة: بدونها تُعاد صفحة الدخول. */
    private fun browse(url: String) = Request.Builder().url(url)
        .header("User-Agent", DESKTOP)
        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .header("Accept-Language", "en-US,en;q=0.9")
        .header("Sec-Fetch-Mode", "navigate").header("Sec-Fetch-Dest", "document").header("Sec-Fetch-Site", "none").header("Sec-Fetch-User", "?1")
        .build()

    /** المواقع تحوّل بعض الزوار إلى صفحة الدخول وتقبل غيرهم، فنعيد بزائر جديد. */
    private suspend fun <T> visit(url: String, tries: Int, until: String? = null, read: (html: String, OkHttpClient, Visitor) -> T?): T? {
        repeat(tries) { attempt ->
            if (attempt > 0) delay(800)
            val visitor = Visitor()
            // اتصال جديد لكل محاولة: الرفض يلازم الاتصال المفتوح.
            val client = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).addNetworkInterceptor(visitor).apply { if (attempt > 0) connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS)) }.build()
            val r = if (until == null) client.read(browse(url)) else client.head(browse(url), until)
            if (r.code == 404) return null
            if (r.code == 200 && "/login" !in r.url && "/accounts/login" !in r.url) read(r.body, client, visitor)?.let { return it }
        }
        return null
    }

    suspend fun instagramPost(code: String, tries: Int = 5): Post? = withContext(Dispatchers.IO) {
        visit("https://www.instagram.com/p/$code/", tries) { html, _, _ -> parseInstagramPost(html, code) }
    }

    suspend fun instagramProfile(user: String, limit: Int): List<Post>? = withContext(Dispatchers.IO) {
        val page = "https://www.instagram.com/$user/"
        val (first, html, session) = visit(page, 8) { html, client, visitor ->
            jsonBlocks(html, "polaris_ordered_timeline_connection").flatMap { it.objects() }
                .firstOrNull { "polaris_ordered_timeline_connection" in it }
                ?.let { Triple(timeline(it), html, client to visitor) }
        } ?: return@withContext profileEmbed(user)
        val (client, visitor) = session
        val token = Regex("\"LSD\",\\[],\\{[^{}]*\"token\":\"([^\"]+)\"").find(html)?.groupValues?.get(1)
        val posts = LinkedHashMap<String, Post>()
        first.posts.forEach { posts[it.url] = it }
        var next = first.next
        var turns = 0
        // فشل صفحة تالية لا يضيّع ما وصل.
        while (next != null && token != null && first.userId != null && posts.size < limit && turns++ < 20) {
            val variables = buildJsonObject {
                put("id", first.userId)
                put("after", next)
                put("first", 12)
                put("__relay_internal__pv__PolarisSEOIsCrawlerrelayprovider", false)
            }
            val form = FormBody.Builder().add("doc_id", "28904005159232689").add("variables", variables.toString()).add("lsd", token).add("server_timestamps", "true").build()
            val request = Request.Builder().url("https://www.instagram.com/api/graphql").post(form)
                .header("User-Agent", DESKTOP).header("x-ig-app-id", "936619743392459").header("x-fb-lsd", token)
                .header("x-csrftoken", visitor["csrftoken"] ?: "").header("Referer", page).header("Accept", "*/*")
                .header("Sec-Fetch-Dest", "empty").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Site", "same-origin")
                .build()
            val reply = try {
                client.read(request)
            } catch (_: IOException) {
                break
            }
            val node = parse(reply.body.removePrefix("for (;;);"))["data"]["node"] as? JsonObject ?: break
            val more = timeline(node)
            val before = posts.size
            more.posts.forEach { posts[it.url] = it }
            next = more.next.takeIf { posts.size > before }
        }
        posts.values.take(limit)
    }

    private fun profileEmbed(user: String): List<Post>? {
        val r = http.read(Request.Builder().url("https://www.instagram.com/$user/embed/").header("User-Agent", "Mozilla/5.0").build())
        return parseInstagramProfileEmbed(r.body).ifEmpty { null }
    }

    /** خدمة FxTwitter الوسيطة: ترى اسم الحساب المطلوب وحده. حين تتعطل نكتفي بصفحة التضمين الرسمية. */
    suspend fun xProfile(user: String, limit: Int): Pair<List<Post>, Boolean> = withContext(Dispatchers.IO) {
        val posts = LinkedHashMap<String, Post>()
        var cursor: String? = null
        var pages = 0
        while (posts.size < limit && pages++ < 6) {
            val url = "https://api.fxtwitter.com/2/profile/$user/media?count=100" + (cursor?.let { "&cursor=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "")
            var found: Pair<List<Post>, String?>? = null
            for (attempt in 0 until 4) {
                if (attempt > 0) delay(1000L * attempt)
                val r = try {
                    http.read(Request.Builder().url(url).header("User-Agent", "Dalw/1 (+android download manager)").build())
                } catch (_: IOException) {
                    continue
                }
                if (r.code == 200) {
                    found = parseFxTwitter(r.body)
                    break
                }
            }
            val (more, next) = found ?: break
            val before = posts.size
            more.forEach { posts[it.url] = it }
            if (posts.size == before) break
            cursor = next ?: break
        }
        if (posts.isNotEmpty()) return@withContext posts.values.take(limit) to true
        val r = http.read(browse("https://syndication.twitter.com/srv/timeline-profile/screen-name/$user"))
        parseSyndication(r.body).take(limit) to false
    }

    /**
     * أي رابط سناب: مختصر أو ستوري أو حساب أو سبوتلايت. محرك المواقع لا يقرأ هذه الصفحات ويُرفض طلبه،
     * فنقرؤها بأنفسنا ونقول بصدق حين لا نجد فيها شيئًا. [Reply.code] غير 200 يعود كما هو.
     */
    suspend fun snapchat(url: String): Snap = withContext(Dispatchers.IO) {
        val r = http.read(Request.Builder().url(url).header("User-Agent", "Dalw/1 (+android download manager)").build())
        if (r.code != 200) throw HttpFailed(r.code)
        parseSpotlight(r.body, r.url, ::length)?.let { return@withContext Snap(Post(r.url, it.title, null), it) }
        // مقطع سبوتلايت مطلوب بعينه ولم نجده: لا نعطي غيره.
        if (SPOTLIGHT.containsMatchIn(r.url)) throw HttpFailed(404)
        parseSnapStory(r.body, r.url, ::length) ?: throw HttpFailed(204)
    }

    /** الصفحة تحمل المنشور حين تُطلب كصفحة تُفتح، ولا تحتاج إلى انتحال متصفح. */
    suspend fun thread(url: String): Thread? = withContext(Dispatchers.IO) {
        val request = browse(url).newBuilder().header("User-Agent", "Dalw/1 (+android download manager)").build()
        repeat(3) { attempt ->
            if (attempt > 0) delay(800)
            val r = http.read(request)
            if (r.code == 404) return@withContext null
            if (r.code == 200) parseThread(r.body, r.url, ::length)?.let { return@withContext it }
        }
        null
    }

    private fun length(file: String): Long = try {
        http.newCall(Request.Builder().url(file).head().build()).execute().use { it.header("Content-Length")?.toLongOrNull() ?: 0 }
    } catch (_: IOException) {
        0
    }

    suspend fun telegram(channel: String, limit: Int, message: Long = 0): List<Post> = withContext(Dispatchers.IO) {
        val posts = LinkedHashMap<String, Post>()
        var before: Long? = if (message > 0) message + 1 else null
        var pages = 0
        while (posts.size < limit && pages++ < 15) {
            val r = http.read(browse("https://t.me/s/$channel" + (before?.let { "?before=$it" } ?: "")))
            val (more, older) = parseTelegram(r.body)
            more.forEach { posts[it.url] = it }
            if (message > 0) break
            before = older?.takeIf { before == null || it < before!! } ?: break
        }
        val all = posts.values.toList()
        if (message > 0) all.filter { it.url.substringAfterLast('/') == "$message" } else all.take(limit)
    }

    /** أول الصفحة حتى نهاية الكتلة التي فيها [marker]. صفحة فيسبوك 11 ميغا، والمنشور كله في نصف الميغا الأول. */
    private fun OkHttpClient.head(request: Request, marker: String): Reply = newCall(request).execute().use { r ->
        val source = r.body.source()
        val at = source.indexOf(marker.encodeUtf8())
        val end = if (at < 0) -1 else source.indexOf("</script>".encodeUtf8(), at)
        val text = if (end < 0) source.readUtf8() else source.readUtf8(end + 9)
        Reply(r.code, r.request.url.toString(), text)
    }

    /**
     * صور منشور عام بدقتها الكاملة، بطلب واحد في الغالب.
     * null حين لا نستطيع قراءته أو حين يكون فيديو وحده، فيأخذ الرابط مساره المعتاد.
     */
    suspend fun facebookPost(url: String): Post? = withContext(Dispatchers.IO) {
        // صورة من ألبوم، أو الألبوم نفسه.
        if ("set=pcb." in url) facebookSet(facebookSetId(url)!!)?.let { return@withContext Post(url, "", it.first().preview, it) }
        facebookPhotoId(url)?.let { id ->
            val photo = visit("https://www.facebook.com/facebook/photos/$id", 4) { html, _, _ -> parseFacebookPhoto(html, id) } ?: return@withContext null
            return@withContext Post(url, "", photo, listOf(Attachment(photo, false, photo)))
        }
        val post = readFacebook(url, 4)
            // روابط كثيرة تطلب الدخول، لكن صفحة التضمين العامة تدلّ على رابط المنشور الأصلي.
            ?: facebookAddress(url)?.takeIf { it != url }?.let { readFacebook(it, 4) }
            ?: return@withContext null
        if (post.total > post.media.size && post.set != null) facebookSet(post.set)?.takeIf { it.size > post.media.size }?.let { return@withContext Post(url, post.title, it.first().preview, it) }
        post.photo?.let { id ->
            // صفحة الصورة تعطيها بدقة أعلى. إن تأخرت نكتفي بما عندنا.
            val full = try {
                withTimeoutOrNull(10_000) { visit("https://www.facebook.com/facebook/photos/$id", 2) { html, _, _ -> parseFacebookPhoto(html, id) } }
            } catch (_: IOException) {
                null
            }
            if (full != null) return@withContext Post(url, post.title, post.media[0].preview, listOf(Attachment(full, false, post.media[0].preview)))
        }
        if (post.media.all { it.video }) null else Post(url, post.title, post.media.first().preview, post.media)
    }

    private suspend fun readFacebook(url: String, tries: Int): FacebookPost? =
        visit(url, tries, "\"node_v2\"") { html, _, _ -> parseFacebookPost(html) }

    private suspend fun facebookAddress(url: String): String? = try {
        visit("https://www.facebook.com/plugins/post.php?show_text=true&width=500&href=" + URLEncoder.encode(url, "UTF-8"), 2) { html, _, _ -> parseFacebookEmbed(html) }
    } catch (_: IOException) {
        null
    }

    /** ألبوم أكبر مما تعرضه صفحة المنشور: قائمته، ثم كل صورة من صفحتها. */
    private suspend fun facebookSet(id: String): List<Attachment>? {
        val set = visit("https://www.facebook.com/media/set/?set=pcb.$id", 4) { html, _, _ -> parseFacebookSet(html).ifEmpty { null } } ?: return null
        val gate = Semaphore(4)
        return coroutineScope {
            set.map { (photo, small) ->
                async {
                    gate.withPermit {
                        // تعذّر الحجم الكامل لصورة لا يسقطها: نأخذ حجم العرض.
                        val full = try {
                            withTimeoutOrNull(20_000) { visit("https://www.facebook.com/facebook/photos/$photo", 2) { html, _, _ -> parseFacebookPhoto(html, photo) } }
                        } catch (_: IOException) {
                            null
                        }
                        Attachment(full ?: small, false, small)
                    }
                }
            }.awaitAll()
        }
    }
}
