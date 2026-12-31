// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException

/**
 * نسخة مؤقتة من كل حالة لحظة ظهورها، لأن واتساب قد يحذف الملف بعد المشاهدة بقليل.
 * داخل ذاكرة التطبيق المؤقتة وحدها: لا تظهر في المعرض، وتُمحى بعد يوم. الحفظ في التنزيلات بضغطة المستخدم فقط.
 */
class StatusCache(context: Context) {
    private val resolver = context.applicationContext.contentResolver
    private val root = File(context.cacheDir, "statuses")
    private val images = File(root, "i")
    private val videos = File(root, "v")

    /** حجم كل ملف حين نُسخ: فيديو ما زال ينزل يكبر، فنعيد نسخه. */
    private val taken = HashMap<String, Long>()

    /** ينسخ ما لم يُنسخ. يعيد true إن أخذ جديدًا. */
    @Synchronized
    fun take(items: List<Status>): Boolean {
        var any = false
        for (s in items) {
            if (s.part < 100) continue
            if (s.uri.scheme == "file" && s.uri.path.orEmpty().startsWith(root.path)) continue
            val target = File(if (s.video) videos else images, s.name)
            if (target.exists() && (taken[s.name] ?: target.length()) == s.size) continue
            if (root.apply { mkdirs() }.usableSpace < s.size + KEEP_FREE) continue
            target.parentFile?.mkdirs()
            val half = File(root, "half")
            try {
                resolver.openInputStream(s.uri)?.use { input -> half.outputStream().use { input.copyTo(it) } } ?: continue
                if (half.length() == 0L) continue
                // نسخة أصغر من التي عندنا تعني أن الملف يُحذف الآن.
                if (target.exists() && half.length() < target.length()) continue
                if (half.renameTo(target)) {
                    target.setLastModified(if (s.at > 0) s.at else System.currentTimeMillis())
                    taken[s.name] = s.size
                    any = true
                }
            } catch (_: IOException) {
                // اختفى الملف أثناء النسخ.
            } catch (_: SecurityException) {
                // سُحب الإذن.
            } finally {
                half.delete()
            }
        }
        return any
    }

    /** ما نُسخ ولم يعد عند واتساب. */
    @Synchronized
    fun list(): List<Status> {
        val now = System.currentTimeMillis()
        fun of(dir: File, video: Boolean) = dir.listFiles().orEmpty().filter { file ->
            (now - file.lastModified() < DAY).also { if (!it) file.delete() }
        }.map { Status(Uri.fromFile(it), it.name, video, it.lastModified(), it.length()) }
        return of(videos, true) + of(images, false)
    }

    private companion object {
        const val DAY = 30L * 3600_000
        const val KEEP_FREE = 300L shl 20
    }
}

/** ما عند واتساب الآن، ثم ما حذفه وبقيت نسخته. */
fun statusUnion(live: List<Status>, kept: List<Status>): List<Status> {
    val names = live.map { it.name }.toSet()
    return statusOnce(statusVideosFirst(live + kept.filter { it.name !in names }))
}
