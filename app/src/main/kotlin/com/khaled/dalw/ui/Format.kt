// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.FileProvider
import com.khaled.dalw.R
import com.khaled.dalw.core.Item
import com.khaled.dalw.core.Kind
import com.khaled.dalw.core.Site
import com.khaled.dalw.core.Trouble
import com.khaled.dalw.core.extOf
import com.khaled.dalw.core.hostOf
import com.khaled.dalw.data.Hold
import java.io.File
import java.util.Locale

fun sizeText(c: Context, bytes: Long): String {
    val units = listOf(R.string.unit_kb, R.string.unit_mb, R.string.unit_gb)
    var v = bytes / 1024.0
    var i = 0
    while (v >= 1000 && i < 2) {
        v /= 1024
        i++
    }
    if (i == 0 && bytes > 0 && v < 1) v = 1.0
    val n = if (v < 10 && i > 0) String.format(Locale.US, "%.1f", v) else String.format(Locale.US, "%.0f", v)
    return "$n ${c.getString(units[i])}"
}

fun speedText(c: Context, perSecond: Long): String = c.getString(R.string.per_second, sizeText(c, perSecond))

fun percentText(p: Int): String = "$p%"

fun etaText(c: Context, seconds: Long): String = when {
    seconds < 60 -> c.getString(R.string.eta_seconds, "${seconds.coerceAtLeast(1)}")
    seconds < 3600 -> c.getString(R.string.eta_minutes, "${(seconds + 59) / 60}")
    else -> c.getString(R.string.eta_hours, "${seconds / 3600}", "${seconds % 3600 / 60}")
}

fun clockText(seconds: Int): String =
    if (seconds >= 3600) String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, seconds % 3600 / 60, seconds % 60)
    else String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)

/** يعزل عنوانًا قد يبدأ بحرف لاتيني حتى لا يقلب ترتيب السطر العربي حوله. */
fun isolated(text: String) = "\u2068$text\u2069"

private val SITE_NAMES = mapOf(
    Site.YOUTUBE to R.string.site_youtube, Site.INSTAGRAM to R.string.site_instagram, Site.FACEBOOK to R.string.site_facebook, Site.X to R.string.site_x,
    Site.TIKTOK to R.string.site_tiktok, Site.THREADS to R.string.site_threads, Site.PINTEREST to R.string.site_pinterest, Site.REDDIT to R.string.site_reddit,
    Site.SNAPCHAT to R.string.site_snapchat,
)

fun siteText(c: Context, site: Site): String = c.getString(SITE_NAMES.getValue(site))

fun siteText(c: Context, url: String): String = Site.of(url)?.let { siteText(c, it) } ?: hostOf(url)

fun holdText(c: Context, hold: Hold): String = c.getString(
    when (hold) {
        Hold.STORAGE -> R.string.hold_storage
        Hold.OFFLINE -> R.string.hold_offline
        Hold.WIFI -> R.string.hold_wifi
        Hold.HOURS -> R.string.hold_hours
        Hold.NONE -> R.string.queued
    },
)

fun troubleText(t: Trouble): Int = when (t) {
    Trouble.NETWORK -> R.string.trouble_network
    Trouble.LOGIN -> R.string.trouble_login
    Trouble.GONE -> R.string.trouble_gone
    Trouble.UNSUPPORTED -> R.string.trouble_unsupported
    Trouble.SPACE -> R.string.trouble_space
    Trouble.DRM -> R.string.trouble_drm
    Trouble.BLOCKED -> R.string.trouble_blocked
    Trouble.LIVE -> R.string.trouble_live
    Trouble.NOGAIN -> R.string.trouble_nogain
    Trouble.NOPEERS -> R.string.trouble_nopeers
    Trouble.QUOTA -> R.string.trouble_quota
    Trouble.UNKNOWN -> R.string.trouble_unknown
}

fun troubleText(c: Context, item: Item): String = c.getString(troubleText(item.trouble ?: Trouble.UNKNOWN))

fun kindIcon(kind: Kind): Int = when (kind) {
    Kind.VIDEO -> R.drawable.ic_video
    Kind.AUDIO -> R.drawable.ic_audio
    Kind.IMAGE -> R.drawable.ic_image
    Kind.FILE -> R.drawable.ic_file
}

private fun uriOf(c: Context, path: String): Uri? =
    File(path).takeIf { it.exists() }?.let { runCatching { FileProvider.getUriForFile(c, "${c.packageName}.files", it) }.getOrNull() }

private fun mimeOf(path: String) = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extOf(path)) ?: "application/octet-stream"

fun openIntent(c: Context, item: Item): Intent? = item.files.firstOrNull()?.let { openIntent(c, it) }

private fun openIntent(c: Context, path: String): Intent? {
    val uri = uriOf(c, path) ?: return null
    return Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeOf(path)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
}

fun open(c: Context, item: Item) = launch(c, openIntent(c, item))

fun open(c: Context, path: String) = launch(c, openIntent(c, path))

fun share(c: Context, item: Item) = shareFiles(c, item.files)

fun sendFile(c: Context, path: String) = shareFiles(c, listOf(path))

private fun shareFiles(c: Context, files: List<String>) {
    val uris = ArrayList(files.mapNotNull { uriOf(c, it) })
    if (uris.isEmpty()) return launch(c, null)
    val mimes = files.map(::mimeOf).distinct()
    val type = mimes.singleOrNull() ?: mimes.map { it.substringBefore('/') }.distinct().singleOrNull()?.let { "$it/*" } ?: "*/*"
    val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
    send.type = type
    send.clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    launch(c, Intent.createChooser(send, null))
}

private fun launch(c: Context, intent: Intent?) {
    if (intent == null) return Toast.makeText(c, R.string.file_missing, Toast.LENGTH_SHORT).show()
    try {
        c.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(c, R.string.no_app, Toast.LENGTH_SHORT).show()
    }
}

/** رابط أُضيف دون فحص لا عنوان له بعد. */
val Item.label get() = title.ifBlank { shown }.ifBlank { url.substringAfter("://") }

/** بداية السطر بحسب الشاشة لا بحسب لغة العنوان: عنوان إنجليزي في قائمة عربية يبقى إلى اليمين. */
@Composable
fun leading() = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left
