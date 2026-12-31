// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.core

import java.net.URI
import java.net.URLDecoder

private val VIDEO = setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp", "ts", "flv", "m3u8", "mpd")
private val AUDIO = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "wma", "weba")
private val IMAGE = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "avif", "bmp", "svg")

fun kindOf(ext: String): Kind = when (ext.lowercase()) {
    in VIDEO -> Kind.VIDEO
    in AUDIO -> Kind.AUDIO
    in IMAGE -> Kind.IMAGE
    else -> Kind.FILE
}

fun extOf(name: String): String =
    name.substringAfterLast('.', "").lowercase().takeIf { e -> e.length in 1..5 && e.all { it in 'a'..'z' || it in '0'..'9' } } ?: ""

/** لاحقة الملف من مسار الرابط، دون معاملاته. */
fun extOfUrl(url: String): String = extOf(url.substringBefore('?').substringBefore('#').substringAfter("://").substringAfter('/', "").substringAfterLast('/'))

private val MIME_EXT = mapOf(
    "video/mp4" to "mp4", "video/webm" to "webm", "video/quicktime" to "mov", "video/x-matroska" to "mkv", "video/3gpp" to "3gp",
    "audio/mpeg" to "mp3", "audio/mp4" to "m4a", "audio/x-m4a" to "m4a", "audio/ogg" to "ogg", "audio/wav" to "wav", "audio/aac" to "aac",
    "image/jpeg" to "jpg", "image/png" to "png", "image/gif" to "gif", "image/webp" to "webp", "image/avif" to "avif",
    "application/pdf" to "pdf", "application/zip" to "zip", "application/vnd.android.package-archive" to "apk",
    "application/x-rar-compressed" to "rar", "application/vnd.rar" to "rar", "application/x-7z-compressed" to "7z",
    "application/epub+zip" to "epub", "text/plain" to "txt",
    "application/vnd.apple.mpegurl" to "m3u8", "application/x-mpegurl" to "m3u8", "audio/mpegurl" to "m3u8", "application/dash+xml" to "mpd",
)

fun extOfMime(type: String?): String? = MIME_EXT[type?.substringBefore(';')?.trim()?.lowercase()]

private fun hidden(c: Char) = c.isISOControl() || c in '\u200b'..'\u200f' || c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069'

/** اسم ملف صالح على ذاكرة الهاتف وبطاقة SD، ولا يتجاوز حد 255 بايت بعد إضافة اللاحقة ورقم التكرار. */
fun safeName(raw: String, maxBytes: Int = 180): String {
    val clean = raw.map { if (it in "\\/:*?\"<>|" || hidden(it)) ' ' else it }
        .joinToString("").replace(Regex("\\s+"), " ").trim().trimStart('.').trim()
    val out = StringBuilder()
    var bytes = 0
    var i = 0
    while (i < clean.length) {
        val n = String(Character.toChars(clean.codePointAt(i)))
        bytes += n.toByteArray().size
        if (bytes > maxBytes) break
        out.append(n)
        i += n.length
    }
    return out.toString().trim().trimEnd('.').ifEmpty { "file" }
}

/** اسم الملف كما يقترحه الخادم، ثم من الرابط. */
fun nameFrom(url: String, disposition: String?, type: String?): String {
    val fromHeader = disposition?.let { d ->
        Regex("filename\\*\\s*=\\s*[\\w-]*'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(d)?.groupValues?.get(1)?.let { decode(it.trim()) }
            ?: Regex("filename\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE).find(d)?.groupValues?.get(1)
            ?: Regex("filename\\s*=\\s*([^;\"]+)", RegexOption.IGNORE_CASE).find(d)?.groupValues?.get(1)?.trim()
    }?.let(::fixLatin1)
    val path = runCatching { URI(url).rawPath }.getOrNull() ?: url.substringBefore('?').substringAfter("://").substringAfter('/', "")
    val fromUrl = decode(path.trimEnd('/').substringAfterLast('/'))
    val raw = (fromHeader?.substringAfterLast('/') ?: fromUrl).ifBlank { hostOf(url) }
    val ext = extOf(raw)
    // القص من الاسم وحده: لاحقة ضائعة تعني ملفًا لا يُفتح.
    val name = if (ext.isEmpty()) safeName(raw) else "${safeName(raw.dropLast(ext.length + 1))}.${raw.takeLast(ext.length)}"
    val byType = extOfMime(type) ?: return name
    val misnamed = ext.isEmpty() || (kindOf(ext) == Kind.FILE && kindOf(byType) != Kind.FILE)
    return if (misnamed) "$name.$byType" else name
}

private fun decode(s: String) = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

/** خوادم كثيرة ترسل اسمًا عربيًا بترميز UTF-8 داخل ترويسة تُقرأ Latin-1. */
private fun fixLatin1(s: String): String {
    if (s.none { it in '\u0080'..'\u00ff' } || s.any { it > '\u00ff' }) return s
    val back = String(s.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
    return if ('\uFFFD' in back) s else back
}

/** يقابل روابط قديمة [old] بأحدث منها للملفات نفسها. null إن لم تتطابق القائمتان. */
fun sameFiles(old: List<String>, fresh: List<String>): List<String>? {
    fun key(u: String) = u.substringBefore('?').substringBefore('#').substringAfterLast('/')
    val named = fresh.associateBy(::key)
    return old.mapNotNull { named[key(it)] }.takeIf { it.size == old.size } ?: fresh.takeIf { it.size == old.size }
}

fun hostOf(url: String): String =
    Regex("^[a-z]+://(?:[^/@?#]*@)?([^/:?#]+)", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1)?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: ""

private val LINK = Regex(
    "(?:https?://|(?<![\\w@./-])(?:www\\.|(?:(?:m|vm|vt|old)\\.)?(?:youtube|facebook|instagram|tiktok|twitter|x|pinterest|reddit|threads)\\.(?:com|net)/|youtu\\.be/|fb\\.watch/|pin\\.it/|t\\.me/))[^\\s<>\"'،؛]+",
    RegexOption.IGNORE_CASE,
)

/** رابط دعائي يضيفه تيك توك لايت إلى نص المشاركة. */
private val AD = Regex("tiktok\\.com/tiktoklite", RegexOption.IGNORE_CASE)

/** كل الروابط داخل نص مشارَك أو ملصق، بلا تكرار. */
fun linksIn(text: String): List<String> = LINK.findAll(text)
    .map { m -> m.value.filterNot(::hidden).trimEnd('.', ',', ')', ']', '}', '!', '؟', '»', '…', '*') }
    .map { if (it.startsWith("http", true)) it else "https://$it" }
    .filter { hostOf(it).isNotEmpty() && !AD.containsMatchIn(it) }
    .distinct().toList()

private val SINGLE_VIDEO = Regex(
    "youtube\\.com/(watch\\?[^ ]*v=|shorts/|live/)|youtu\\.be/[\\w-]{6}|tiktok\\.com/@[^/]+/video/|v[mt]\\.tiktok\\.com/|instagram\\.com/(reel|reels)/|facebook\\.com/(watch|reel)|fb\\.watch/",
)

/** رابط فيديو واحد بيقين، فيصح تنزيله قبل معرفة صيغه. */
fun isSingleVideo(url: String): Boolean = SINGLE_VIDEO.containsMatchIn(url) && "list=" !in url

enum class Site(val home: String, val hosts: List<String>) {
    YOUTUBE("https://m.youtube.com", listOf("youtube.com", "youtu.be", "youtube-nocookie.com")),
    INSTAGRAM("https://www.instagram.com", listOf("instagram.com")),
    FACEBOOK("https://m.facebook.com", listOf("facebook.com", "fb.watch", "fb.com")),
    X("https://x.com", listOf("x.com", "twitter.com", "t.co")),
    TIKTOK("https://www.tiktok.com", listOf("tiktok.com")),
    THREADS("https://www.threads.com", listOf("threads.com", "threads.net")),
    PINTEREST("https://www.pinterest.com", listOf("pinterest.com", "pin.it")),
    REDDIT("https://www.reddit.com", listOf("reddit.com", "redd.it")),
    SNAPCHAT("https://www.snapchat.com/spotlight", listOf("snapchat.com")),
    ;

    companion object {
        fun of(url: String): Site? {
            val host = hostOf(url)
            return entries.firstOrNull { s -> s.hosts.any { host == it || host.endsWith(".$it") } || (s == PINTEREST && "pinterest." in host) }
        }
    }
}

/** مواقع منشوراتها صور في الأساس. */
private val IMAGE_HOSTS = listOf(
    "pinterest.", "pin.it", "flickr.com", "imgur.com", "deviantart.com", "pixiv.net", "artstation.com", "tumblr.com",
    "unsplash.com", "500px.com", "behance.net", "wallhaven.cc",
)

/** مواقع قد يحوي منشورها صورًا وفيديو معًا، فنسأل المحركين. */
private val MIXED_HOSTS = listOf(
    "instagram.com", "x.com", "twitter.com", "t.co", "facebook.com", "fb.watch", "tiktok.com", "threads.", "reddit.com", "redd.it",
    "bsky.app", "vk.com", "weibo.", "t.me", "mastodon.",
)

enum class Route { VIDEO, IMAGES, BOTH }

fun routeOf(url: String): Route {
    val host = hostOf(url)
    fun List<String>.has() = any { if (it.endsWith(".")) host.startsWith(it) || ".$it" in host else host == it || host.endsWith(".$it") }
    return when {
        IMAGE_HOSTS.has() -> Route.IMAGES
        MIXED_HOSTS.has() -> Route.BOTH
        else -> Route.VIDEO
    }
}
