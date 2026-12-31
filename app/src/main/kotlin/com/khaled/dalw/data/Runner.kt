// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import com.khaled.dalw.R
import com.khaled.dalw.core.MegaCrypto
import com.khaled.dalw.core.megaLink
import com.khaled.dalw.core.parseReadout
import com.khaled.dalw.core.parseTorrent
import java.io.FileOutputStream
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import okhttp3.Request
import android.content.Context
import androidx.media3.transformer.ExportException
import com.khaled.dalw.core.Choice
import com.khaled.dalw.core.Extracted
import com.khaled.dalw.core.FileChanged
import com.khaled.dalw.core.Fmt
import com.khaled.dalw.core.HttpFailed
import com.khaled.dalw.core.Item
import com.khaled.dalw.core.Kind
import com.khaled.dalw.core.LinkExpired
import com.khaled.dalw.core.Live
import com.khaled.dalw.core.MediaInfo
import com.khaled.dalw.core.NoSpace
import com.khaled.dalw.core.Phase
import com.khaled.dalw.core.Plan
import com.khaled.dalw.core.Segment
import com.khaled.dalw.core.SegmentedDownload
import com.khaled.dalw.core.Site
import com.khaled.dalw.core.Slot
import com.khaled.dalw.core.SpeedLimit
import com.khaled.dalw.core.Trouble
import com.khaled.dalw.core.extOf
import com.khaled.dalw.core.extOfUrl
import com.khaled.dalw.core.instagramCode
import com.khaled.dalw.core.isFacebookPost
import com.khaled.dalw.core.isThread
import com.khaled.dalw.core.kindOf
import com.khaled.dalw.core.nameFrom
import com.khaled.dalw.core.probe
import com.khaled.dalw.core.profileOf
import com.khaled.dalw.core.safeName
import com.khaled.dalw.core.sameFiles
import com.khaled.dalw.core.targetBitrate
import com.khaled.dalw.core.troubleOf
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** ينفّذ تنزيلًا واحدًا من بدايته إلى الملف النهائي، ويبلّغ عن تقدمه. لكل محاولة نسخة منه. */
class Runner(
    private val context: Context,
    private val engine: Engine,
    private val analyzer: Analyzer,
    private val http: OkHttpClient,
    private val storage: Storage,
    private val prefs: Prefs,
    private val limit: SpeedLimit,
) {
    private val cache = context.cacheDir

    class Result(val files: List<File>, val title: String? = null, val thumb: String? = null, val missing: Int = 0, val kind: Kind? = null)

    suspend fun run(item: Item, show: (Live) -> Unit, named: (title: String, thumb: String?) -> Unit): Result {
        val work = storage.workDir(item.id)
        val result = when (val plan = item.plan) {
            is Plan.Direct -> direct(item, plan, work, show)
            is Plan.Media -> if (item.title.isBlank()) unseen(item, plan, work, show, named) else media(item, plan, work, show)
            is Plan.Gallery -> gallery(item, plan, work, show)
            is Plan.Split -> split(plan, work, show)
            is Plan.ToAudio -> toAudio(plan, work, show)
            is Plan.Compress -> compress(plan, work, show)
            is Plan.Trim -> trim(plan, work, show)
            is Plan.Torrent -> torrent(plan, work, show)
            is Plan.Mega -> mega(plan, work, show)
        }
        storage.clearWork(item.id)
        storage.announce(result.files)
        return result
    }

    // ---------- روابط مباشرة ----------

    private suspend fun direct(item: Item, plan: Plan.Direct, work: File, show: (Live) -> Unit): Result = try {
        directly(item, plan, work, show)
    } catch (e: LinkExpired) {
        // روابط المنصات مؤقتة: نفتح المنشور من جديد ونكمل ما بقي.
        directly(item, plan.copy(urls = renewed(item, plan) ?: throw e), work, show)
    }

    /** الروابط الجديدة بالترتيب نفسه. null إن لم يكن للعنصر منشور نعود إليه، أو تغيّر ما فيه. */
    private suspend fun renewed(item: Item, plan: Plan.Direct): List<String>? {
        if (item.url in plan.urls) return null
        analyzer.forget(item.url)
        val fresh = try {
            instagramCode(item.url)?.let { analyzer.instagramPost(it) }?.media?.map { it.url } ?: analyzer.analyze(item.url).album?.pics?.map { it.url }
        } catch (_: IOException) {
            null
        }
        return fresh?.let { sameFiles(plan.urls, it) }
    }

    private suspend fun directly(item: Item, plan: Plan.Direct, work: File, show: (Live) -> Unit): Result {
        val many = plan.urls.size > 1
        var missing = 0
        var last: IOException = Failed(Trouble.GONE)
        val files = plan.urls.mapIndexedNotNull { i, url ->
            // ما نزل من قبل لا يُسأل عنه الخادم: رابطه قد يكون انتهى.
            val done = File(work, "ok$i")
            val label = File(work, "name$i")
            if (done.exists() && label.exists()) return@mapIndexedNotNull done to label.readText()
            val remote = try {
                probe(http, url, plan.headers)
            } catch (e: IOException) {
                // صورة محذوفة لا تُفشل بقية الألبوم. أما رفض الخادم المؤقت فليس حذفًا.
                val gone = (e is LinkExpired && (e.code == 404 || e.code == 410)) || (e is HttpFailed && e.code == 404)
                if (!many || !gone) throw e
                last = e
                missing++
                return@mapIndexedNotNull null
            }
            if (remote.html && extOf(plan.name ?: "") !in setOf("html", "htm")) {
                if (!many) throw LinkExpired(403)
                missing++
                return@mapIndexedNotNull null
            }
            val name = when {
                !many && plan.name != null -> plan.name
                many -> {
                    val told = extOf(nameFrom(remote.url, remote.disposition, remote.type))
                    // الخادم يختار بين الوسائط فقط؛ غيرها لا يُقبل إلا إن كان في الرابط الذي رآه المستخدم.
                    val ext = if (told == extOfUrl(url) || kindOf(told) != Kind.FILE) told else extOfUrl(url)
                    numbered(item.title, i + 1, ext.ifEmpty { "jpg" })
                }
                else -> nameFrom(remote.url, remote.disposition, remote.type)
            }
            if (!done.exists()) {
                val part = File(work, "part$i")
                fetch(url, plan.headers, part, -1, remote.html) { live -> show(if (many) live.copy(counted = i, count = plan.urls.size) else live) }
                part.renameTo(done)
            }
            label.writeText(name)
            done to name
        }
        if (files.isEmpty()) throw last
        return Result(files.map { (f, name) -> storage.publish(f, name) }, missing = missing)
    }

    private suspend fun fetch(url: String, headers: Map<String, String>, target: File, expected: Long, html: Boolean = false, show: (Live) -> Unit): Long {
        val meter = Meter()
        val job = SegmentedDownload(http, url, headers, target, prefs.now.segments, limit, expected, allowHtml = html) { done, total, segments ->
            show(Live(Phase.DOWNLOADING, done, maxOf(total, 0), meter.speed(done), segments.slots(total)))
        }
        return try {
            job.run()
        } catch (e: FileChanged) {
            // النسخة على الخادم اختلفت: ما نزل لا يصلح، فنبدأ من جديد مرة واحدة.
            target.delete()
            File(target.path + ".seg").delete()
            SegmentedDownload(http, url, headers, target, prefs.now.segments, limit, allowHtml = html) { done, total, segments ->
                show(Live(Phase.DOWNLOADING, done, maxOf(total, 0), meter.speed(done), segments.slots(total)))
            }.run()
        }
    }

    /** رابط أُضيف ضمن دفعة دون فحص: نعرف نوعه الآن. */
    private suspend fun unseen(item: Item, plan: Plan.Media, work: File, show: (Live) -> Unit, known: (String, String?) -> Unit): Result {
        show(Live(Phase.PREPARING))
        instagramCode(item.url)?.takeIf { !plan.audioOnly }?.let { code -> instagramAll(item, code, work, show, known)?.let { return it } }
        val f = analyzer.analyze(item.url)
        val album = f.album
        val title = f.media?.title?.ifBlank { null } ?: album?.title.orEmpty()
        if (title.isNotBlank()) known(title, f.media?.thumb)
        val bundle = f.bundle
        return when {
            // رابط ميغا أو تورنت أُضيف ضمن دفعة: ننزّل ما فيه كله.
            bundle != null && bundle.torrent.isNotEmpty() -> torrent(Plan.Torrent(bundle.torrent, bundle.files.map { it.index }), work, show).named(bundle.title, null)
            bundle != null && bundle.files.size == 1 -> mega(Plan.Mega(bundle.mega, bundle.files[0].id), work, show).named(bundle.title, null)
            f.file != null -> direct(item, Plan.Direct(listOf(f.file.url), analyzer.headers(), f.file.name), work, show).named(f.file.name, null)
            f.media != null -> media(item.copy(title = f.media.title.ifBlank { item.site }), plan, work, show)
            album != null -> {
                val named = item.copy(title = album.title.ifBlank { item.site })
                val thumb = album.pics.firstNotNullOfOrNull { it.preview }
                // ألبوم الموقع المعروف كله للمنشور، أما صور صفحة مجهولة فأولها يكفي.
                val whole = instagramCode(item.url) != null || isFacebookPost(item.url) || isThread(item.url) || profileOf(item.url) != null
                val r = if (album.direct) direct(named, Plan.Direct((if (whole) album.pics else album.pics.take(1)).map { it.url }, analyzer.headers(item.url)), work, show)
                else gallery(named, Plan.Gallery(count = album.pics.size), work, show)
                r.named(named.title, thumb, if (r.files.all { kindOf(extOf(it.name)) == Kind.VIDEO }) Kind.VIDEO else Kind.IMAGE)
            }
            else -> throw Failed(Trouble.UNSUPPORTED, "playlist inside a batch")
        }
    }

    private fun Result.named(title: String, thumb: String?, kind: Kind? = this.kind) = Result(files, title, thumb, missing, kind)

    /** صفحة المنشور تعطي صوره وفيديوهاته معًا. null حين ترفض، فيتولاه المسار المعتاد. */
    private suspend fun instagramAll(item: Item, code: String, work: File, show: (Live) -> Unit, known: (String, String?) -> Unit): Result? {
        val post = try {
            analyzer.instagramPost(code)
        } catch (_: IOException) {
            null
        } ?: return null
        val title = item.shown.ifBlank { post.title }
        known(title, post.thumb)
        val name = if (post.media.size == 1) "${safeName(title, 160)}.${if (post.media[0].video) "mp4" else "jpg"}" else null
        val r = direct(item.copy(title = title), Plan.Direct(post.media.map { it.url }, analyzer.headers(), name), work, show)
        return r.named(title, post.thumb, if (post.media.all { it.video }) Kind.VIDEO else Kind.IMAGE)
    }

    // ---------- فيديو وصوت ----------

    private suspend fun media(item: Item, plan: Plan.Media, work: File, show: (Live) -> Unit): Result {
        var tries = 0
        while (true) {
            try {
                return attempt(item, plan, work, show)
            } catch (e: IOException) {
                val refused = (e is LinkExpired && e.code == 403) || (e is Failed && e.trouble == Trouble.BLOCKED)
                if (!refused || Site.of(item.url) != Site.YOUTUBE || ++tries >= Analyzer.YOUTUBE_CLIENTS.size || !analyzer.reject(item.url)) throw e
            }
        }
    }

    private suspend fun attempt(item: Item, plan: Plan.Media, work: File, show: (Live) -> Unit): Result {
        show(Live(Phase.PREPARING, item.done, item.size))
        val info = info(item, plan)
        val choice = (if (plan.audioOnly) info.audio() else info.video(plan.res, if (plan.small) decodable else emptySet())) ?: throw Failed(if (info.drm) Trouble.DRM else Trouble.UNSUPPORTED)
        val title = item.title.ifBlank { info.title }.ifBlank { item.site }
        val parts = try {
            if (choice.plain) segmented(item, plan, info, choice, work, show) else native(item, plan, info, choice, work, show)
        } catch (e: IOException) {
            // خادم يرفض المقسّم: المحرك نفسه يعرف طرقًا أخرى للموقع.
            if (!choice.plain || e is NoSpace || (e !is LinkExpired && e !is HttpFailed && e !is FileChanged)) throw e
            analyzer.forget(item.url)
            native(item, plan, info(item, plan), choice, work, show)
        }
        show(Live(Phase.PROCESSING))
        val out = finish(plan, info, choice, parts, title, work, show)
        // الأجزاء دُمجت، والنقل إلى التنزيلات قد يحتاج مكانها.
        parts.filter { it != out }.forEach {
            it.delete()
            File(it.path + ".ok").delete()
        }
        return Result(listOf(storage.publish(out, "${safeName(title)}.${out.extension}")), title, info.thumb)
    }

    private suspend fun info(item: Item, plan: Plan.Media): MediaInfo = when (val e = analyzer.extract(item.url, plan.referer, plan.pick)) {
        is Extracted.One -> e.info
        is Extracted.Many -> throw Failed(Trouble.UNSUPPORTED, "playlist")
    }

    private suspend fun segmented(item: Item, plan: Plan.Media, first: MediaInfo, choice: Choice, work: File, show: (Live) -> Unit): List<File> {
        val sizes = LongArray(choice.parts.size) { choice.parts[it].size }
        val files = choice.parts.map { File(work, "f-${safeName(it.id, 40)}.${it.ext}") }
        var info = first
        choice.parts.forEachIndexed { i, part ->
            val ok = File(files[i].path + ".ok")
            if (ok.exists() && files[i].exists()) {
                sizes[i] = files[i].length()
                return@forEachIndexed
            }
            suspend fun once(f: Fmt) = fetch(f.url, f.headers, files[i], -1) { live ->
                sizes[i] = live.total
                // شريط واحد للفيديو وصوته معًا.
                val before = sizes.take(i).sum()
                val total = sizes.sum()
                show(live.copy(done = before + live.done, total = total, slots = live.slots.shift(before, live.total, total)))
            }
            try {
                once(part)
            } catch (e: LinkExpired) {
                // الروابط مؤقتة: نجلب رابطًا جديدًا للصيغة نفسها ونكمل من الموضع نفسه.
                analyzer.forget(item.url)
                info = info(item, plan)
                once(info.formats.firstOrNull { it.id == part.id && it.plain } ?: throw e)
            }
            ok.createNewFile()
        }
        return files
    }

    /** البث المجزأ (HLS وDASH) وما يحتاج معاملة خاصة ينزّله yt-dlp نفسه بعدة قطع متوازية. */
    private suspend fun native(item: Item, plan: Plan.Media, info: MediaInfo, choice: Choice, work: File, show: (Live) -> Unit): List<File> {
        val saved = File.createTempFile("info", ".json", cache)
        val out = File(work, "n")
        val meter = Meter()
        val sizes = LinkedHashMap<String, Pair<Long, Long>>()
        try {
            withContext(Dispatchers.IO) { saved.writeText(info.raw.toString()) }
            val speed = prefs.now.speedLimit
            val args = buildList {
                addAll(listOf("--load-info-json", saved.path, "-f", choice.selector, "-o", "$out.%(format_id)s.%(ext)s"))
                addAll(listOf("-N", prefs.now.segments.coerceIn(1, 16).toString(), "--continue", "--no-mtime", "--retries", "5", "--fragment-retries", "10"))
                // الحجم التلقائي ينكمش على المعالج البطيء حتى يقرأ بايتات معدودة في كل مرة فيتوقف التنزيل عمليًا.
                addAll(listOf("--buffer-size", "64K", "--no-resize-buffer"))
                addAll(listOf("--newline", "--progress", "--progress-delta", "0.5", "--merge-output-format", if (choice.ext == "mp4") "mp4" else "mkv"))
                addAll(listOf("--progress-template", "download:DL|%(info.format_id)s|%(progress.downloaded_bytes)s|%(progress.total_bytes)s|%(progress.total_bytes_estimate)s"))
                addAll(listOf("--print", "after_move:FILE|%(filepath)s", "--no-simulate", "--no-quiet"))
                if (speed > 0) addAll(listOf("-r", "${speed}K"))
                plan.referer?.let { addAll(listOf("--referer", it)) }
            }
            var file: String? = null
            val result = engine.ytdlp(args) { line ->
                if (line.startsWith("DL|")) {
                    val p = line.split('|')
                    val done = p[2].toDoubleOrNull()?.toLong() ?: 0
                    val total = p[3].toDoubleOrNull()?.toLong() ?: p[4].toDoubleOrNull()?.toLong() ?: 0
                    sizes[p[1]] = done to total
                    val all = sizes.values.sumOf { it.first }
                    val planned = choice.parts.filter { it.id !in sizes }.sumOf { it.size }
                    show(Live(Phase.DOWNLOADING, all, sizes.values.sumOf { it.second } + planned, meter.speed(all)))
                } else if (line.startsWith("FILE|")) {
                    file = line.substringAfter('|')
                }
            }
            if (result.code != 0) throw Failed(troubleOf(result.err), result.err)
            return listOf(file?.let(::File)?.takeIf { it.exists() } ?: throw Failed(Trouble.UNKNOWN, "no output\n${result.err}"))
        } finally {
            saved.delete()
        }
    }

    /** الدمج والتحويل والترجمة. بلا إعادة ترميز للفيديو، فلا تنقص الجودة ولا يسخن الهاتف. */
    private suspend fun finish(plan: Plan.Media, info: MediaInfo, choice: Choice, parts: List<File>, title: String, work: File, show: (Live) -> Unit): File {
        val merged = parts.size == 1
        if (plan.audioOnly) {
            val source = parts[0]
            val container = !choice.parts[0].hasVideo && extOf(source.name) in setOf("m4a", "mp3", "opus", "ogg", "webm")
            if (plan.mp3 == 0 && container && extOf(source.name) == "mp3") return source
            val ext = if (plan.mp3 > 0) "mp3" else if (extOf(source.name) in setOf("webm", "opus", "ogg")) "opus" else "m4a"
            val out = File(work, "out.$ext")
            val copy = listOf("-c:a", "copy")
            val codecs = if (plan.mp3 > 0) listOf(listOf("-c:a", "libmp3lame", "-b:a", "${plan.mp3}k")) else listOf(copy, listOf("-c:a", "aac", "-b:a", "192k"))
            val cover = if (ext == "opus") null else cover(info, work)
            val base = listOf("-i", source.path)
            val tags = listOf("-metadata", "title=$title") + (info.raw["uploader"]?.toString()?.trim('"')?.takeIf { it != "null" }?.let { listOf("-metadata", "artist=$it") } ?: emptyList())
            val withCover = cover?.let { listOf("-i", it.path, "-map", "0:a:0", "-map", "1:v:0", "-c:v", "mjpeg", "-disposition:v:0", "attached_pic") }
            for (codec in codecs) {
                // غلاف تالف لا يستحق أن يُفشل الصوت كله.
                if (withCover != null && encode(base + withCover + codec + tags + out.path, info.duration, show)) return out
                if (encode(base + listOf("-map", "0:a:0", "-vn") + codec + tags + out.path, info.duration, show)) return out
            }
            throw lastError()
        }
        val sub = plan.sub?.let { lang -> info.subs.firstOrNull { it.lang == lang } }?.let { subtitle(it.url, work) }
        if (merged && sub == null) return parts[0]
        val ext = if (merged) extOf(parts[0].name).takeIf { it == "mp4" || it == "mkv" } ?: "mkv" else choice.ext
        // الدمج يكتب نسخة ثانية كاملة: نتأكد من مكانها قبل أن يمتلئ الهاتف.
        if (parts.sumOf { it.length() } + SegmentedDownload.RESERVE > work.usableSpace) throw NoSpace()
        val out = File(work, "out.$ext")
        val base = parts.flatMap { listOf("-i", it.path) }
        val maps = if (merged) listOf("-map", "0:v", "-map", "0:a?") else listOf("-map", "0:v:0", "-map", "1:a:0")
        // نقل الفهرس إلى أول الملف يعيد كتابته كله؛ للملفات الكبيرة ثوانٍ ضائعة والمشغلات المحلية لا تحتاجه.
        val fast = if (ext == "mp4" && parts.sumOf { it.length() } < FASTSTART_UNDER) listOf("-movflags", "+faststart") else emptyList()
        if (sub != null) {
            val codec = listOf("-map", "${parts.size}:s:0", "-c:s", if (ext == "mp4") "mov_text" else "srt", "-metadata:s:s:0", "language=${runCatching { java.util.Locale.forLanguageTag(plan.sub.substringBefore("-orig")).isO3Language }.getOrDefault("").ifEmpty { "und" }}", "-disposition:s:0", "default")
            if (encode(base + listOf("-i", sub.path) + maps + listOf("-c:v", "copy", "-c:a", "copy") + codec + fast + out.path, info.duration, show)) return out
            if (merged) return parts[0]
        }
        if (encode(base + maps + listOf("-c", "copy") + fast + out.path, info.duration, show)) return out
        // حاوية لا تقبل هذا الترميز: MKV تقبل كل شيء.
        val mkv = File(work, "out.mkv")
        if (ext != "mkv" && encode(base + maps + listOf("-c", "copy", mkv.path), info.duration, show)) return mkv
        throw lastError()
    }

    private var error = ""

    private fun lastError() = Failed(troubleOf(error), "ffmpeg: $error")

    private suspend fun encode(args: List<String>, duration: Double, show: (Live) -> Unit): Boolean {
        val r = engine.ffmpeg(args) { line ->
            val us = line.takeIf { it.startsWith("out_time_us=") }?.substringAfter('=')?.toLongOrNull()
            if (us != null && duration > 0) show(Live(Phase.PROCESSING, minOf(us / 1000, (duration * 1000).toLong()), (duration * 1000).toLong()))
        }
        if (r.code != 0) {
            error = r.err
            // ناتج ناقص لا يفيد، ويأكل مساحة الهاتف.
            File(args.last()).delete()
        }
        if (r.code != 0 && troubleOf(r.err) == Trouble.SPACE) throw NoSpace()
        return r.code == 0
    }

    private suspend fun cover(info: MediaInfo, work: File): File? {
        val url = info.thumb ?: return null
        val raw = File(work, "cover.raw")
        val jpg = File(work, "cover.jpg")
        return try {
            SegmentedDownload(http, url, analyzer.headers(), raw, 1).run()
            val r = engine.ffmpeg(listOf("-i", raw.path, "-frames:v", "1", "-vf", "scale='min(720,iw)':-2", jpg.path))
            jpg.takeIf { r.code == 0 && it.length() > 0 }
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    private suspend fun subtitle(url: String, work: File): File? {
        val raw = File(work, "sub.raw")
        val srt = File(work, "sub.srt")
        return try {
            SegmentedDownload(http, url, analyzer.headers(), raw, 1).run()
            val r = engine.ffmpeg(listOf("-i", raw.path, srt.path))
            srt.takeIf { r.code == 0 && it.length() > 0 }
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    // ---------- تورنت وميغا ----------

    private suspend fun torrent(plan: Plan.Torrent, work: File, show: (Live) -> Unit): Result {
        val source = File(plan.source)
        val info = source.takeIf { it.isFile }?.let { parseTorrent(it.readBytes()) } ?: throw Failed(Trouble.GONE, "torrent file missing")
        val wanted = info.files.filter { it.index in plan.picks }
        val dir = File(work, "t").apply { mkdirs() }
        val size = wanted.sumOf { it.size }
        val present = info.paths.sumOf { File(dir, it).length() }
        if (size - present + SegmentedDownload.RESERVE > work.usableSpace) throw NoSpace()
        show(Live(Phase.PREPARING, total = size))
        val tail = ArrayDeque<String>()
        var last = 0L
        val speed = prefs.now.speedLimit
        val result = engine.aria2(
            Analyzer.TORRENT_SWARM + listOf(
                "--dir=${dir.path}", "--dht-file-path=${File(source.parentFile, "dht.dat").path}", "--select-file=${wanted.joinToString(",") { "${it.index}" }}",
                "--seed-time=0", "--allow-overwrite=true", "--file-allocation=none", "--summary-interval=1", "--download-result=hide",
                // ما نزل قبل الانقطاع يُفحص ولا يُعاد تنزيله.
                "--check-integrity=true", "--auto-save-interval=10", "--bt-stop-timeout=600", "--max-overall-upload-limit=100K",
                "--max-overall-download-limit=${speed}K", "-T", source.path,
            ),
        ) { line ->
            val p = parseReadout(line)
            if (p != null && !line.contains("Checksum")) {
                last = p.done
                show(Live(Phase.DOWNLOADING, p.done, p.total, p.speed))
            } else if (line.isNotBlank()) {
                tail += line.take(300)
                if (tail.size > 20) tail.removeFirst()
            }
        }
        val files = wanted.map { it to File(dir, info.paths[it.index - 1]) }
        if (result.code != 0 || files.any { (part, f) -> f.length() != part.size }) {
            val log = tail.joinToString("\n") + "\n" + result.err
            throw when {
                result.code == 9 || troubleOf(log) == Trouble.SPACE -> NoSpace()
                result.code == 7 || result.code == 0 -> Failed(Trouble.NOPEERS, "aria2 ${result.code} at $last\n$log")
                else -> Failed(troubleOf(log).let { if (it == Trouble.UNKNOWN) Trouble.NOPEERS else it }, "aria2 ${result.code}\n$log")
            }
        }
        val root = dir.canonicalPath + File.separator
        val published = files.map { (part, f) ->
            if (!f.canonicalPath.startsWith(root)) throw Failed(Trouble.UNSUPPORTED, "bad path")
            storage.publish(f, part.name)
        }
        return Result(published, info.name)
    }

    private suspend fun mega(plan: Plan.Mega, work: File, show: (Live) -> Unit): Result {
        val link = megaLink(plan.link) ?: throw Failed(Trouble.UNSUPPORTED, "mega link")
        show(Live(Phase.PREPARING))
        val file = analyzer.mega.file(link, plan.node)
        val part = File(work, "mega.part")
        if (part.length() > file.size) part.delete()
        if (file.size - part.length() + SegmentedDownload.RESERVE > work.usableSpace) throw NoSpace()
        fetchMega(file, part, show)
        show(Live(Phase.PROCESSING))
        val sound = withContext(Dispatchers.IO) { part.inputStream().use { MegaCrypto.matches(it, file.key) } }
        if (!sound) {
            part.delete()
            throw Failed(Trouble.UNKNOWN, "mega checksum")
        }
        return Result(listOf(storage.publish(part, file.name)), file.name, kind = kindOf(extOf(file.name)))
    }

    @OptIn(InternalCoroutinesApi::class)
    /** يطلب من الموضع الذي وصلنا إليه، ويفك التشفير وهو يكتب. */
    private suspend fun fetchMega(file: MegaFile, part: File, show: (Live) -> Unit) = withContext(Dispatchers.IO) {
        var done = part.length()
        if (done >= file.size) return@withContext
        val meter = Meter()
        val cipher = MegaCrypto.cipher(file.key, done)
        val call = http.newCall(Request.Builder().url("${file.url}/$done-${file.size - 1}").build())
        // القراءة محجوبة، فالإيقاف يقطع الاتصال.
        val stop = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { if (it != null) call.cancel() }
        try {
            call.execute().use { r ->
                if (r.code == 509) throw Quota(r.header("X-MEGA-Time-Left")?.toLongOrNull() ?: 3600)
                if (!r.isSuccessful) throw HttpFailed(r.code)
                val input = r.body.byteStream()
                FileOutputStream(part, true).use { out ->
                    val buffer = ByteArray(1 shl 16)
                    var shown = 0L
                    while (done < file.size) {
                        ensureActive()
                        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), file.size - done).toInt())
                        if (n < 0) throw IOException("unexpected end of stream")
                        out.write(cipher.update(buffer, 0, n) ?: ByteArray(0))
                        done += n
                        limit.take(n)
                        val now = System.nanoTime()
                        if (now - shown > 300_000_000) {
                            shown = now
                            show(Live(Phase.DOWNLOADING, done, file.size, meter.speed(done)))
                        }
                    }
                }
            }
        } catch (e: IOException) {
            ensureActive()
            throw e
        } finally {
            stop?.dispose()
        }
    }

    // ---------- صور ----------

    private suspend fun gallery(item: Item, plan: Plan.Gallery, work: File, show: (Live) -> Unit): Result {
        val total = if (plan.picks.isNotEmpty()) plan.picks.size else plan.count
        show(Live(Phase.DOWNLOADING, count = total))
        val dir = File(work, "g").apply { mkdirs() }
        var n = 0
        val result = engine.gallery(buildList {
            addAll(listOf("-D", dir.path, "-f", "{num:>03}_{filename[:80]}.{extension}", "--range", plan.picks.joinToString(",").ifEmpty { "1-200" }))
            if (prefs.now.speedLimit > 0) addAll(listOf("--limit-rate", "${prefs.now.speedLimit}k"))
            add(item.url)
        }) { line ->
            // سطر لكل ملف محفوظ، ويبدأ بـ # إن كان موجودًا من محاولة سابقة.
            if (line.removePrefix("# ").startsWith("/")) {
                n++
                show(Live(Phase.DOWNLOADING, counted = minOf(n, total), count = total))
            }
        }
        val files = dir.listFiles { f -> f.isFile && !f.name.endsWith(".part") && f.length() > 0 }?.sortedBy { it.name }.orEmpty()
        val missing = (total - files.size).coerceAtLeast(0)
        val why = troubleOf(result.err)
        // انقطاع في المنتصف يُعاد كاملًا؛ وعنصر محذوف وحده لا يُفشل الباقي.
        if (files.isEmpty() || (missing > 0 && why in setOf(Trouble.NETWORK, Trouble.SPACE, Trouble.BLOCKED))) throw Failed(why, result.err)
        val title = safeName(item.title.ifBlank { item.site }, 120)
        return Result(files.mapIndexed { i, f -> storage.publish(f, if (files.size == 1) "$title.${f.extension}" else numbered(title, i + 1, f.extension)) }, missing = missing)
    }

    // ---------- أدوات على ملف محفوظ ----------

    private suspend fun split(plan: Plan.Split, work: File, show: (Live) -> Unit): Result {
        val source = File(plan.path)
        if (!source.exists()) throw Failed(Trouble.GONE)
        if (source.length() + SegmentedDownload.RESERVE > (work.usableSpace)) throw NoSpace()
        show(Live(Phase.PROCESSING))
        val base = source.nameWithoutExtension
        val seconds = if (extOf(source.name) in setOf("mp4", "mkv", "webm", "mov", "m4v")) duration(source) else 0.0
        if (seconds > 0) {
            // القص عند إطار كامل قد يزيد الجزء قليلًا، فنترك هامشًا، ونصغّره إن تجاوز الحد.
            var step = seconds * plan.partBytes / source.length() * 0.92
            repeat(4) {
                work.listFiles { f -> f.name.startsWith("p-") }?.forEach { it.delete() }
                val ok = encode(
                    listOf("-i", source.path, "-map", "0:v:0", "-map", "0:a?", "-c", "copy", "-f", "segment", "-segment_time", String.format(Locale.US, "%.2f", step), "-reset_timestamps", "1", "${work.path}/p-%03d.${source.extension}"),
                    seconds, show,
                )
                if (!ok) throw lastError()
                val parts = work.listFiles { f -> f.name.startsWith("p-") }?.sortedBy { it.name }.orEmpty()
                val biggest = parts.maxOf { it.length() }
                if (biggest <= plan.partBytes || it == 3) return Result(parts.mapIndexed { i, f -> storage.publish(f, numbered(base, i + 1, source.extension)) })
                step *= plan.partBytes.toDouble() / biggest * 0.95
            }
        }
        // غير الفيديو: أجزاء خام بالترقيم الذي تجمعه تطبيقات الضغط مثل 7-Zip.
        val count = ceil(source.length().toDouble() / plan.partBytes).toInt()
        val parts = withContext(Dispatchers.IO) {
            source.inputStream().use { input ->
                (1..count).map { n ->
                    File(work, "r-%03d".format(Locale.US, n)).also { f ->
                        f.outputStream().use { out ->
                            val buffer = ByteArray(1 shl 18)
                            var left = plan.partBytes
                            while (left > 0) {
                                ensureActive()
                                val got = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                                if (got < 0) break
                                out.write(buffer, 0, got)
                                left -= got
                            }
                        }
                        show(Live(Phase.PROCESSING, counted = n, count = count))
                    }
                }
            }
        }
        return Result(parts.mapIndexed { i, f -> storage.publish(f, "${source.name}.%03d".format(Locale.US, i + 1)) })
    }

    private suspend fun toAudio(plan: Plan.ToAudio, work: File, show: (Live) -> Unit): Result {
        val source = File(plan.path)
        if (!source.exists()) throw Failed(Trouble.GONE)
        val out = File(work, "out.mp3")
        show(Live(Phase.PROCESSING))
        if (!encode(listOf("-i", source.path, "-map", "0:a:0", "-vn", "-c:a", "libmp3lame", "-b:a", "192k", out.path), duration(source), show)) throw lastError()
        return Result(listOf(storage.publish(out, "${source.nameWithoutExtension}.mp3")))
    }

    /** البداية تقع على أقرب إطار مفتاحي قبل المطلوب، لأن الصورة لا يُعاد ترميزها. */
    private suspend fun trim(plan: Plan.Trim, work: File, show: (Live) -> Unit): Result {
        val source = File(plan.path)
        if (!source.exists()) throw Failed(Trouble.GONE)
        if (source.length() + SegmentedDownload.RESERVE > work.usableSpace) throw NoSpace()
        show(Live(Phase.PROCESSING))
        val ext = extOf(source.name)
        val out = File(work, "cut.$ext")
        val seconds = { ms: Long -> String.format(Locale.US, "%.3f", ms / 1000.0) }
        val args = listOf("-ss", seconds(plan.from), "-to", seconds(plan.to), "-i", source.path, "-map", "0:v?", "-map", "0:a?", "-c", "copy", "-avoid_negative_ts", "make_zero") +
            (if (ext == "mp4" || ext == "m4a") listOf("-movflags", "+faststart") else emptyList()) + out.path
        if (!encode(args, (plan.to - plan.from) / 1000.0, show)) throw lastError()
        return Result(listOf(storage.publish(out, context.getString(R.string.trimmed, safeName(source.nameWithoutExtension, 150)) + ".$ext")))
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private suspend fun compress(plan: Plan.Compress, work: File, show: (Live) -> Unit): Result {
        val source = File(plan.path)
        if (!source.exists()) throw Failed(Trouble.GONE)
        if (source.length() + SegmentedDownload.RESERVE > work.usableSpace) throw NoSpace()
        show(Live(Phase.PROCESSING))
        val shape = shapeOf(source)
        val seconds = shape.seconds.takeIf { it > 0 } ?: duration(source)
        val bitrate = targetBitrate(plan.res, source.length(), seconds)
        val out = File(work, "small.mp4")
        try {
            hardwareCompress(context, source, out, shape, plan.res, bitrate) { p -> show(Live(Phase.PROCESSING, p.toLong(), 100)) }
        } catch (_: ExportException) {
            // صيغة لا يفكها عتاد هذا الهاتف: المحرك البرمجي أبطأ لكنه يقرأ كل شيء.
            val scale = "scale='if(gt(iw,ih),-2,min(${plan.res},iw))':'if(gt(iw,ih),min(${plan.res},ih),-2)'"
            val args = listOf("-i", source.path, "-map", "0:v:0", "-map", "0:a:0?", "-vf", scale, "-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p",
                "-b:v", "$bitrate", "-maxrate", "${bitrate * 3 / 2}", "-bufsize", "${bitrate * 3}", "-c:a", "aac", "-b:a", "128k", "-movflags", "+faststart", out.path)
            if (!encode(args, seconds, show)) throw lastError()
        }
        // ملف لا يصغر لا فائدة منه، والأصل باقٍ كما هو.
        if (out.length() >= source.length()) throw Failed(Trouble.NOGAIN)
        return Result(listOf(storage.publish(out, "${safeName(source.nameWithoutExtension, 160)} - ${plan.res}p.mp4")))
    }

    private suspend fun duration(file: File): Double {
        val r = engine.ffmpeg(listOf("-loglevel", "info", "-i", file.path))
        val m = Regex("Duration: (\\d+):(\\d+):([\\d.]+)").find(r.err) ?: return 0.0
        val (h, min, s) = m.destructured
        return h.toInt() * 3600 + min.toInt() * 60 + s.toDouble()
    }

    private val FASTSTART_UNDER = 150L * 1024 * 1024

    private fun numbered(title: String, n: Int, ext: String) = "${safeName(title, 160)} - ${"%02d".format(Locale.US, n)}.$ext"
}

/** سرعة ملساء من آخر ثوانٍ، فلا يقفز الرقم مع كل قراءة. */
class Meter {
    private val samples = ArrayDeque<Pair<Long, Long>>()

    @Synchronized
    fun speed(done: Long): Long {
        val now = System.nanoTime() / 1_000_000
        if (samples.isNotEmpty() && done < samples.last().second) samples.clear()
        samples += now to done
        while (samples.size > 2 && now - samples.first().first > 6000) samples.removeFirst()
        val (t, d) = samples.first()
        return if (now - t < 400) 0 else (done - d) * 1000 / (now - t)
    }
}

private fun List<Segment>.slots(total: Long): List<Slot> =
    if (total <= 0) emptyList() else map { Slot(it.start.toFloat() / total, it.pos.toFloat() / total, (it.end + 1).toFloat() / total) }

private fun List<Slot>.shift(before: Long, own: Long, total: Long): List<Slot> {
    if (total <= 0 || own <= 0) return emptyList()
    val at = before.toFloat() / total
    val k = own.toFloat() / total
    val head = if (before > 0) listOf(Slot(0f, at, at)) else emptyList()
    return head + map { Slot(at + it.start * k, at + it.pos * k, at + it.end * k) }
}
