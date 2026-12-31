// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import com.khaled.dalw.core.FileChanged
import com.khaled.dalw.core.HttpFailed
import com.khaled.dalw.core.Item
import com.khaled.dalw.core.LinkExpired
import com.khaled.dalw.core.Live
import com.khaled.dalw.core.NoSpace
import com.khaled.dalw.core.Phase
import com.khaled.dalw.core.SpeedLimit
import com.khaled.dalw.core.State
import com.khaled.dalw.core.Trouble
import com.khaled.dalw.core.troubleOf
import java.io.File
import java.time.LocalTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** لماذا لا يعمل الطابور الآن. */
enum class Hold { NONE, STORAGE, OFFLINE, WIFI, HOURS }

enum class Net { NONE, METERED, FREE }

/**
 * طابور التنزيل: يقرر ماذا يعمل الآن بحسب العدد المسموح والشبكة والساعات، ويكمل وحده حين تعود.
 * كل تغيير على القائمة يمر من هنا تحت قفل واحد.
 */
class Downloads(
    private val db: ItemDb,
    private val prefs: Prefs,
    private val runner: () -> Runner,
    private val storage: Storage,
    private val limit: SpeedLimit,
    private val scope: CoroutineScope,
    private val keepAlive: () -> Unit,
    /** يوقظ الهاتف بعد كذا دقيقة ليعيد تقييم الطابور. مؤقت داخل التطبيق ينام معه. */
    private val wakeIn: (Long) -> Unit,
) {
    private val list = MutableStateFlow<List<Item>>(emptyList())
    private val alive = MutableStateFlow<Map<Long, Live>>(emptyMap())
    private val held = MutableStateFlow(Hold.NONE)
    private val finished = MutableSharedFlow<Item>(extraBufferCapacity = 32)
    private val jobs = HashMap<Long, Job>()
    private var net = Net.NONE
    private var lastId = 0L
    private var timer: Job? = null

    // خيط واحد للقاعدة: لو تسابقت الكتابات لبقيت حال قديمة بعد إعادة الفتح.
    private val disk = Dispatchers.IO.limitedParallelism(1)

    /** ذاكرة ممتلئة لا تُسقط التطبيق: السجل يُكتب مع أول تغيير بعدها. */
    private fun write(item: Item) = scope.launch(disk) { runCatching { db.save(item) } }

    val items: StateFlow<List<Item>> = list
    val live: StateFlow<Map<Long, Live>> = alive
    val hold: StateFlow<Hold> = held
    val done: SharedFlow<Item> = finished

    /** يلزم إبقاء الخدمة ما دام في الطابور ما يعمل أو ينتظر. */
    val pending get() = list.value.any { it.state == State.QUEUED || it.state == State.RUNNING }

    fun start() {
        // ما كان يعمل حين أُغلق التطبيق يعود إلى الطابور ويكمل من موضعه.
        val saved = db.load().map { if (it.state == State.RUNNING) it.copy(state = State.QUEUED) else it }
        lastId = saved.maxOfOrNull { it.id } ?: 0
        list.value = saved
        scope.launch(disk) { storage.clearOrphans(saved.filter { it.state != State.DONE }.map { it.id }.toSet()) }
        scope.launch {
            prefs.flow.collect {
                limit.bytesPerSecond = it.speedLimit * 1024L
                pump()
            }
        }
    }

    fun network(now: Net) {
        synchronized(this) { net = now }
        pump()
    }

    /** يعيد تقييم الطابور: بعد منح إذن أو العودة إلى التطبيق. */
    fun poke() = pump()

    @Synchronized
    fun add(make: (Long) -> Item): Long {
        lastId = maxOf(lastId + 1, System.currentTimeMillis())
        val item = make(lastId)
        // الرابط نفسه بالاختيار نفسه وما زال ينزل: لا ننزّله مرتين.
        list.value.firstOrNull { it.url == item.url && it.plan == item.plan && it.state != State.DONE && it.state != State.FAILED }?.let { return it.id }
        list.update { listOf(item) + it }
        write(item)
        pump()
        return item.id
    }

    /** ملف حُفظ من خارج الطابور (حالة واتساب): يظهر في القائمة جاهزًا. */
    @Synchronized
    fun keep(make: (Long) -> Item): Item {
        lastId = maxOf(lastId + 1, System.currentTimeMillis())
        val item = make(lastId).copy(state = State.DONE)
        list.update { listOf(item) + it }
        write(item)
        return item
    }

    fun pause(id: Long) = stop(id) { it.copy(state = State.PAUSED) }

    @Synchronized
    fun resume(id: Long) {
        change(id) { it.copy(state = State.QUEUED, trouble = null, detail = null, after = 0) }
        pump()
    }

    /** يقفز إلى رأس الطابور، ويؤخّر أحدث تنزيل جارٍ إن لم يبقَ مكان. */
    @Synchronized
    fun first(id: Long) {
        val rank = (list.value.minOfOrNull { it.rank } ?: 0) - 1
        change(id) { it.copy(state = State.QUEUED, rank = rank, trouble = null, detail = null, after = 0) }
        if (jobs.size >= prefs.now.parallel && id !in jobs) {
            jobs.keys.maxOrNull()?.let { last -> stop(last) { it.copy(state = State.QUEUED) } }
        }
        pump()
    }

    @Synchronized
    fun pauseAll() = list.value.filter { it.state == State.QUEUED || it.state == State.RUNNING }.forEach { pause(it.id) }

    @Synchronized
    fun resumeAll() = list.value.filter { it.state == State.PAUSED }.sortedBy { it.rank }.forEach { resume(it.id) }

    /** يعيد دالة تراجع. الملفات والعمل الجاري لا يُحذفان إلا بعد انتهاء مهلة التراجع. */
    @Synchronized
    fun remove(id: Long, files: Boolean): Removal? {
        val item = list.value.firstOrNull { it.id == id } ?: return null
        jobs[id]?.cancel()
        list.update { all -> all.filter { it.id != id } }
        val back = if (item.state == State.RUNNING) item.copy(state = State.QUEUED) else item
        return Removal(back, files)
    }

    inner class Removal(private val item: Item, private val files: Boolean) {
        private var settled = false

        fun undo() = synchronized(this@Downloads) {
            if (settled) return@synchronized
            settled = true
            list.update { all -> (all + item).sortedByDescending { it.id } }
            pump()
        }

        fun commit() = synchronized(this@Downloads) {
            if (settled) return@synchronized
            settled = true
            scope.launch(disk) {
                runCatching { db.delete(item.id) }
                storage.clearWork(item.id)
                if (files) {
                    val gone = item.files.map(::File)
                    gone.forEach { it.delete() }
                    storage.announce(gone)
                }
            }
        }
    }

    @Synchronized
    private fun change(id: Long, edit: (Item) -> Item): Item? {
        var result: Item? = null
        list.update { all -> all.map { if (it.id == id) edit(it).also { n -> result = n } else it } }
        result?.let { item -> write(item) }
        return result
    }

    @Synchronized
    private fun stop(id: Long, edit: (Item) -> Item) {
        val progress = alive.value[id]
        change(id) { item ->
            val kept = if (progress != null && progress.phase == Phase.DOWNLOADING && progress.total > 0) item.copy(done = progress.done, size = progress.total) else item
            edit(kept)
        }
        jobs[id]?.cancel()
        if (id !in jobs) pump()
    }

    private fun gate(): Hold = when {
        !storage.writable() -> Hold.STORAGE
        net == Net.NONE -> Hold.OFFLINE
        prefs.now.wifiOnly && net != Net.FREE -> Hold.WIFI
        !prefs.now.openAt(LocalTime.now()) -> Hold.HOURS
        else -> Hold.NONE
    }

    /** قلب الطابور. يُستدعى بعد كل تغيير، وتكراره بلا أثر. */
    @Synchronized
    private fun pump() {
        val gate = gate()
        held.value = gate
        var wake = if (prefs.now.hours && pending) prefs.now.minutesToChange(LocalTime.now()) else Long.MAX_VALUE

        if (gate != Hold.NONE) {
            // ما يحتاج الشبكة يعود إلى الانتظار، والعمل على الملفات المحلية يستمر.
            list.value.filter { it.id in jobs && !it.local && it.state == State.RUNNING && alive.value[it.id]?.phase != Phase.PROCESSING }
                .forEach { stop(it.id) { i -> i.copy(state = State.QUEUED) } }
        }
        val now = System.currentTimeMillis()
        list.value.filter { it.state == State.QUEUED && it.after > now }.minOfOrNull { it.after }?.let { next ->
            wake = minOf(wake, (next - now) / 60_000 + 1)
            // والهاتف صاحٍ لا ننتظر المنبه.
            timer?.cancel()
            timer = scope.launch {
                delay(next - now + 1000)
                pump()
            }
        }
        // منبه واحد للأقرب: الثاني كان يمحو الأول.
        if (wake != Long.MAX_VALUE) wakeIn(wake)
        val room = prefs.now.parallel - jobs.size
        list.value.filter { it.state == State.QUEUED && it.id !in jobs && it.after <= now && (gate == Hold.NONE || (it.local && gate != Hold.STORAGE)) }
            .sortedBy { it.rank }.take(room.coerceAtLeast(0)).forEach(::launch)
        if (pending) keepAlive()
    }

    private fun launch(item: Item) {
        val id = item.id
        change(id) { it.copy(state = State.RUNNING, trouble = null, detail = null, after = 0) }
        alive.update { it + (id to Live(done = item.done, total = item.size)) }
        // يبدأ حتمًا: إيقاف يسبق أول تشغيل كان سيترك مكانه محجوزًا إلى الأبد.
        @OptIn(DelicateCoroutinesApi::class)
        jobs[id] = scope.launch(start = CoroutineStart.ATOMIC) {
            try {
                attempt(item)
            } finally {
                withContext(NonCancellable) {
                    synchronized(this@Downloads) {
                        jobs -= id
                        alive.update { it - id }
                        pump()
                    }
                }
            }
        }
    }

    private suspend fun attempt(item: Item) {
        var tries = 0
        var reached = 0L
        while (true) {
            try {
                val r = runner().run(
                    item,
                    show = { live -> alive.update { if (item.id in it) it + (item.id to live) else it } },
                    // العنوان لا يُكتب في القائمة إلا عند النهاية، فلو انقطع التنزيل بقي الفحص يعيد تعيينه.
                    named = { title, thumb -> list.update { all -> all.map { if (it.id == item.id) it.copy(thumb = it.thumb ?: thumb, shown = title) else it } } },
                )
                val size = r.files.sumOf { it.length() }
                // ملف واحد باسمه الذي حُفظ به: «ملف (2)» لا يلتبس بالأول.
                val single = r.files.singleOrNull()?.takeIf { item.local || item.plan is com.khaled.dalw.core.Plan.Direct || r.title == it.name }
                val sort = r.kind ?: r.files.map { com.khaled.dalw.core.kindOf(com.khaled.dalw.core.extOf(it.name)) }.distinct().singleOrNull()
                change(item.id) {
                    it.copy(
                        state = State.DONE, files = r.files.map(File::getPath), size = size, done = size,
                        title = single?.name ?: r.title ?: it.title, thumb = it.thumb ?: r.thumb, missing = r.missing, kind = sort ?: it.kind,
                    )
                }?.let { finished.tryEmit(it) }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Quota) {
                // انتهت الحصة: يعود إلى الطابور ويكمل وحده بعدها.
                val progress = alive.value[item.id]
                change(item.id) {
                    it.copy(state = State.QUEUED, trouble = Trouble.QUOTA, after = System.currentTimeMillis() + e.seconds.coerceIn(60, 24 * 3600) * 1000,
                        done = progress?.done?.takeIf { d -> d > 0 } ?: it.done, size = progress?.total?.takeIf { t -> t > 0 } ?: it.size)
                }
                return
            } catch (e: Exception) {
                val trouble = classify(e)
                val progress = alive.value[item.id]?.done ?: 0
                if (progress > reached) tries = 0
                reached = maxOf(reached, progress)
                if (trouble == Trouble.NETWORK && ++tries <= 3 && gate() == Hold.NONE) {
                    delay(4000L * tries)
                    continue
                }
                val failed = change(item.id) {
                    // انقطاع الشبكة انتظار لا فشل: يكمل وحده حين تعود.
                    if (trouble == Trouble.NETWORK && gate() == Hold.OFFLINE) it.copy(state = State.QUEUED, done = maxOf(progress, it.done), size = alive.value[item.id]?.total?.takeIf { t -> t > 0 } ?: it.size)
                    else it.copy(state = State.FAILED, trouble = if (e is HttpFailed && trouble == Trouble.NETWORK) Trouble.UNKNOWN else trouble, detail = (e as? Failed)?.log?.takeLast(1500) ?: "${e.javaClass.simpleName}: ${e.message}")
                }
                if (failed?.state == State.FAILED) finished.tryEmit(failed)
                return
            }
        }
    }

    private fun classify(e: Exception): Trouble = when (e) {
        is Failed -> e.trouble
        is NoSpace -> Trouble.SPACE
        is LinkExpired -> if (e.code == 404 || e.code == 410) Trouble.GONE else Trouble.BLOCKED
        is HttpFailed -> if (e.code == 429 || e.code == 503) Trouble.BLOCKED else Trouble.NETWORK
        is FileChanged -> Trouble.UNKNOWN
        is java.net.UnknownHostException, is java.net.SocketException, is java.net.SocketTimeoutException, is javax.net.ssl.SSLException -> Trouble.NETWORK
        else -> troubleOf(e.message ?: "")
    }
}
