// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.content.getSystemService
import com.khaled.dalw.BuildConfig
import com.khaled.dalw.MainActivity
import com.khaled.dalw.R
import com.khaled.dalw.dalw
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request

/** إصدار أحدث من المثبّت، بملف يناسب معالج الهاتف. */
data class Release(val code: Int, val name: String, val notes: String, val url: String, val sha256: String)

/** المكان الوحيد الذي تُقبل منه التحديثات. */
const val RELEASES = "https://github.com/ekhaledidrees-dot/dalw/raw/apk/"
private const val LATEST = RELEASES + "latest.json"

/** يقرأ ملف آخر إصدار. يعيد null إن لم يكن أحدث، أو لم يناسب المعالج، أو كان الرابط من غير المستودع. */
fun newerRelease(text: String, current: Int, abis: List<String>): Release? = runCatching {
    val o = Json.parseToJsonElement(text).jsonObject
    val code = o.getValue("code").jsonPrimitive.int
    val files = o.getValue("files").jsonObject
    val file = abis.firstNotNullOfOrNull { files[it] }?.jsonObject ?: return null
    val url = file.getValue("url").jsonPrimitive.content
    if (code <= current || !url.startsWith(RELEASES) || ".." in url) return null
    Release(code, o.getValue("name").jsonPrimitive.content, o["notes"]?.jsonPrimitive?.content.orEmpty(), url, file.getValue("sha256").jsonPrimitive.content.lowercase())
}.getOrNull()

/** التحديث خارج المتاجر: يُعرف من المستودع، ويُنزَّل ويُتحقق منه، ثم يثبّته أندرويد فوق القديم فتبقى البيانات. */
class Updates(private val context: Context, http: OkHttpClient) {
    private val store = context.getSharedPreferences("update", Context.MODE_PRIVATE)
    private val client = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).build()
    val found = MutableStateFlow<Release?>(null)

    /** صحيح مرة واحدة: أول تشغيل بعد تثبيت إصدار أحدث فوق الأقدم. */
    fun justUpdated(): Boolean {
        val last = store.getInt("running", 0)
        if (last != BuildConfig.VERSION_CODE) store.edit { putInt("running", BuildConfig.VERSION_CODE) }
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        // من 1.4 فأقدم لا يوجد رقم محفوظ، فيدل عليه تاريخ التثبيت.
        return if (last == 0) info.lastUpdateTime > info.firstInstallTime else last < BuildConfig.VERSION_CODE
    }

    /** مرة كل اثنتي عشرة ساعة على الأكثر. */
    suspend fun check(force: Boolean = false): Release? = withContext(Dispatchers.IO) {
        if (BuildConfig.DEBUG) return@withContext null
        val now = System.currentTimeMillis()
        if (force || now - store.getLong("checkedAt", 0) >= 12 * 3600_000L) {
            try {
                client.newCall(Request.Builder().url(LATEST).build()).execute().use { response ->
                    if (response.isSuccessful) {
                        val text = response.peekBody(64 * 1024).string()
                        store.edit { putString("latest", text).putLong("checkedAt", now) }
                    }
                }
            } catch (_: IOException) {
                // بلا شبكة: نكتفي بما عرفناه سابقًا.
            }
        }
        val release = store.getString("latest", null)?.let { newerRelease(it, BuildConfig.VERSION_CODE, if (BuildConfig.LEGACY) listOf("armeabi-v7a") else Build.SUPPORTED_ABIS.toList()) }
        // «لاحقًا» تؤجل أسبوعًا.
        found.value = release?.takeIf { now - store.getLong("laterAt", 0) >= WEEK }
        release
    }

    fun later() {
        store.edit { putLong("laterAt", System.currentTimeMillis()) }
        found.value = null
    }

    /** ينزّل الملف ويطابق بصمته، ثم يفتح مثبّت النظام. يعيد false عند أي فشل. */
    suspend fun install(release: Release, show: (Int) -> Unit = {}): Boolean = withContext(Dispatchers.IO) {
        try {
            // مثبّت أندرويد 6 فأقل لا يفتح إلا ملفًا في مكان يراه.
            val plain = Build.VERSION.SDK_INT < 24
            val file = File(if (plain) context.externalCacheDir ?: context.cacheDir else context.cacheDir, "update").apply { mkdirs() }.resolve("dalw.apk")
            val digest = MessageDigest.getInstance("SHA-256")
            client.newCall(Request.Builder().url(release.url).build()).execute().use { response ->
                if (!response.isSuccessful) return@withContext false
                response.body.byteStream().use { input ->
                    file.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        val total = response.body.contentLength()
                        var got = 0L
                        while (true) {
                            // من ضغط «لاحقًا» لا يُفاجأ بنافذة التثبيت.
                            ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            digest.update(buffer, 0, n)
                            out.write(buffer, 0, n)
                            got += n
                            if (total > 0) show((got * 100 / total).toInt())
                        }
                    }
                }
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != release.sha256) {
                file.delete()
                return@withContext false
            }
            val uri = if (plain) Uri.fromFile(file) else FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            val open = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            ensureActive()
            context.startActivity(open)
            true
        } catch (_: IOException) {
            false
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            false
        }
    }

    /** تذكير مرة في الأسبوع ما دام التطبيق قديمًا، مهما كثرت الإصدارات. */
    fun announce(release: Release) {
        if (System.currentTimeMillis() - store.getLong("announcedAt", 0) < WEEK) return
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT).setName(context.getString(R.string.channel_update)).build())
        if (!manager.areNotificationsEnabled()) return
        val tap = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        context.getSystemService<NotificationManager>()?.notify(
            NOTICE,
            NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_download)
                .setContentTitle(context.getString(R.string.update_title, release.name))
                .setContentText(context.getString(R.string.update_fixed))
                .setContentIntent(tap).setAutoCancel(true).build(),
        )
        store.edit { putLong("announcedAt", System.currentTimeMillis()) }
    }

    /** فحص يومي ولو لم يُفتح التطبيق. */
    fun schedule() {
        val scheduler = context.getSystemService<JobScheduler>() ?: return
        if (scheduler.allPendingJobs.any { it.id == JOB }) return
        scheduler.schedule(
            JobInfo.Builder(JOB, ComponentName(context, UpdateJob::class.java))
                .setPeriodic(24 * 3600_000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build(),
        )
    }

    private companion object {
        const val WEEK = 7 * 24 * 3600_000L
        const val CHANNEL = "updates"
        const val NOTICE = 71
        const val JOB = 7
    }
}

class UpdateJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        dalw.scope.launch {
            try {
                if (dalw.tally.told) dalw.updates.check(force = true)?.let(dalw.updates::announce)
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = false
}
