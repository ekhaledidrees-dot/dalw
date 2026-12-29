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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** الأعداد الوحيدة التي تخرج من الهاتف: كم ملفًا من كل نوع. لا روابط ولا أسماء ولا مواقع. */
data class Counts(val videos: Long = 0, val images: Long = 0, val audios: Long = 0, val files: Long = 0) {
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

/** متى نذكّر بالدعم: بعد عدة تنزيلات ناجحة، ثم مرة في الشهر على الأكثر، ولا أبدًا لمن طلب ذلك. */
fun supportDue(completed: Int, askedAt: Long, never: Boolean, now: Long): Boolean =
    !never && completed >= ASK_AFTER && now - askedAt >= ASK_EVERY

private const val ASK_AFTER = 6
private const val ASK_EVERY = 30L * 24 * 3600_000

/** نص الرسالة المرسلة إلى موقع صاحب التطبيق. هذا كل ما فيها. */
fun pingBody(id: String, version: String, c: Counts): String = buildJsonObject {
    put("id", id)
    put("v", version)
    put("videos", c.videos)
    put("images", c.images)
    put("audios", c.audios)
    put("files", c.files)
}.toString()

class Tally(context: Context, http: OkHttpClient) {
    private val store = context.getSharedPreferences("tally", Context.MODE_PRIVATE)
    // بلا كعكات: لا شيء يربط الرسالة بتصفح المستخدم.
    private val client = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).build()
    private val sending = AtomicBoolean()

    private val on = MutableStateFlow(store.getBoolean("on", true))
    val sendOn: StateFlow<Boolean> = on

    /** عُرض على المستخدم أن العدد يُرسل. لا إرسال قبل ذلك. */
    var told: Boolean
        get() = store.getBoolean("told", false)
        set(value) = store.edit { putBoolean("told", value) }

    fun setSendOn(value: Boolean) {
        store.edit { putBoolean("on", value) }
        on.value = value
    }

    private fun counts() = Counts(store.getLong("videos", 0), store.getLong("images", 0), store.getLong("audios", 0), store.getLong("files", 0))

    /** رقم عشوائي لا علاقة له بالجهاز، وغايته الوحيدة ألا يُعدّ المستخدم مرتين. */
    private fun id(): String = store.getString("id", null) ?: UUID.randomUUID().toString().also { store.edit { putString("id", it) } }

    @Synchronized
    fun record(paths: List<String>) {
        val c = counts() + paths
        store.edit {
            putLong("videos", c.videos)
            putLong("images", c.images)
            putLong("audios", c.audios)
            putLong("files", c.files)
            putInt("completed", store.getInt("completed", 0) + 1)
        }
    }

    fun dueSupport(): Boolean =
        supportDue(store.getInt("completed", 0), store.getLong("askedAt", 0), store.getBoolean("never", false), System.currentTimeMillis())

    fun askedSupport() = store.edit { putLong("askedAt", System.currentTimeMillis()) }

    fun neverAsk() = store.edit { putBoolean("never", true) }

    /** يرسل الأعداد إن تغيّرت، مرة كل ست ساعات على الأكثر. الفشل صامت ويُعاد لاحقًا. */
    suspend fun send() {
        // نسخة التجربة لا تلوّث الإحصاءات.
        if (BuildConfig.DEBUG || !on.value || !told || !sending.compareAndSet(false, true)) return
        try {
            val now = System.currentTimeMillis()
            val body = pingBody(id(), BuildConfig.VERSION_NAME, counts())
            if (body == store.getString("sent", null) || now - store.getLong("triedAt", 0) < 6 * 3600_000L) return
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
        const val URL = "https://khaledidrees.com/wp-json/dalw/v1/ping"
    }
}
