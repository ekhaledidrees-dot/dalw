// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.webkit.CookieManager
import androidx.core.content.ContextCompat
import com.khaled.dalw.core.Item
import com.khaled.dalw.core.NoSpace
import com.khaled.dalw.core.Site
import com.khaled.dalw.core.extOf
import com.khaled.dalw.core.hostOf
import com.khaled.dalw.core.isDiskFull
import com.khaled.dalw.core.safeName
import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/** سجل التنزيلات. كل صف نص JSON فلا يحتاج حقل جديد إلى ترحيل. */
class ItemDb(context: Context) : SQLiteOpenHelper(context, "items.db", null, 1) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = false }

    override fun onCreate(db: SQLiteDatabase) = db.execSQL("CREATE TABLE items(id INTEGER PRIMARY KEY, body TEXT NOT NULL)")

    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) = Unit

    /** تثبيت إصدار أقدم فوق أحدث لا يمحو السجل ولا يُسقط التطبيق. */
    override fun onDowngrade(db: SQLiteDatabase, from: Int, to: Int) = Unit

    fun load(): List<Item> = readableDatabase.rawQuery("SELECT body FROM items ORDER BY id DESC", null).use { c ->
        buildList { while (c.moveToNext()) runCatching { json.decodeFromString(Item.serializer(), c.getString(0)) }.onSuccess(::add) }
    }

    fun save(item: Item) {
        val row = ContentValues().apply {
            put("id", item.id)
            put("body", json.encodeToString(Item.serializer(), item))
        }
        writableDatabase.insertWithOnConflict("items", null, row, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun delete(id: Long) {
        writableDatabase.delete("items", "id=?", arrayOf(id.toString()))
    }
}

/** أين تُكتب الملفات. كل شيء ينتهي في مجلد التنزيلات العام تحت Dalw، فيبقى بعد حذف التطبيق. */
class Storage(private val context: Context) {
    val folder: File get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Dalw")

    /**
     * العمل الجاري في مجلد التطبيق لا في مجلد التنزيلات: هناك تمر كل عملية عبر فهرس الوسائط،
     * فتفشل الملفات المخفية أحيانًا وتظهر الأجزاء الناقصة في المعرض.
     */
    private val work get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "work")

    fun workDir(id: Long): File = File(work, "$id").apply { mkdirs() }

    fun clearWork(id: Long) {
        File(work, "$id").deleteRecursively()
    }

    fun clearOrphans(keep: Set<Long>) {
        work.listFiles()?.filter { it.name.toLongOrNull()?.let { id -> id !in keep } == true }?.forEach { it.deleteRecursively() }
    }

    /** ينقل ملفًا مكتملًا إلى مجلد التنزيلات باسم غير مستعمل. */
    @Synchronized
    fun publish(source: File, name: String): File {
        folder.mkdirs()
        // مجلد لم يُنشأ مساحته صفر، فيظهر الخطأ كأن الذاكرة ممتلئة.
        if (!folder.isDirectory) throw IOException("no folder")
        val ext = extOf(name)
        val base = safeName(if (ext.isEmpty()) name else name.dropLast(ext.length + 1))
        var n = 1
        fun next() = File(folder, (if (n == 1) base else "$base ($n)") + if (ext.isEmpty()) "" else ".$ext").also { n++ }
        var failure: IOException? = null
        // اسم يبدو حرًا قد يرفضه النظام (سجل قديم لملف حُذف من خارج التطبيق): نجرّب الذي يليه.
        repeat(5) {
            var target = next()
            while (target.exists()) target = next()
            if (source.renameTo(target)) return target
            // باسم مؤقت أولًا: لو أُغلق التطبيق أثناء النسخ لا يبقى ملف ناقص باسم كامل.
            val half = File(folder, "${target.name}.part")
            try {
                if (folder.usableSpace < source.length()) throw NoSpace()
                source.copyTo(half, overwrite = true, bufferSize = 1 shl 20)
                if (!half.renameTo(target)) throw IOException("rename refused")
                source.delete()
                return target
            } catch (e: IOException) {
                half.delete()
                if (e is NoSpace || e.isDiskFull()) throw NoSpace()
                failure = e
            }
        }
        throw failure ?: IOException("publish")
    }

    /** أندرويد 10 فأقدم يحتاج إذنًا للكتابة في مجلد التنزيلات العام. */
    fun writable() = Build.VERSION.SDK_INT > Build.VERSION_CODES.Q ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun announce(files: List<File>) {
        MediaScannerConnection.scanFile(context, files.map { it.path }.toTypedArray(), null, null)
    }
}

/** كعكات المتصفح الداخلي الزائرة فقط، لتنزيل ما التُقط منه. لا حسابات في التطبيق. */
class Cookies {
    val jar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit

        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            runCatching { CookieManager.getInstance().getCookie(url.toString()) }.getOrNull()?.split(';')?.mapNotNull { Cookie.parse(url, it.trim()) }.orEmpty()
    }

    /** مرة واحدة بعد التحديث: تُمحى أي جلسة سُجلت في الإصدار الأول. */
    fun forgetAccounts(context: Context) {
        val prefs = context.getSharedPreferences("upgrade", Context.MODE_PRIVATE)
        if (prefs.getBoolean("signedOut", false)) return
        runCatching {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        }.onSuccess { prefs.edit().putBoolean("signedOut", true).apply() }
    }
}
