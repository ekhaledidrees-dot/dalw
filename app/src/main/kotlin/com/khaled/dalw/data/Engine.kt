// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import android.content.Context
import com.khaled.dalw.core.lenient
import com.khaled.dalw.core.arr
import com.khaled.dalw.core.obj
import com.khaled.dalw.core.str
import android.system.Os
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.tukaani.xz.XZInputStream

class Output(val code: Int, val out: String, val err: String)

/**
 * يشغّل المحركات المفتوحة المصدر داخل الهاتف: yt-dlp للفيديو، وgallery-dl للصور، وffmpeg للدمج والتحويل.
 * لكل تشغيل عملية مستقلة تُقتل عند الإلغاء، فلا يوقف عطلها التطبيق.
 */
class Engine(private val context: Context, private val http: OkHttpClient, scope: CoroutineScope, private val route: Route4, private val tunnel: () -> Boolean = { false }) {
    private val bin = File(context.applicationInfo.nativeLibraryDir)
    private val root = File(context.noBackupFilesDir, "engine")
    private val python = File(root, "python")
    private val pointer = File(root, "current")
    private val setup = Mutex()

    @Volatile private var unpacked = false
    private val gate = Mutex()

    private val site get() = File(root, pointer.readText().trim())

    init {
        scope.launch(Dispatchers.IO) { if (runCatching { prepare() }.getOrDefault(false)) warm(site) }
    }

    suspend fun awaitReady() {
        if (!unpacked) prepare()
    }

    /** ما فشل لضيق المساحة يُعاد مع الرابط التالي، ولا يبقى معطلًا حتى إغلاق التطبيق. */
    private suspend fun prepare(): Boolean = withContext(Dispatchers.IO) {
        setup.withLock {
            if (unpacked) return@withLock false
            try {
                unpack().also { unpacked = true }
            } catch (e: IOException) {
                throw IOException("engine: ${e.message}", e)
            }
        }
    }

    /** يعيد true إن فُك شيء جديد. */
    private fun unpack(): Boolean {
        root.mkdirs()
        // ما خلّفته النسخ السابقة: ffmpeg صار ملفًا واحدًا لا يحتاج فكًا.
        File(root, "ffmpeg").deleteRecursively()
        root.listFiles { f -> f.name.endsWith(".zip.so.size") }?.forEach { it.delete() }
        var fresh = unpackPython()
        val bundled = context.assets.list("engine").orEmpty().filter { it.endsWith(".whl") }.sorted()
        val stamp = bundled.joinToString("\n")
        val mark = File(root, "bundled")
        // تحديث التطبيق قد يحمل محركًا أحدث أو أقدم مما نزّله المستخدم؛ نأخذ الأحدث.
        if (!pointer.exists() || !site.isDirectory || (mark.takeIf { it.exists() }?.readText() != stamp && newer(bundled))) {
            val dir = File(root, "site-${System.currentTimeMillis()}")
            bundled.forEach { name -> context.assets.open("engine/$name").use { unzip(it.readBytes(), dir) } }
            activate(dir)
            fresh = true
        }
        mark.writeText(stamp)
        // النسخ القديمة تُحذف هنا لا وقت التحديث، فقد يكون تنزيل جارٍ ما زال يقرأ منها.
        root.listFiles { f -> f.name.startsWith("site-") && f.name != site.name }?.forEach { it.deleteRecursively() }
        // كعكات ومعلومات مؤقتة بقيت من إغلاق مفاجئ.
        context.cacheDir.listFiles { f -> f.isFile && (f.name.startsWith("ck") || f.name.startsWith("info")) }?.forEach { it.delete() }
        return fresh
    }

    /** بايثون يترجم كل ملف أول مرة يستورده. نفعلها هنا مرة حتى لا ينتظرها أول رابط. */
    private suspend fun warm(site: File) {
        val code = "import yt_dlp, gallery_dl.extractor\ny = yt_dlp.YoutubeDL({'quiet': True})\n" +
            "for n in ('Youtube', 'Instagram', 'TikTok', 'Twitter', 'Facebook', 'Generic'): y.get_info_extractor(n)\n" +
            "list(gallery_dl.extractor.extractors())"
        runCatching { run(listOf("$bin/libpython.so", "-c", code), site, null) }
    }

    private fun newer(bundled: List<String>): Boolean {
        val shipped = bundled.firstOrNull { it.startsWith("yt_dlp-") }?.split('-')?.get(1) ?: return true
        return compareVersions(shipped, versionIn(site, "yt_dlp") ?: "0") >= 0
    }

    /** بايثون مضغوط xz بصيغة يكتبها scripts/fetch_runtime.py: ملف F أو رابط L ثم E في النهاية. */
    private fun unpackPython(): Boolean {
        val source = File(bin, "libpython.xz.so")
        val mark = File(root, "python.size")
        if (python.isDirectory && mark.takeIf { it.exists() }?.readText() == source.length().toString()) return false
        mark.delete()
        python.deleteRecursively()
        val base = python.canonicalPath + File.separator
        DataInputStream(XZInputStream(source.inputStream().buffered()).buffered()).use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val type = input.readByte().toInt().toChar()
                if (type == 'E') break
                val out = File(python, input.readUTF())
                out.parentFile?.mkdirs()
                if (!out.parentFile!!.canonicalPath.plus(File.separator).startsWith(base)) throw IOException("bad entry")
                if (type == 'L') {
                    Os.symlink(input.readUTF(), out.path)
                    continue
                }
                var left = input.readInt()
                out.outputStream().use { file ->
                    while (left > 0) {
                        val n = input.read(buffer, 0, minOf(left, buffer.size))
                        if (n < 0) throw IOException("truncated")
                        file.write(buffer, 0, n)
                        left -= n
                    }
                }
            }
        }
        mark.writeText(source.length().toString())
        return true
    }

    private fun unzip(bytes: ByteArray, dir: File) {
        val base = dir.canonicalPath + File.separator
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val out = File(dir, e.name)
                if (!out.canonicalPath.startsWith(base)) throw IOException("bad entry")
                if (e.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zip.copyTo(it) }
                }
            }
        }
    }

    private fun activate(dir: File) {
        val tmp = File(root, "current.tmp")
        tmp.writeText(dir.name)
        if (!tmp.renameTo(pointer)) throw IOException("rename")
    }

    private fun versionIn(dir: File, pkg: String): String? =
        dir.list()?.firstOrNull { it.startsWith("$pkg-") && it.endsWith(".dist-info") }?.removePrefix("$pkg-")?.removeSuffix(".dist-info")

    suspend fun version(): String {
        awaitReady()
        return versionIn(site, "yt_dlp") ?: "?"
    }

    /** وكيل الشبكة المضبوط في إعدادات الواي فاي يصل إلى التطبيق وحده، فننقله إلى المحركات. */
    private fun proxy(): Map<String, String> {
        val host = System.getProperty("https.proxyHost")?.takeIf { it.isNotBlank() } ?: return emptyMap()
        val address = "http://$host:${System.getProperty("https.proxyPort") ?: "8080"}"
        return mapOf("HTTPS_PROXY" to address, "HTTP_PROXY" to address, "NO_PROXY" to "localhost,127.0.0.1")
    }

    private fun environment(pythonPath: File): Map<String, String> = proxy() + mapOf(
        "LD_LIBRARY_PATH" to "$python/usr/lib",
        // aria2 يرفض أن يبدأ إن لم يجد هذا المجلد، ومساره المبني داخل OpenSSL ليس على هاتفنا.
        "OPENSSL_MODULES" to "$python/usr/lib/ossl-modules",
        "SSL_CERT_FILE" to "$python/usr/etc/tls/cert.pem",
        "REQUESTS_CA_BUNDLE" to "$python/usr/etc/tls/cert.pem",
        "PATH" to "${System.getenv("PATH")}:$bin",
        "PYTHONHOME" to "$python/usr",
        "PYTHONPATH" to pythonPath.path,
        "PYTHONIOENCODING" to "utf-8",
        "PYTHONUTF8" to "1",
        "HOME" to root.path,
        "XDG_CONFIG_HOME" to root.path,
        "TMPDIR" to context.cacheDir.path,
    )

    suspend fun ytdlp(args: List<String>, onLine: ((String) -> Unit)? = null): Output {
        awaitReady()
        val base = listOf(
            "-m", "yt_dlp", "--ignore-config", "--cache-dir", File(context.cacheDir, "yt-dlp").path, "--no-colors", "--no-update", "--socket-timeout", if (tunnel()) "12" else "20",
            "--js-runtimes", "quickjs:$bin/libqjs.so", "--ffmpeg-location", "$bin/libffmpeg.so",
            // ffmpeg المرفق بلا شبكة، فالتنزيل كله على yt-dlp.
            "--downloader", "m3u8:native",
        )
        return run(listOf("$bin/libpython.so") + base + ipv4() + args, site, onLine)
    }

    private suspend fun ipv4(): List<String> = if (proxy().isEmpty() && route.check()) listOf("--force-ipv4") else emptyList()

    suspend fun gallery(args: List<String>, onLine: ((String) -> Unit)? = null): Output {
        awaitReady()
        val base = listOf("-m", "gallery_dl", "--config-ignore", "--no-colors", "--no-input", "-o", "cache.file=null", "--http-timeout", "20", "-R", "3")
        return run(listOf("$bin/libpython.so") + base + ipv4() + args, site, onLine)
    }

    suspend fun aria2(args: List<String>, onLine: ((String) -> Unit)? = null): Output {
        awaitReady()
        val base = listOf("$bin/libaria2.so", "--no-conf", "--enable-color=false", "--ca-certificate=$python/usr/etc/tls/cert.pem", "--disable-ipv6=true")
        return run(base + args, site, onLine)
    }

    suspend fun ffmpeg(args: List<String>, onLine: ((String) -> Unit)? = null): Output {
        awaitReady()
        return run(listOf("$bin/libffmpeg.so", "-hide_banner", "-nostdin", "-y", "-loglevel", "error", "-progress", "pipe:1", "-nostats") + args, site, onLine)
    }

    private suspend fun run(command: List<String>, pythonPath: File, onLine: ((String) -> Unit)?): Output = withContext(Dispatchers.IO) {
        val process = ProcessBuilder(command).apply { environment().putAll(environment(pythonPath)) }.start()
        coroutineScope {
            @OptIn(DelicateCoroutinesApi::class)
            val watcher = launch(Dispatchers.Default, CoroutineStart.ATOMIC) {
                try {
                    awaitCancellation()
                } finally {
                    if (runCatching { process.exitValue() }.isFailure) killTree(process)
                }
            }
            try {
                process.outputStream.close()
                val err = async {
                    val tail = ArrayDeque<String>()
                    // مدة الملف تُكتب أول المخرجات، وملف كثير الفصول يدفعها خارج الأسطر المحفوظة.
                    var duration: String? = null
                    process.errorStream.bufferedReader().forEachLineSafe { line ->
                        if (duration == null && line.trimStart().startsWith("Duration:")) duration = line
                        tail += line.take(600)
                        if (tail.size > 60) tail.removeFirst()
                    }
                    listOfNotNull(duration?.takeIf { it !in tail }).plus(tail).joinToString("\n")
                }
                val out = StringBuilder()
                process.inputStream.bufferedReader().forEachLineSafe { line -> if (onLine != null) onLine(line) else out.append(line).append('\n') }
                val code = process.waitFor()
                val log = err.await()
                currentCoroutineContext().ensureActive()
                Output(code, out.toString(), log)
            } finally {
                watcher.cancel()
            }
        }
    }

    /** بايثون قد يشغّل ffmpeg تحته، وقتل الأب وحده يتركه يعمل ويستهلك البيانات. */
    private fun killTree(process: Process) {
        val pid = Regex("pid=(\\d+)").find(process.toString())?.groupValues?.get(1)
        if (pid != null) {
            val parents = File("/proc").listFiles { f -> f.name.all(Char::isDigit) }.orEmpty().mapNotNull { f ->
                // الحقل الرابع هو الأب، بعد اسم بين قوسين قد يحوي مسافات.
                runCatching { f.name to File(f, "stat").readText().substringAfterLast(')').trim().split(' ')[1] }.getOrNull()
            }
            fun kill(parent: String) {
                for ((child, owner) in parents) if (owner == parent) {
                    kill(child)
                    runCatching { android.os.Process.killProcess(child.toInt()) }
                }
            }
            kill(pid)
        }
        process.destroy()
    }

    /** إغلاق العملية يقطع القراءة باستثناء. هذه نهاية عادية لا عطل. */
    private inline fun java.io.BufferedReader.forEachLineSafe(block: (String) -> Unit) {
        try {
            while (true) block(readLine() ?: break)
        } catch (_: IOException) {
        }
    }

    /**
     * يحدّث المحركين من فهرس PyPI الرسمي مع مطابقة بصمة SHA-256.
     * النسخة الجديدة توضع في مجلد جديد وتُجرّب قبل اعتمادها، فالتحديث الفاشل لا يعطّل القديم.
     * يعيد true إن تغيّر شيء.
     */
    suspend fun update(): Boolean = gate.withLock {
        awaitReady()
        withContext(Dispatchers.IO) {
            val old = site
            val (yt, ytFile) = latest("yt-dlp")
            val (gallery, galleryFile) = latest("gallery-dl")
            val wanted = ArrayList<Pair<String, Wheel>>()
            if (compareVersions(yt, versionIn(old, "yt_dlp") ?: "0") > 0) {
                wanted += "yt_dlp" to ytFile
                // قطعة فك يوتيوب مرتبطة بإصدار محدد يذكره yt-dlp نفسه.
                val ejs = ytFile.requires.firstNotNullOfOrNull { Regex("^yt-dlp-ejs==([\\w.]+)").find(it)?.groupValues?.get(1) }
                if (ejs != null && ejs != versionIn(old, "yt_dlp_ejs")) wanted += "yt_dlp_ejs" to release("yt-dlp-ejs", ejs).second
            }
            if (compareVersions(gallery, versionIn(old, "gallery_dl") ?: "0") > 0) wanted += "gallery_dl" to galleryFile
            if (wanted.isEmpty()) return@withContext false

            val dir = File(root, "site-${System.currentTimeMillis()}")
            try {
                old.listFiles()?.filter { f -> wanted.none { (pkg, _) -> f.name == pkg || f.name.startsWith("$pkg-") } }
                    ?.forEach { it.copyRecursively(File(dir, it.name)) }
                for ((_, wheel) in wanted) unzip(fetch(wheel), dir)
                for (module in listOf("yt_dlp", "gallery_dl")) {
                    val test = run(listOf("$bin/libpython.so", "-m", module, "--version"), dir, null)
                    if (test.code != 0) throw IOException("engine test failed: ${test.err.takeLast(200)}")
                }
                activate(dir)
            } catch (e: Throwable) {
                dir.deleteRecursively()
                throw e
            }
            warm(dir)
            true
        }
    }

    private class Wheel(val url: String, val sha256: String, val requires: List<String>)

    private fun latest(name: String) = release(name, null)

    private fun release(name: String, version: String?): Pair<String, Wheel> {
        val url = "https://pypi.org/pypi/$name/" + (if (version != null) "$version/" else "") + "json"
        val body = http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body.string()
        }
        val json = lenient.parseToJsonElement(body) as JsonObject
        val info = json.obj("info")!!
        val file = json.arr("urls").filterIsInstance<JsonObject>().first { it.str("packagetype") == "bdist_wheel" && it.str("filename")!!.endsWith("-none-any.whl") }
        val requires = info.arr("requires_dist").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        return info.str("version")!! to Wheel(file.str("url")!!, file.obj("digests")!!.str("sha256")!!, requires)
    }

    private fun fetch(w: Wheel): ByteArray {
        if (!w.url.startsWith("https://files.pythonhosted.org/")) throw IOException("unexpected host")
        val bytes = http.newCall(Request.Builder().url(w.url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body.bytes()
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        if (!hash.equals(w.sha256, true)) throw IOException("hash mismatch")
        return bytes
    }
}

fun compareVersions(a: String, b: String): Int {
    fun parts(v: String) = Regex("\\d+").findAll(v).map { it.value.toLong() }.toList()
    val x = parts(a)
    val y = parts(b)
    for (i in 0 until maxOf(x.size, y.size)) {
        val c = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
        if (c != 0) return c
    }
    return 0
}
