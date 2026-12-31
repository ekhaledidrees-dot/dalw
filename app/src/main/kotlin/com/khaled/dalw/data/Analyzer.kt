// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import com.khaled.dalw.core.Part
import com.khaled.dalw.core.megaLink
import com.khaled.dalw.core.parseTorrent
import java.io.File
import com.khaled.dalw.core.Album
import com.khaled.dalw.core.Entry
import com.khaled.dalw.core.Extracted
import com.khaled.dalw.core.HttpFailed
import com.khaled.dalw.core.Kind
import com.khaled.dalw.core.LinkExpired
import com.khaled.dalw.core.MediaInfo
import com.khaled.dalw.core.Pic
import com.khaled.dalw.core.Post
import com.khaled.dalw.core.Profile
import com.khaled.dalw.core.Route
import com.khaled.dalw.core.Shared
import com.khaled.dalw.core.Site
import com.khaled.dalw.core.Snap
import com.khaled.dalw.core.Social
import com.khaled.dalw.core.Trouble
import com.khaled.dalw.core.channelVideos
import com.khaled.dalw.core.extOf
import com.khaled.dalw.core.extOfMime
import com.khaled.dalw.core.extOfUrl
import com.khaled.dalw.core.facebookSetId
import com.khaled.dalw.core.hedge
import com.khaled.dalw.core.instagramCode
import com.khaled.dalw.core.isFacebookPost
import com.khaled.dalw.core.kindOf
import com.khaled.dalw.core.nameFrom
import com.khaled.dalw.core.parseExtract
import com.khaled.dalw.core.parseGallery
import com.khaled.dalw.core.parseInstagramEmbed
import com.khaled.dalw.core.probe
import com.khaled.dalw.core.profileOf
import com.khaled.dalw.core.routeOf
import com.khaled.dalw.core.isThread
import com.khaled.dalw.core.scanPage
import com.khaled.dalw.core.troubleOf
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

class Failed(val trouble: Trouble, val log: String = "") : IOException(log.ifEmpty { trouble.name })

data class FileInfo(val url: String, val name: String, val size: Long, val splittable: Boolean) {
    val kind get() = kindOf(extOf(name))
}

/** ما وجدناه خلف الرابط. قد يجتمع فيديو وصور في منشور واحد. */
data class Found(
    val url: String,
    val media: MediaInfo? = null,
    val entries: List<Entry> = emptyList(),
    val listTitle: String = "",
    val album: Album? = null,
    val file: FileInfo? = null,
    val referer: String? = null,
    /** محرك الصور ما زال يبحث في المنشور. */
    val searching: Boolean = false,
    val bundle: Bundle? = null,
) {
    val empty get() = media == null && entries.isEmpty() && album == null && file == null && bundle == null
}

/** ملفات نختار منها: محتوى تورنت ([torrent] مسار الملف المحفوظ) أو روابط ميغا ([mega]). */
data class Bundle(val title: String, val files: List<Part>, val torrent: String = "", val mega: String = "")

/** ملف تورنت فتحه المستخدم من الهاتف. */
const val TORRENT_FILE = "torrent:"

fun isTorrent(url: String) = url.startsWith(TORRENT_FILE) || url.startsWith("magnet:", true) ||
    (url.startsWith("http", true) && url.substringBefore('?').substringBefore('#').endsWith(".torrent", true))

private const val SEARCH = "ytsearch20:"

/** صيغة البحث التي يفهمها yt-dlp. */
fun searchUrl(words: String) = SEARCH + words.trim().replace(Regex("\\s+"), " ")

fun searchWords(url: String): String? = url.takeIf { it.startsWith(SEARCH) }?.removePrefix(SEARCH)

/** شيء التقطه المتصفح الداخلي أثناء تشغيل الصفحة. */
data class Sniffed(val url: String, val ext: String, val page: String)

class Analyzer(
    private val engine: Engine,
    private val http: OkHttpClient,
    private val vpn: () -> Boolean = { false },
    /** أين تُحفظ ملفات التورنت ليكمل التنزيل بعد إغلاق التطبيق. */
    private val torrents: File = File("torrents"),
    private val prefs: Prefs? = null,
) {
    val mega = Mega(http)
    private class Fresh(val info: MediaInfo, val at: Long)

    private val cache = ConcurrentHashMap<String, Fresh>()
    private val social = Social(http)
    private val flights = Shared<Extracted>(CoroutineScope(SupervisorJob() + Dispatchers.Default), 5_000)

    /** العميل الذي نجح آخر مرة (مع VPN ودونه)، ومن أعطى لكل رابط، ومن رُفضت روابطه. */
    private val liked = ConcurrentHashMap<Boolean, String>().apply {
        prefs?.now?.let { p ->
            p.likedVpn?.takeIf { it in YOUTUBE_CLIENTS }?.let { put(true, it) }
            p.liked?.takeIf { it in YOUTUBE_CLIENTS }?.let { put(false, it) }
        }
    }

    /** تبقى بعد إغلاق التطبيق، فلا يعيد أول رابط التجربة من الصفر. */
    private fun like(tunnel: Boolean, client: String) {
        if (liked.put(tunnel, client) != client) prefs?.update { if (tunnel) it.copy(likedVpn = client) else it.copy(liked = client) }
    }
    private val winners = ConcurrentHashMap<String, String>()
    private val refused = ConcurrentHashMap<String, Set<String>>()

    /** روابط الوسائط تنتهي بعد ساعات؛ نصف ساعة حدّ آمن. */
    private fun recent(key: String) = cache[key]?.takeIf { System.currentTimeMillis() - it.at < 30 * 60_000 }?.info

    fun forget(url: String) = cache.keys.removeAll { it.startsWith("$url|") }

    /** روابط هذا العميل رُفضت عند التنزيل: نستبعده. false حين لا يبقى غيره. */
    fun reject(url: String): Boolean {
        val client = winners.remove(url) ?: return false
        val out = refused[url].orEmpty() + client
        forget(url)
        liked.values.remove(client)
        return (YOUTUBE_CLIENTS.any { it !in out }).also { left -> if (left) refused[url] = out else refused.remove(url) }
    }

    /** شبكة جديدة: ما رفضته القديمة قد تقبله. */
    fun networkChanged() {
        refused.clear()
        cache.clear()
    }

    /** الفيديو يُعرض عبر [early] فور معرفته، وصور المنشور نفسه تلحق به. */
    suspend fun analyze(url: String, sniffed: List<Sniffed> = emptyList(), referer: String? = null, early: (Found) -> Unit = {}): Found = coroutineScope {
        searchWords(url)?.let { words ->
            val found = extract(url) as? Extracted.Many ?: throw Failed(Trouble.GONE)
            return@coroutineScope Found(url, entries = found.entries, listTitle = words)
        }
        if (isTorrent(url)) return@coroutineScope torrent(url)
        megaLink(url)?.let { link ->
            val files = mega.list(link)
            if (files.isEmpty()) throw Failed(Trouble.GONE)
            return@coroutineScope Found(url, bundle = Bundle(if (files.size == 1) files[0].name else "MEGA", files, mega = url))
        }
        profileOf(url)?.let { profile -> listing(url, profile)?.let { return@coroutineScope it } }
        @Suppress("NAME_SHADOWING")
        val url = channelVideos(url)
        if (isThread(url)) thread(url)?.let { return@coroutineScope it }
        if (Site.of(url) == Site.SNAPCHAT) return@coroutineScope snap(url)
        val route = routeOf(url)
        val stream = extOfUrl(url) in setOf("m3u8", "mpd")
        val known = Site.of(url) != null || stream
        if (!known) {
            direct(url, referer)?.let { return@coroutineScope Found(url, file = it, referer = referer) }
        }
        val album = isFacebookPost(url)
        // محرك الفيديو يفشل على منشورات الصور بعد انتظار طويل، فنسأل صفحة المنشور أولًا.
        if (album) facebook(url)?.let { return@coroutineScope Found(url, album = it) }
        val video = async { runCatchingIo { extract(url) } }
        val code = instagramCode(url)
        // موقع لا نعرفه: نسأل المحركين معًا بدل انتظار فشل الأول.
        val images = if (code == null && !album && route == Route.VIDEO && known) null else async {
            runCatchingIo { code?.let { instagram(it) } ?: gallery(url) }
        }
        val v = video.await()
        var found = Found(url)
        v.getOrNull()?.let { found = found.with(it) }
        val i = when {
            images == null -> null
            v.isFailure -> images.await()
            code == null && !album && route == Route.VIDEO -> null.also { images.cancel() }
            else -> {
                if (found.media?.drm != true && found.media?.live != true) early(found.copy(searching = true))
                withTimeoutOrNull(60_000) { images.await() }.also { images.cancel() }
            }
        }
        i?.getOrNull()?.let { album ->
            // الفيديو وصلنا من المحرك الأول، فلا نعرضه مرة ثانية من صفحة التضمين.
            // صورة وحيدة مع وجود الفيديو هي غلافه لا صورة منشورة.
            val extra = if (album.pics.size > 1) album.pics.filter { it.kind == Kind.IMAGE } else emptyList()
            val rest = if (code != null && v.isSuccess) Album(album.title, extra, album.direct) else album
            if (rest.pics.isNotEmpty()) found = found.copy(album = rest.useful(found))
        }
        if (found.empty && sniffed.isNotEmpty()) found = found.copy(album = sniffed.asAlbum())
        val cause = listOfNotNull(v.exceptionOrNull(), i?.exceptionOrNull()).filterIsInstance<Failed>()
        val blocked = cause.any { it.trouble == Trouble.LOGIN || it.trouble == Trouble.NETWORK || it.trouble == Trouble.BLOCKED }
        if (found.empty && !blocked) {
            runCatchingIo { page(url) }.getOrNull()?.let { found = found.copy(album = it) }
        }
        if (found.empty) {
            // رفض إنستغرام للزائر لا يعني أن المنشور خاص.
            if (code != null) cause.firstOrNull { it.trouble == Trouble.BLOCKED }?.let { throw it }
            val order = listOf(Trouble.NETWORK, Trouble.LOGIN, Trouble.BLOCKED, Trouble.DRM, Trouble.GONE, Trouble.UNSUPPORTED, Trouble.UNKNOWN)
            throw cause.minByOrNull { order.indexOf(it.trouble) } ?: Failed(Trouble.UNSUPPORTED)
        }
        if (found.media?.drm == true && found.album == null) throw Failed(Trouble.DRM)
        if (found.media?.live == true) throw Failed(Trouble.LIVE)
        found
    }

    private suspend fun snapPage(url: String): Snap = try {
        social.snapchat(url)
    } catch (e: HttpFailed) {
        throw Failed(
            when (e.code) {
                404, 410 -> Trouble.GONE
                204 -> Trouble.UNSUPPORTED
                403, 429, 503 -> Trouble.BLOCKED
                else -> Trouble.UNKNOWN
            },
            e.message ?: "",
        )
    } catch (e: IOException) {
        throw Failed(Trouble.NETWORK, e.message ?: "")
    }

    private suspend fun snap(url: String): Found {
        val s = snapPage(url)
        s.video?.let {
            cache["$url|0"] = Fresh(it, System.currentTimeMillis())
            return Found(url, media = it)
        }
        return Found(url, album = s.post.album("snapchat_${s.post.title.removePrefix("@")}"))
    }

    /** null حين لا نجد المنشور في صفحته، فيأخذ الرابط مساره المعتاد. */
    private suspend fun thread(url: String): Found? {
        val t = runCatchingIo { social.thread(url) }.getOrElse { e ->
            if (e is Failed) throw e
            throw Failed(Trouble.NETWORK, e.message ?: "")
        } ?: return null
        t.video?.let {
            cache["$url|0"] = Fresh(it, System.currentTimeMillis())
            return Found(url, media = it)
        }
        return Found(url, album = t.post.album("threads_${t.post.url.trimEnd('/').substringAfterLast('/')}"))
    }

    private suspend fun torrent(url: String): Found {
        val file = when {
            // لا نقرأ إلا ملفًا نسخناه نحن إلى مجلد التورنت.
            url.startsWith(TORRENT_FILE) -> File(url.removePrefix(TORRENT_FILE)).takeIf { it.canonicalFile.parentFile == torrents.canonicalFile } ?: throw Failed(Trouble.UNSUPPORTED, "torrent path")
            url.startsWith("magnet:", true) -> metadata(url)
            else -> fetchTorrent(url)
        }
        val info = withContext(Dispatchers.IO) { file.takeIf { it.isFile && it.length() < TORRENT_MAX }?.let { parseTorrent(it.readBytes()) } } ?: throw Failed(Trouble.UNSUPPORTED, "bad torrent")
        return Found(url, bundle = Bundle(info.name, info.files, torrent = file.path))
    }

    private suspend fun fetchTorrent(url: String): File = withContext(Dispatchers.IO) {
        torrents.mkdirs()
        val out = File.createTempFile("web", ".torrent", torrents)
        http.newCall(Request.Builder().url(url).header("User-Agent", AGENT).build()).execute().use { r ->
            if (!r.isSuccessful) throw Failed(Trouble.GONE, "http ${r.code}")
            val source = r.body.source()
            if (source.request(TORRENT_MAX)) throw Failed(Trouble.UNSUPPORTED, "torrent too big")
            out.writeBytes(source.buffer.readByteArray())
        }
        out
    }

    /** رابط magnet لا يحمل قائمة الملفات، فنسأل المشاركين عنها. */
    private suspend fun metadata(magnet: String): File {
        val dir = File(torrents, "m${magnet.hashCode().toUInt()}").apply { mkdirs() }
        fun saved() = dir.listFiles { f -> f.name.endsWith(".torrent") }?.firstOrNull()
        saved()?.let { return it }
        val out = withTimeoutOrNull(150_000) {
            engine.aria2(TORRENT_SWARM + listOf("--dir=${dir.path}", "--dht-file-path=${File(torrents, "dht.dat").path}", "--bt-metadata-only=true", "--bt-save-metadata=true", "--bt-stop-timeout=120", "--", magnet))
        }
        return saved() ?: throw Failed(Trouble.NOPEERS, out?.err.orEmpty())
    }

    private fun Found.with(e: Extracted) = when (e) {
        is Extracted.One -> copy(media = e.info)
        // منشورات تيك توك قد تكون صورًا، فلا يُعرف نوعها إلا عند فتحها.
        is Extracted.Many -> copy(entries = if (Site.of(url) == Site.TIKTOK) e.entries.map { it.copy(later = true) } else e.entries, listTitle = e.title)
    }

    /** صورة غلاف الفيديو وحدها ليست «صور المنشور»، والفيديو نفسه لا يُعرض مرتين. */
    private fun Album.useful(found: Found): Album? = when {
        found.media == null && found.entries.isEmpty() -> this
        pics.any { it.kind == Kind.IMAGE } || pics.size > 1 -> this
        else -> null
    }

    private fun List<Sniffed>.asAlbum() = Album("", mapIndexed { i, s -> Pic(s.url, nameFrom(s.url, null, null).substringBeforeLast('.'), s.ext, null, i + 1, s.page) }, true)

    private suspend fun direct(url: String, referer: String?): FileInfo? {
        val r = try {
            withTimeoutOrNull(12_000) { probe(http, url, headers(referer)) } ?: return null
        } catch (e: IOException) {
            // رابط ملف صريح محذوف: لا فائدة من سؤال المحركات، وبعضها يعرضه كأنه سليم.
            if (e is LinkExpired && (e.code == 404 || e.code == 410) && extOfUrl(url).let { it.isNotEmpty() && it !in setOf("html", "htm", "php", "aspx") }) throw Failed(Trouble.GONE, "HTTP ${e.code}")
            if (e is LinkExpired || e is HttpFailed) return null
            throw Failed(troubleOf(e.message ?: "").let { if (it == Trouble.UNKNOWN) Trouble.NETWORK else it }, e.message ?: "")
        }
        val type = r.type?.substringBefore(';')?.trim()?.lowercase() ?: ""
        val attached = r.disposition?.trim()?.startsWith("attachment", true) == true
        val page = type.isEmpty() || "html" in type || "json" in type || "xml" in type || extOfMime(type) in setOf("m3u8", "mpd")
        if (page && !attached) return null
        return FileInfo(url, nameFrom(r.url, r.disposition, r.type), r.size, r.ranges)
    }

    fun headers(referer: String? = null): Map<String, String> = buildMap {
        put("User-Agent", AGENT)
        referer?.let { put("Referer", it) }
    }

    /**
     * معلومات الفيديو، بلا أي حساب. يوتيوب يرفض أحيانًا «عميلًا» ويقبل غيره، وعناوين VPN يرفضها كثيرًا،
     * فلا ننتظرها واحدًا واحدًا بل نسابق بينها.
     */
    suspend fun extract(url: String, referer: String? = null, pick: Int = 0): Extracted {
        val key = "$url|$pick"
        recent(key)?.let { return Extracted.One(it) }
        return flights.get("$key|$referer") {
            val result = if (Site.of(url) == Site.YOUTUBE && searchWords(url) == null) youtube(url, referer, pick) else single(url, referer, pick)
            if (result is Extracted.One) cache[key] = Fresh(result.info, System.currentTimeMillis())
            result
        }
    }

    private suspend fun single(url: String, referer: String?, pick: Int): Extracted {
        if (Site.of(url) == Site.SNAPCHAT) return Extracted.One(snapPage(url).video ?: throw Failed(Trouble.UNSUPPORTED))
        if (isThread(url)) runCatchingIo { social.thread(url) }.getOrNull()?.video?.let { return Extracted.One(it) }
        // فيسبوك يعرض صفحة الدخول لبعض الزوار على فيديو عام، ويقبل الطلب الذي يليه.
        val tries = if (Site.of(url) == Site.FACEBOOK) 3 else 1
        repeat(tries - 1) { attempt ->
            val out = engine.ytdlp(arguments(url, referer, pick, ""))
            parseExtract(out.out)?.let { return it }
            val error = failure(out.err)
            if (error.trouble != Trouble.LOGIN && error.trouble != Trouble.UNKNOWN) throw error
            delay(700L * (attempt + 1))
        }
        val out = engine.ytdlp(arguments(url, referer, pick, ""))
        return parseExtract(out.out) ?: throw failure(out.err)
    }

    private fun failure(error: String) = Failed(troubleOf(error).let { if (it == Trouble.UNKNOWN && error.isBlank()) Trouble.UNSUPPORTED else it }, error)

    private suspend fun youtube(url: String, referer: String?, pick: Int): Extracted {
        val tunnel = vpn()
        val out = refused[url].orEmpty()
        val order = clientOrder(tunnel, liked[tunnel]).filter { it !in out }
        // مع VPN الرفض كثير، فتبدأ التالية سريعًا. ومن نعرف طريقته الناجحة نمهله، كي لا تزاحمه الأخريات على معالج الهاتف.
        val stagger = if (!tunnel) 6_000L else if (liked[true] == null) 1_500L else 4_000L
        val errors = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
        fun troubles() = synchronized(errors) { errors.map { troubleOf(it.second) } }
        var clients = order
        repeat(2) { round ->
            val won = hedge<Extracted>(
                clients.size, stagger, if (tunnel) 3_500 else 6_000,
                good = ::full,
                rank = { (it as? Extracted.One)?.info?.formats?.maxOfOrNull { f -> f.res } ?: 0 },
                // لا شبكة أو لا مساحة: غيره لن ينجح.
                stop = { troubles().let { t -> t.count { it == Trouble.NETWORK } >= 2 || Trouble.DRM in t || Trouble.SPACE in t } },
                parallel = if (tunnel) 3 else 2,
            ) { i ->
                val output = engine.ytdlp(arguments(url, referer, pick, clients[i]))
                parseExtract(output.out).also { if (it == null) errors += clients[i] to output.err }
            }
            if (won != null) {
                // ردّ الجودة الواحدة المنخفضة لا يُجعل المفضّل.
                if (full(won.second)) like(tunnel, clients[won.first])
                winners[url] = clients[won.first]
                return won.second
            }
            // الرفض المؤقت يتبدل من طلب إلى طلب، فجولة ثانية كثيرًا ما تنجح.
            if (round == 1 || Trouble.BLOCKED !in troubles()) return@repeat
            clients = order.take(3)
        }
        // رسالة اختيار yt-dlp هي الأصدق؛ العملاء الآخرون يخطئون بأسباب لا تخص الفيديو.
        val told = synchronized(errors) { errors.firstOrNull { it.first == "" } ?: errors.firstOrNull() }
        throw failure(told?.second.orEmpty())
    }

    /** العميل المقيَّد يعطي 360p وحدها، فما فوقها رد كامل. */
    private fun full(e: Extracted) = e !is Extracted.One || e.info.formats.any { it.hasVideo && it.res > 360 }

    /** سطر لكل عميل بنتيجته وزمنه، ليرسله المستخدم حين يتعثر على شبكته. */
    suspend fun diagnose(): String = buildString {
        for (client in YOUTUBE_CLIENTS) {
            val started = System.currentTimeMillis()
            val out = engine.ytdlp(arguments(PROBE_VIDEO, null, 0, client))
            val result = parseExtract(out.out) as? Extracted.One
            val seconds = (System.currentTimeMillis() - started) / 1000
            val verdict = result?.let { "ok ${it.info.formats.maxOfOrNull { f -> f.res }}p" }
                ?: (troubleOf(out.err).name + " " + out.err.lineSequence().lastOrNull { it.startsWith("ERROR") }.orEmpty().take(120))
            appendLine("${client.ifEmpty { "default" }}: ${seconds}s $verdict")
        }
    }

    private fun arguments(url: String, referer: String?, pick: Int, clients: String) = buildList {
        addAll(listOf("-J", "--flat-playlist", "--no-playlist", "--retries", "2", "--extractor-retries", "2"))
        addAll(listOf("-I", if (pick > 0) "$pick" else "1:300"))
        referer?.let { addAll(listOf("--referer", it)) }
        if (clients.isNotEmpty()) addAll(listOf("--extractor-args", "youtube:player_client=$clients"))
        add("--")
        add(url)
    }

    private suspend fun gallery(url: String): Album {
        val out = engine.gallery(listOf("-j", "--range", "1-200", url))
        val (album, error) = parseGallery(out.out)
        return album ?: throw Failed(troubleOf("${error ?: ""}\n${out.err}"), error ?: out.err)
    }

    /** حساب أو قناة: قائمة منشوراتها. null يعني أن المسار المعتاد أولى بالرابط. */
    private suspend fun listing(url: String, profile: Profile): Found? = try {
        when (profile) {
            is Profile.Instagram -> {
                val posts = social.instagramProfile(profile.name, LIST) ?: throw Failed(Trouble.BLOCKED, "instagram profile refused")
                // حساب خاص أو بلا منشورات.
                if (posts.isEmpty()) throw Failed(Trouble.LOGIN)
                Found(url, entries = posts.map { it.entry() }, listTitle = "@${profile.name}")
            }
            is Profile.X -> {
                val (posts, proxied) = social.xProfile(profile.name, LIST)
                if (posts.isEmpty()) throw Failed(Trouble.UNSUPPORTED, "no media")
                // المستخدم يرى أن القائمة جاءت من وسيط.
                Found(url, entries = posts.map { it.entry() }, listTitle = "@${profile.name}" + if (proxied) " · FxTwitter" else "")
            }
            is Profile.Telegram -> {
                val posts = social.telegram(profile.name, LIST, profile.message)
                when {
                    profile.message > 0 -> posts.firstOrNull()?.let { Found(url, album = it.album("telegram_${profile.name}_${profile.message}")) }
                    posts.isEmpty() -> throw Failed(Trouble.UNSUPPORTED, "no public media")
                    // روابط ملفات تلغرام موقّتة، فلا نحفظها: كل رسالة تُقرأ وقت تنزيلها.
                    else -> Found(url, entries = posts.map { it.entry().copy(direct = emptyList(), later = true) }, listTitle = "@${profile.name}")
                }
            }
        }
    } catch (e: IOException) {
        if (e is Failed) throw e
        throw Failed(Trouble.NETWORK, e.message ?: "")
    }

    private fun Post.entry() = Entry(url, title, thumb, 0, direct = media, later = media.isEmpty())

    private fun Post.album(name: String) =
        Album(title, media.mapIndexed { i, m -> Pic(m.url, "${name}_${i + 1}", if (m.video) "mp4" else "jpg", m.preview, i + 1) }, true)

    suspend fun instagramPost(code: String): Post? = social.instagramPost(code)

    private suspend fun facebook(url: String): Album? = try {
        // اسم مختلف لكل منشور، حتى لا تختلط الصور في المجلد.
        social.facebookPost(url)?.let { it.album("facebook_${facebookSetId(url) ?: Integer.toHexString(url.substringBefore('?').hashCode())}") }
    } catch (_: IOException) {
        null
    }

    /** صفحة التضمين العامة أولًا، وإن تأخرت أو رُفضت فصفحة المنشور نفسها معها. */
    private suspend fun instagram(code: String): Album? {
        var refused: Failed? = null
        hedge<Album>(2, 2_000, 1_000, good = { true }, rank = { 1 }, stop = { false }, parallel = 2) { i ->
            if (i == 1) {
                try {
                    social.instagramPost(code)
                } catch (_: IOException) {
                    null
                }?.album("instagram_$code")
            } else {
                runCatchingIo { instagramEmbed(code) }.onFailure { refused = it as? Failed }.getOrNull()
            }
        }?.let { return it.second }
        refused?.let { throw it }
        return null
    }

    /** إنستغرام يرفض محرك الصور بلا حساب، لكن صفحة التضمين العامة تحمل صور المنشور العام كلها. */
    private suspend fun instagramEmbed(code: String): Album? = withContext(Dispatchers.IO) {
        // هذه الصفحة تعطي البيانات للمتصفح البسيط، وتعطي متصفح الهاتف تطبيقًا فارغًا.
        val request = Request.Builder().url("https://www.instagram.com/p/$code/embed/captioned/").header("User-Agent", "Mozilla/5.0").build()
        // يحوّل إنستغرام بعض الطلبات إلى صفحة الدخول ويقبل غيرها، فنعيد المحاولة.
        repeat(3) { attempt ->
            if (attempt > 0) delay(1500)
            http.newCall(request).execute().use { r ->
                if (r.isSuccessful && "/accounts/login" !in r.request.url.toString()) return@withContext parseInstagramEmbed(r.body.string(), code)
            }
        }
        throw Failed(Trouble.BLOCKED, "instagram embed refused")
    }

    private suspend fun page(url: String): Album? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).apply { headers().forEach { (k, v) -> header(k, v) } }.build()
        http.newCall(request).execute().use { r ->
            if (!r.isSuccessful || r.header("Content-Type")?.contains("html") != true) return@use null
            // صفحة أكبر من 4 ميغابايت ليست مقالًا؛ نكتفي ببدايتها.
            val source = r.body.source()
            source.request(4L shl 20)
            scanPage(source.buffer.snapshot(minOf(source.buffer.size, 4L shl 20).toInt()).utf8(), r.request.url.toString())
        }
    }

    private inline fun <T> runCatchingIo(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Failed) {
        Result.failure(e)
    } catch (e: Exception) {
        Result.failure(Failed(troubleOf(e.message ?: ""), e.message ?: ""))
    }

    companion object {
        /** الأول لا يحتاج حل شيفرة جافاسكربت فهو الأسرع، و"" تعني اختيار yt-dlp نفسه. */
        val YOUTUBE_CLIENTS = listOf("visionos", "", "web_embedded,mweb", "android_vr,tv_simply")

        /** مع VPN يُقدَّم ما ينجح غالبًا على عناوين مراكز البيانات، ومن نجح آخر مرة قبل الجميع. */
        fun clientOrder(vpn: Boolean, liked: String?): List<String> {
            val base = if (vpn) listOf("visionos", "web_embedded,mweb", "android_vr,tv_simply", "") else YOUTUBE_CLIENTS
            return if (liked == null) base else listOf(liked) + (base - liked)
        }

        private const val TORRENT_MAX = 8L shl 20

        /** من دون نقاط دخول DHT لا يجد رابط magnet بلا متتبع أحدًا. */
        val TORRENT_SWARM = listOf(
            "--console-log-level=warn", "--enable-dht=true", "--dht-entry-point=dht.transmissionbt.com:6881", "--enable-peer-exchange=true", "--listen-port=6881-6999",
            "--dht-listen-port=6881-6999", "--follow-torrent=false",
        )

        private const val PROBE_VIDEO = "https://www.youtube.com/watch?v=jNQXAC9IVRw"

        /** أقصى ما نجلبه من منشورات حساب أو قناة. */
        private const val LIST = 100

        const val AGENT = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Mobile Safari/537.36"
    }
}
