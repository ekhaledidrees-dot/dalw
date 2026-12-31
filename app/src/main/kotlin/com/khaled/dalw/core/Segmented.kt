// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.core

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response

/** الرابط لم يعد صالحًا: يلزم استخراجه من جديد. */
class LinkExpired(val code: Int) : IOException("HTTP $code")

/** الملف على الخادم تغيّر بعد أن بدأنا، فلا يصح إكمال القديم. */
class FileChanged : IOException("remote file changed")

class HttpFailed(val code: Int) : IOException("HTTP $code")

class NoSpace : IOException("ENOSPC")

fun Throwable.isDiskFull(): Boolean = this is NoSpace || message?.contains("ENOSPC") == true || message?.contains("No space left") == true

private fun IOException.asDisk(): IOException = if (isDiskFull()) NoSpace() else this

private val DEAD = setOf(401, 403, 404, 410)

@Serializable
class Segment(@Volatile var pos: Long, @Volatile var end: Long, val start: Long) {
    val left get() = end - pos + 1
    fun copy() = Segment(pos, end, start)
}

@Serializable
private class Ledger(val size: Long, val tag: String?, val segments: List<Segment>, val modified: String? = null)

/** ما يُعرف عن ملف قبل تنزيله. الحجم -1 حين لا يذكره الخادم. */
data class Remote(val url: String, val size: Long, val ranges: Boolean, val tag: String?, val type: String?, val disposition: String?, val modified: String? = null) {
    val html get() = type?.contains("html", true) == true
}

/** حدّ سرعة واحد لكل التنزيلات معًا. الصفر بلا حد. */
class SpeedLimit {
    @Volatile var bytesPerSecond: Long = 0
    private var next = 0L

    suspend fun take(bytes: Int) {
        val limit = bytesPerSecond
        if (limit <= 0) return
        val wait = synchronized(this) {
            val now = System.nanoTime()
            val at = maxOf(now, next)
            next = at + bytes * 1_000_000_000L / limit
            at - now
        }
        if (wait > 1_000_000) delay(wait / 1_000_000)
    }
}

fun interface Progress {
    fun update(done: Long, total: Long, segments: List<Segment>)
}

private fun Call.Factory.request(url: String, headers: Map<String, String>, range: String?, ifRange: String? = null): Call {
    val b = Request.Builder().url(url).headers(headers.toHeaders())
    // بلا ضغط: مواضع البايتات يجب أن تطابق الملف نفسه.
    b.header("Accept-Encoding", "identity")
    if (range != null) b.header("Range", range)
    if (range != null && ifRange != null) b.header("If-Range", ifRange)
    return newCall(b.build())
}

private fun Response.strongTag(): String? = header("ETag")?.takeIf { !it.startsWith("W/") }

/** ينفّذ كتلة فيها اتصالات حاجبة، ويقطعها فورًا عند الإلغاء بدل انتظار المهلة. */
private suspend fun <T> cancellable(block: suspend CoroutineScope.(track: (Call) -> Unit) -> T): T = coroutineScope {
    val calls = Collections.newSetFromMap(ConcurrentHashMap<Call, Boolean>())
    // يبدأ حتما: إلغاء يسبق أول تشغيل كان سيترك الاتصالات مفتوحة.
    @OptIn(DelicateCoroutinesApi::class)
    val watcher = launch(Dispatchers.Default, CoroutineStart.ATOMIC) {
        try {
            awaitCancellation()
        } finally {
            calls.forEach { it.cancel() }
        }
    }
    try {
        coroutineScope { block { call -> calls += call } }
    } catch (e: IOException) {
        currentCoroutineContext().ensureActive()
        throw e
    } finally {
        calls.clear()
        watcher.cancel()
    }
}

suspend fun probe(client: Call.Factory, url: String, headers: Map<String, String> = emptyMap()): Remote = withContext(Dispatchers.IO) {
    cancellable { track ->
        client.request(url, headers, "bytes=0-0").also(track).execute().use { r ->
            val at = r.request.url.toString()
            val type = r.header("Content-Type")
            val name = r.header("Content-Disposition")
            val modified = r.header("Last-Modified")
            when {
                r.code == 206 -> {
                    val total = r.header("Content-Range")?.substringAfterLast('/')?.trim()?.toLongOrNull() ?: -1
                    Remote(at, total, total > 0, r.strongTag(), type, name, modified)
                }
                r.isSuccessful -> Remote(at, r.header("Content-Length")?.toLongOrNull() ?: -1, false, r.strongTag(), type, name, modified)
                // ملف فارغ: لا يوجد بايت أول.
                r.code == 416 -> Remote(at, 0, false, null, type, name)
                r.code in DEAD -> throw LinkExpired(r.code)
                else -> throw HttpFailed(r.code)
            }
        }
    }
}

/**
 * ينزّل ملفًا واحدًا على عدة اتصالات، ويكمل من حيث توقف.
 *
 * الاتصال الذي ينتهي أولًا يأخذ نصف أكبر جزء باقٍ، فلا يبقى الملف معلّقًا على أبطأ اتصال.
 * ملف [target].seg يحفظ مواضع الأجزاء، ويُحذف عند الاكتمال.
 */
class SegmentedDownload(
    client: OkHttpClient,
    private val url: String,
    private val headers: Map<String, String>,
    private val target: File,
    private val connections: Int,
    private val limit: SpeedLimit = SpeedLimit(),
    private val expectedSize: Long = -1,
    private val minSplit: Long = 1L shl 20,
    private val retryDelay: Long = 1000,
    private val allowHtml: Boolean = false,
    private val progress: Progress = Progress { _, _, _ -> },
) {
    // اتصال HTTP/1.1 لكل جزء: على HTTP/2 تُجمع الأجزاء في اتصال واحد فتضيع فائدة التقسيم.
    private val http = client.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build()
    private val ledgerFile = File(target.path + ".seg")
    private val segments = ArrayList<Segment>()
    private val busy = HashSet<Segment>()
    private val alive = AtomicInteger()
    private var size = -1L
    private var tag: String? = null
    private var modified: String? = null

    suspend fun run(): Long = withContext(Dispatchers.IO) {
        target.parentFile?.mkdirs()
        val remote = retrying { probe(http, url, headers) }
        size = remote.size
        tag = remote.tag
        modified = remote.modified
        // رابط منتهٍ أو شبكة تطلب تسجيل دخول تردّ بصفحة، ولا يصح أن تُحفظ مكان الملف.
        if (remote.html && !allowHtml) throw LinkExpired(403)
        if (size == 0L) {
            target.writeBytes(ByteArray(0))
            return@withContext 0
        }
        if (!remote.ranges) {
            if (ledgerFile.exists()) throw FileChanged()
            return@withContext single()
        }
        if (expectedSize > 0 && expectedSize != size) throw FileChanged()
        prepare()

        RandomAccessFile(target, "rw").use { file ->
            fun save() {
                // المواضع أولًا ثم إفراغ القرص: انقطاع التيار بينهما يعيد بضعة بايتات ولا يترك فجوة.
                val copy = snapshot()
                file.channel.force(false)
                val tmp = File(ledgerFile.path + ".tmp")
                tmp.writeText(json.encodeToString(Ledger.serializer(), Ledger(size, tag, copy, modified)))
                tmp.renameTo(ledgerFile)
            }
            save()
            try {
                cancellable { track ->
                    val reporter = launch {
                        var n = 0
                        while (true) {
                            report()
                            delay(300)
                            if (++n % 7 == 0) save()
                        }
                    }
                    coroutineScope {
                        val workers = connections.coerceIn(1, MAX_CONNECTIONS)
                        alive.set(workers)
                        repeat(workers) { launch { worker(file, track) } }
                    }
                    reporter.cancel()
                }
            } finally {
                runCatching { save() }
            }
        }
        report()
        val missing = snapshot().sumOf { it.left.coerceAtLeast(0) }
        if (missing > 0 || target.length() != size) throw IOException("incomplete: $missing")
        ledgerFile.delete()
        size
    }

    private fun prepare() {
        val saved = runCatching { json.decodeFromString(Ledger.serializer(), ledgerFile.readText()) }.getOrNull()
        val same = saved != null && saved.size == size && (saved.tag == null || tag == null || saved.tag == tag) &&
            (saved.modified == null || modified == null || saved.modified == modified) && target.length() == size
        if (same) {
            segments += saved.segments
        } else {
            val free = target.parentFile?.usableSpace ?: Long.MAX_VALUE
            if (free < size + RESERVE) throw NoSpace()
            ledgerFile.delete()
            RandomAccessFile(target, "rw").use { it.setLength(size) }
            segments += split(size, connections)
        }
    }

    private fun snapshot() = synchronized(segments) { segments.map { it.copy() } }

    private fun report() {
        val copy = snapshot()
        progress.update(size - copy.sumOf { it.left.coerceAtLeast(0) }, size, copy)
    }

    private fun take(): Segment? = synchronized(segments) {
        val idle = segments.firstOrNull { it !in busy && it.left > 0 }
        if (idle != null) {
            busy += idle
            return idle
        }
        val big = busy.maxByOrNull { it.left } ?: return null
        if (big.left < minSplit * 2) return null
        val mid = big.pos + big.left / 2
        val fresh = Segment(mid, big.end, mid)
        big.end = mid - 1
        segments.add(segments.indexOf(big) + 1, fresh)
        busy += fresh
        fresh
    }

    private suspend fun worker(file: RandomAccessFile, track: (Call) -> Unit) {
        while (true) {
            val s = take() ?: break
            try {
                fetch(s, file, track)
            } catch (e: Refused) {
                // الخادم يرفض هذا العدد من الاتصالات: نقلّله ونكمل بالباقي.
                if (alive.decrementAndGet() > 0) return
                throw HttpFailed(429)
            } finally {
                synchronized(segments) { busy -= s }
            }
        }
        alive.decrementAndGet()
    }

    private class Refused : IOException()

    private suspend fun fetch(s: Segment, file: RandomAccessFile, track: (Call) -> Unit) {
        val buffer = ByteArray(BUFFER)
        var failures = 0
        while (s.left > 0) {
            currentCoroutineContext().ensureActive()
            val before = s.pos
            try {
                val to = minOf(s.end, before + CHUNK - 1)
                http.request(url, headers, "bytes=$before-$to", tag).also(track).execute().use { r ->
                    when (r.code) {
                        206 -> Unit
                        200, 416 -> throw FileChanged()
                        429, 503 -> if (alive.get() > 1) throw Refused() else throw HttpFailed(r.code)
                        in DEAD -> throw LinkExpired(r.code)
                        else -> throw HttpFailed(r.code)
                    }
                    val from = r.header("Content-Range")?.substringAfter(' ')?.substringBefore('-')?.trim()?.toLongOrNull()
                    if (from != before) throw FileChanged()
                    val input = r.body.byteStream()
                    while (true) {
                        val room = s.left
                        if (room <= 0) break
                        val n = input.read(buffer, 0, minOf(room, buffer.size.toLong()).toInt())
                        if (n < 0) break
                        limit.take(n)
                        val bytes = ByteBuffer.wrap(buffer, 0, n)
                        var at = s.pos
                        while (bytes.hasRemaining()) at += file.channel.write(bytes, at)
                        s.pos = at
                        currentCoroutineContext().ensureActive()
                    }
                }
                failures = 0
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (e is LinkExpired || e is FileChanged || e is Refused || e.isDiskFull()) throw e.asDisk()
                failures = if (s.pos > before) 1 else failures + 1
                if (failures > MAX_FAILURES) throw e
                delay(retryDelay * failures)
            }
        }
    }

    /** خادم لا يدعم الإكمال: اتصال واحد من البداية. */
    private suspend fun single(): Long = retrying {
        cancellable { track ->
            http.request(url, headers, null).also(track).execute().use { r ->
                if (r.code in DEAD) throw LinkExpired(r.code)
                if (!r.isSuccessful) throw HttpFailed(r.code)
                val total = r.header("Content-Length")?.toLongOrNull() ?: -1
                if (total > 0 && (target.parentFile?.usableSpace ?: Long.MAX_VALUE) < total + RESERVE) throw NoSpace()
                var done = 0L
                var shown = 0L
                try {
                    target.outputStream().use { out ->
                        val buffer = ByteArray(BUFFER)
                        val input = r.body.byteStream()
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            limit.take(n)
                            out.write(buffer, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - shown > 300) {
                                shown = now
                                progress.update(done, total, emptyList())
                            }
                            currentCoroutineContext().ensureActive()
                        }
                    }
                } catch (e: IOException) {
                    throw e.asDisk()
                }
                if (total > 0 && done != total) throw IOException("unexpected end of stream")
                progress.update(done, done, emptyList())
                done
            }
        }
    }

    private suspend fun <T> retrying(block: suspend () -> T): T {
        var n = 0
        while (true) {
            try {
                return block()
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                val final = e is LinkExpired || e is NoSpace || (e is HttpFailed && e.code !in setOf(429, 500, 502, 503, 504))
                if (final || ++n > 3) throw e
                delay(retryDelay * n)
            }
        }
    }

    companion object {
        const val MAX_CONNECTIONS = 16
        private const val BUFFER = 64 * 1024
        private const val MAX_FAILURES = 6
        const val RESERVE = 50L shl 20

        // يوتيوب يخنق الطلب الأكبر من 10 ميغابايت، وغيره لا يتأثر بهذا الحد.
        private const val CHUNK = 10L shl 20
        private val json = Json { ignoreUnknownKeys = true }

        fun split(size: Long, parts: Int, least: Long = 512 * 1024): List<Segment> {
            val n = minOf(parts, MAX_CONNECTIONS, (size / least).coerceAtMost(64).toInt()).coerceAtLeast(1)
            val each = size / n
            return (0 until n).map { i -> Segment(i * each, if (i == n - 1) size - 1 else (i + 1) * each - 1, i * each) }
        }
    }
}
