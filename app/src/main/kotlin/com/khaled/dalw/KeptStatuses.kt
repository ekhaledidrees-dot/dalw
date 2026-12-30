// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import android.content.Context
import androidx.core.content.edit
import com.khaled.dalw.core.Item
import com.khaled.dalw.core.Kind
import com.khaled.dalw.core.Plan
import com.khaled.dalw.data.Status
import com.khaled.dalw.data.Statuses
import java.io.File

private fun Context.seen() = getSharedPreferences("statuses_seen", Context.MODE_PRIVATE)

/** أسماء الحالات التي ظهرت من قبل. null قبل أول زيارة. */
fun Context.seenStatuses(): Set<String>? = seen().getStringSet("names", null)

fun Context.rememberStatuses(names: Set<String>) {
    if (names != seenStatuses()) seen().edit { putStringSet("names", names) }
}

private fun Context.kept() = getSharedPreferences("statuses", Context.MODE_PRIVATE)

/** اسم الحالة عند واتساب وملفها عندنا. من حذف الملف يستطيع حفظها من جديد. */
fun Context.keptStatuses(): Map<String, String> = kept().all.mapNotNull { (name, path) -> (path as? String)?.takeIf { File(it).exists() }?.let { name to it } }.toMap()

/** نسخة في التنزيلات، تظهر في القائمة الرئيسية وتُعدّ. يعيد مسارها. */
fun App.keepStatus(s: Status): String {
    val file = Statuses.save(this, storage, s)
    kept().edit {
        // الأسماء القديمة اختفت من واتساب، فلا داعي لتذكّرها.
        val known = keptStatuses()
        if (known.size > 500) clear()
        putString(s.name, file.path)
    }
    saved(listOf(file.path), file.length())
    downloads.keep { id ->
        Item(id, "https://web.whatsapp.com/", file.name, if (s.video) Kind.VIDEO else Kind.IMAGE, Plan.Direct(emptyList()), "web.whatsapp.com", file.path, files = listOf(file.path), size = file.length(), done = file.length())
    }
    return file.path
}
