// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import com.khaled.dalw.core.FileChanged
import com.khaled.dalw.core.LinkExpired
import com.khaled.dalw.core.SegmentedDownload
import com.khaled.dalw.core.SpeedLimit
import com.khaled.dalw.core.probe
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class SegmentedTest {
    private val body = Random(7).nextBytes(12 * 1024 * 1024 + 321)
    private lateinit var server: MockWebServer
    private lateinit var dir: File
    private val served = AtomicLong()
    private val open = AtomicInteger()
    private val peak = AtomicInteger()
    private var tag = "\"v1\""
    private var ranges = true
    private var throttle = 0L
    private var hook: (RecordedRequest, Long) -> MockResponse? = { _, _ -> null }
    private val client = OkHttpClient()

    @Before
    fun up() {
        dir = File.createTempFile("seg", "").apply { delete(); mkdirs() }
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val m = Regex("bytes=(\\d+)-(\\d+)").find(request.headers["Range"] ?: "")
                if (!ranges || m == null) return MockResponse.Builder().body(Buffer().write(body)).build()
                val from = m.groupValues[1].toLong()
                hook(request, from)?.let { return it }
                if (request.headers["If-Range"].let { it != null && it != tag }) return MockResponse.Builder().body(Buffer().write(body)).build()
                val to = minOf(m.groupValues[2].toLong(), body.size - 1L)
                val part = body.copyOfRange(from.toInt(), to.toInt() + 1)
                served.addAndGet(part.size.toLong())
                peak.accumulateAndGet(open.incrementAndGet(), ::maxOf)
                val b = MockResponse.Builder().code(206).addHeader("ETag", tag).addHeader("Content-Range", "bytes $from-$to/${body.size}").body(Buffer().write(part))
                if (throttle > 0 && part.size > 1) b.throttleBody(throttle, 20, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (part.size == 1) open.decrementAndGet()
                return b.build()
            }
        }
        server.start()
    }

    @After
    fun down() {
        server.close()
        dir.deleteRecursively()
    }

    private fun job(n: Int = 8, target: File = File(dir, "f"), path: String = "/f", limit: SpeedLimit = SpeedLimit(), progress: (Long) -> Unit = {}) =
        SegmentedDownload(client, server.url(path).toString(), emptyMap(), target, n, limit, retryDelay = 5) { done, _, _ -> progress(done) }

    @Test
    fun `parts join into the same file`() = runBlocking {
        val f = File(dir, "f")
        assertEquals(body.size.toLong(), job().run())
        assertArrayEquals(body, f.readBytes())
        assertFalse(File(dir, "f.seg").exists())
    }

    @Test
    fun `resumes after cancel without starting over`() = runBlocking {
        throttle = 64 * 1024
        var seen = 0L
        val run = launch(Dispatchers.IO) { job(4) { seen = it }.run() }
        while (seen < 5_000_000) delay(10)
        run.cancelAndJoin()
        assertTrue(File(dir, "f.seg").exists())
        throttle = 0
        served.set(0)
        job(4).run()
        assertArrayEquals(body, File(dir, "f").readBytes())
        assertTrue("re-downloaded ${served.get()}", served.get() < body.size - 4_000_000)
    }

    @Test
    fun `cancel is quick even when the server stalls`() = runBlocking {
        throttle = 1024
        val run = launch(Dispatchers.IO) { job(4).run() }
        delay(500)
        val t = System.currentTimeMillis()
        run.cancelAndJoin()
        assertTrue(System.currentTimeMillis() - t < 1500)
    }

    @Test
    fun `server without ranges uses one stream`() = runBlocking {
        ranges = false
        job().run()
        assertArrayEquals(body, File(dir, "f").readBytes())
    }

    @Test
    fun `broken connections are retried from where they stopped`() = runBlocking {
        val n = AtomicInteger()
        hook = { _, from ->
            if (from > 0 && n.incrementAndGet() % 3 == 1 && n.get() < 20) {
                val end = minOf(from + 300_000, body.size.toLong())
                MockResponse.Builder().code(206).addHeader("ETag", tag).addHeader("Content-Range", "bytes $from-${body.size - 1}/${body.size}")
                    .body(Buffer().write(body.copyOfRange(from.toInt(), end.toInt()))).setHeader("Content-Length", body.size - from).onResponseEnd(SocketEffect.ShutdownConnection).build()
            } else null
        }
        job().run()
        assertArrayEquals(body, File(dir, "f").readBytes())
    }

    @Test
    fun `fewer connections when the server refuses many`() = runBlocking {
        val now = AtomicInteger()
        hook = { r, _ -> if (r.headers["Range"] != "bytes=0-0" && now.incrementAndGet() in 3..8) MockResponse(code = 429) else null }
        job(8).run()
        assertArrayEquals(body, File(dir, "f").readBytes())
    }

    @Test
    fun `expired link stops and a fresh link continues`() = runBlocking {
        val n = AtomicInteger()
        hook = { r, from -> if (r.target == "/old" && from > 0 && n.incrementAndGet() > 1) MockResponse(code = 403) else null }
        throttle = 256 * 1024
        try {
            job(3, path = "/old").run()
            fail()
        } catch (e: LinkExpired) {
            assertEquals(403, e.code)
        }
        throttle = 0
        served.set(0)
        job(3, path = "/new").run()
        assertArrayEquals(body, File(dir, "f").readBytes())
    }

    @Test
    fun `a changed file is never mixed with the old one`() = runBlocking {
        val n = AtomicInteger()
        hook = { r, _ -> if (r.headers["Range"] != "bytes=0-0" && n.incrementAndGet() == 3) { tag = "\"v2\"" }; null }
        try {
            job(4).run()
            fail()
        } catch (_: FileChanged) {
        }
        job(4).run()
        assertArrayEquals(body, File(dir, "f").readBytes())
    }

    @Test
    fun `idle connections take work from the slowest part`() = runBlocking {
        val slow = AtomicInteger()
        hook = { _, from ->
            if (from == 0L && slow.incrementAndGet() == 2) {
                MockResponse.Builder().code(206).addHeader("ETag", tag).addHeader("Content-Range", "bytes 0-${body.size - 1}/${body.size}")
                    .body(Buffer().write(body.copyOfRange(0, 6_000_000))).throttleBody(20_000, 100, java.util.concurrent.TimeUnit.MILLISECONDS).build()
            } else null
        }
        val t = System.currentTimeMillis()
        job(2).run()
        assertArrayEquals(body, File(dir, "f").readBytes())
        // جزء بطيء وحده كان سيحتاج نحو 30 ثانية.
        assertTrue("took ${System.currentTimeMillis() - t}", System.currentTimeMillis() - t < 12_000)
    }

    @Test
    fun `speed limit holds`() = runBlocking {
        val limit = SpeedLimit().apply { bytesPerSecond = 6L * 1024 * 1024 }
        val t = System.currentTimeMillis()
        job(4, limit = limit).run()
        val ms = System.currentTimeMillis() - t
        assertTrue("took $ms", ms in 1700..4000)
    }

    @Test
    fun `probe reads size and name`() = runBlocking {
        val r = probe(client, server.url("/f").toString())
        assertEquals(body.size.toLong(), r.size)
        assertTrue(r.ranges)
    }

    @Test
    fun `small files are not split`() {
        assertEquals(1, SegmentedDownload.split(100, 8).size)
        val s = SegmentedDownload.split(10_000_001, 8)
        assertEquals(8, s.size)
        assertEquals(10_000_001L, s.sumOf { it.left })
        assertEquals(10_000_000L, s.last().end)
    }
}
