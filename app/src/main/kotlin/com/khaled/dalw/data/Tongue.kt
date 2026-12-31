// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.core.content.edit
import androidx.core.os.ConfigurationCompat
import java.util.Locale

/** لغة الواجهة: نص فارغ يتبع الهاتف، أو ar أو en. أندرويد 13 فأحدث يحفظها بنفسه، وقبله نحفظها نحن. */
object Tongue {
    private const val KEY = "tongue"
    private fun store(context: Context) = context.getSharedPreferences(KEY, Context.MODE_PRIVATE)

    fun of(context: Context): String =
        if (Build.VERSION.SDK_INT >= 33) {
            context.getSystemService(LocaleManager::class.java).applicationLocales.let { if (it.isEmpty) "" else it[0].language }
        } else {
            store(context).getString(KEY, "").orEmpty()
        }

    /** يعيد true حين يجب إعادة بناء الشاشة يدويًا. */
    fun set(context: Context, tag: String): Boolean {
        if (Build.VERSION.SDK_INT >= 33) {
            context.getSystemService(LocaleManager::class.java).applicationLocales = if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
            return false
        }
        store(context).edit(commit = true) { putString(KEY, tag) }
        // الإشعارات تُكتب من سياق التطبيق نفسه.
        val app = context.applicationContext.resources
        val config = Configuration(app.configuration)
        config.setLocale(if (tag.isEmpty()) ConfigurationCompat.getLocales(android.content.res.Resources.getSystem().configuration)[0] else Locale.forLanguageTag(tag))
        @Suppress("DEPRECATION")
        app.updateConfiguration(config, app.displayMetrics)
        return true
    }

    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val tag = store(base).getString(KEY, "").orEmpty()
        if (tag.isEmpty()) return base
        return base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) })
    }
}
