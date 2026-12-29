// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import android.content.Context
import androidx.core.content.edit
import com.khaled.dalw.BuildConfig
import com.khaled.dalw.core.Kind
import com.khaled.dalw.core.extOf
import com.khaled.dalw.core.kindOf
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** الأعداد الوحيدة التي تخرج من الهاتف: كم ملفًا من كل نوع، ومجموع حجمها ومدتها. لا روابط ولا أسماء ولا مواقع. */
data class Counts(val videos: Long = 0, val images: Long = 0, val audios: Long = 0, val files: Long = 0, val bytes: Long = 0, val seconds: Long = 0) {
    operator fun plus(paths: List<String>): Counts {
        var c = this
        paths.forEach { p ->
            c = when (kindOf(extOf(p))) {
                Kind.VIDEO -> c.copy(videos = c.videos + 1)
                Kind.IMAGE -> c.copy(images = c.images + 1)
                Kind.AUDIO -> c.copy(audios = c.audios + 1)
                Kind.FILE -> c.copy(files = c.files + 1)
            }
        }
        return c
    }
}

/** متى نذكّر بالدعم: بعد أول تنزيل ناجح، ثم مرة في الأسبوع على الأكثر، ولا أبدًا لمن طلب ذلك. */
fun supportDue(completed: Int, askedAt: Long, never: Boolean, now: Long): Boolean =
    !never && completed >= ASK_AFTER && now - askedAt >= ASK_EVERY

/** دعوة الاقتراحات: كل أسبوعين لمن نزّل شيئًا، ولا تأتي في يوم تذكير الدعم نفسه. */
fun suggestDue(completed: Int, since: Long, supportAskedAt: Long, now: Long): Boolean =
    completed >= ASK_AFTER && now - since >= SUGGEST_EVERY && now - supportAskedAt >= 24 * 3600_000L

private const val SUGGEST_EVERY = 14L * 24 * 3600_000
private const val ASK_AFTER = 1
private const val ASK_EVERY = 7L * 24 * 3600_000

/** نص الرسالة المرسلة إلى موقع صاحب التطبيق. هذا كل ما فيها. */
fun pingBody(id: String, version: String, c: Counts): String = buildJsonObject {
    put("id", id)
    put("v", version)
    put("videos", c.videos)
    put("images", c.images)
    put("audios", c.audios)
    put("files", c.files)
    put("mb", c.bytes / (1024 * 1024))
    put("minutes", c.seconds / 60)
}.toString()

class Tally(context: Context, http: OkHttpClient) {
    private val store = context.getSharedPreferences("tally", Context.MODE_PRIVATE)
    // بلا كعكات: لا شيء يربط الرسالة بتصفح المستخدم.
    private val client = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).build()
    private val sending = AtomicBoolean()

    /** ضغط المستخدم «حسنًا» بعد أن عرف ما يُرسل. لا إرسال قبل ذلك. الرقم يزيد كلما زاد ما يُرسل، فيُسأل من جديد. */
    var told: Boolean
        get() = store.getBoolean("agreed2", false)
        set(value) = store.edit { putBoolean("agreed2", value) }

    private fun counts() = Counts(store.getLong("videos", 0), store.getLong("images", 0), store.getLong("audios", 0), store.getLong("files", 0), store.getLong("bytes", 0), store.getLong("seconds", 0))

    /** رقم عشوائي لا علاقة له بالجهاز، وغايته الوحيدة ألا يُعدّ المستخدم مرتين. */
    private fun id(): String = store.getString("id", null) ?: UUID.randomUUID().toString().also { store.edit { putString("id", it) } }

    @Synchronized
    fun record(paths: List<String>, bytes: Long, seconds: Int) {
        val c = (counts() + paths).let { it.copy(bytes = it.bytes + maxOf(bytes, 0), seconds = it.seconds + maxOf(seconds, 0)) }
        store.edit {
            putLong("videos", c.videos)
            putLong("images", c.images)
            putLong("audios", c.audios)
            putLong("files", c.files)
            putLong("bytes", c.bytes)
            putLong("seconds", c.seconds)
            putInt("completed", store.getInt("completed", 0) + 1)
        }
    }

    /** عُرضت الرحلة التعليمية، أو فتحها المستخدم. */
    var guideSeen: Boolean
        get() = store.getBoolean("guide", false)
        set(value) = store.edit { putBoolean("guide", value) }

    fun dueSupport(): Boolean =
        supportDue(store.getInt("completed", 0), store.getLong("askedAt", 0), store.getBoolean("never", false), System.currentTimeMillis())

    fun dueSuggest(): Boolean {
        val now = System.currentTimeMillis()
        val since = store.getLong("suggestAt", 0)
        // العدّ يبدأ من أول مرة نسأل فيها أنفسنا، لا من التثبيت.
        if (since == 0L) askedSuggest()
        return since != 0L && suggestDue(store.getInt("completed", 0), since, store.getLong("askedAt", 0), now)
    }

    fun askedSuggest() = store.edit { putLong("suggestAt", System.currentTimeMillis()) }

    fun askedSupport() = store.edit { putLong("askedAt", System.currentTimeMillis()) }

    fun neverAsk() = store.edit { putBoolean("never", true) }

    /** يرسل الأعداد إن تغيّرت، مرة كل اثنتي عشرة ساعة على الأكثر. الفشل صامت ويُعاد لاحقًا. */
    suspend fun send() {
        // نسخة التجربة لا تلوّث الإحصاءات.
        if (BuildConfig.DEBUG || !told || !sending.compareAndSet(false, true)) return
        try {
            val now = System.currentTimeMillis()
            val body = pingBody(id(), BuildConfig.VERSION_NAME, counts())
            if (body == store.getString("sent", null) || now - store.getLong("triedAt", 0) < 12 * 3600_000L) return
            store.edit { putLong("triedAt", now) }
            withContext(Dispatchers.IO) {
                val request = Request.Builder().url(URL).post(body.toRequestBody("application/json".toMediaType())).build()
                client.newCall(request).execute().use { if (it.isSuccessful) store.edit { putString("sent", body) } }
            }
        } catch (_: IOException) {
            // لا شبكة أو الموقع متوقف: لا يعني المستخدم بشيء.
        } finally {
            sending.set(false)
        }
    }

    private companion object {
        const val URL = "https://dalw.khaledidrees.com/wp-json/dalw/v1/ping"
    }
}
