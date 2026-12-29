// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import android.content.Context
import android.net.Uri
import com.khaled.dalw.data.TORRENT_FILE
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** ينسخ ملف تورنت فتحه المستخدم إلى مجلد التطبيق: إذن قراءته مؤقت. null إن تعذر أو كان كبيرًا. */
suspend fun copyTorrent(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    try {
        val dir = File(context.filesDir, "torrents").apply { mkdirs() }
        val out = File.createTempFile("file", ".torrent", dir)
        val copied = context.contentResolver.openInputStream(uri)?.use { input ->
            out.outputStream().use { output ->
                val buffer = ByteArray(1 shl 16)
                var total = 0
                while (total <= 8 shl 20) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    total += n
                }
                total <= 8 shl 20
            }
        } ?: false
        if (copied) TORRENT_FILE + out.path else null.also { out.delete() }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}
