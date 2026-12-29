// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import android.content.Context
import android.os.Build
import com.khaled.dalw.BuildConfig
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private val LINK = Regex("""(?i)(?:https?://|magnet:|www\.)[^\s'"]+""")
private val PATH = Regex("""/(?:storage|data|sdcard)/[^\n'"]*""")
private val ID = Regex("""\[([A-Za-z:_+-]+)] [^\s:]+:""")

/** يحذف من التقرير ما قد يدل على ما نزّله المستخدم: الروابط والمسارات ومعرّفات المقاطع. */
fun scrub(text: String): String =
    text.replace(LINK, "<link>").replace(PATH, "<path>").replace(ID) { "[${it.groupValues[1]}] <id>:" }.take(4000)

fun feedbackBody(kind: String, text: String, contact: String, report: String, version: String, android: Int, device: String): String = buildJsonObject {
    put("kind", kind)
    put("text", text.trim().take(3000))
    put("contact", contact.trim().take(120))
    put("report", report.take(4000))
    put("v", version)
    put("android", android)
    put("device", device.take(60))
}.toString()

/** رسائل المستخدم وتقارير الأعطال. لا يخرج شيء منها إلا حين يضغط «إرسال». */
class Feedback(context: Context, http: OkHttpClient) {
    private val client = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).build()
    private val crash = File(context.filesDir, "crash.txt")

    /** يحفظ أثر الانهيار على الهاتف، ليُعرض إرساله في التشغيل التالي. */
    fun watchCrashes() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { crash.writeText(scrub(error.stackTraceToString())) }
            previous?.uncaughtException(thread, error)
        }
    }

    fun lastCrash(): String? = runCatching { crash.takeIf { it.exists() }?.readText() }.getOrNull()

    fun forgetCrash() {
        crash.delete()
    }

    suspend fun send(kind: String, text: String, contact: String, report: String): Boolean = withContext(Dispatchers.IO) {
        val body = feedbackBody(kind, text, contact, report, BuildConfig.VERSION_NAME, Build.VERSION.SDK_INT, "${Build.MANUFACTURER} ${Build.MODEL}")
        try {
            client.newCall(Request.Builder().url(URL).post(body.toRequestBody("application/json".toMediaType())).build()).execute().use { it.isSuccessful }
        } catch (_: IOException) {
            false
        }
    }

    private companion object {
        const val URL = "https://dalw.khaledidrees.com/wp-json/dalw/v1/feedback"
    }
}
