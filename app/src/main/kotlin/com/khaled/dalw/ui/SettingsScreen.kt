// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.ui

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.net.toUri
import android.provider.Settings as SystemSettings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.khaled.dalw.BuildConfig
import com.khaled.dalw.R
import com.khaled.dalw.core.Site
import com.khaled.dalw.data.Look
import com.khaled.dalw.data.Settings
import java.util.Locale
import android.content.ClipData
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.toClipEntry
import com.khaled.dalw.dalw
import com.khaled.dalw.data.Tongue
import java.io.IOException
import com.khaled.dalw.data.Statuses
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

enum class EngineStatus { IDLE, BUSY, FRESH, UPDATED, FAILED }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    s: Settings, engine: String, status: EngineStatus,
    onChange: ((Settings) -> Settings) -> Unit, onEngine: () -> Unit, onBack: () -> Unit,
    onSupport: () -> Unit, onAbout: () -> Unit, onPrivacy: () -> Unit, onGuide: () -> Unit, onFeedback: () -> Unit,
) {
    val context = LocalContext.current
    var credits by remember { mutableStateOf(false) }
    val best = stringResource(R.string.best)
    val none = stringResource(R.string.no_limit)
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings)) },
                navigationIcon = { IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { inner ->
        Column(Modifier.padding(inner).verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)) {
            Go(stringResource(R.string.guide), onGuide)
            Go(stringResource(R.string.feedback), onFeedback)
            Go(stringResource(R.string.support), onSupport)
            Go(stringResource(R.string.about_me), onAbout)
            Go(stringResource(R.string.privacy), onPrivacy)

            Head(stringResource(R.string.section_download))
            Pick(stringResource(R.string.quality), CAPS, s.quality, { if (it == 0) best else "${it}p" }) { v -> onChange { it.copy(quality = v) } }
            Pick(stringResource(R.string.parallel), listOf(1, 2, 3, 4, 5), s.parallel, Int::toString) { v -> onChange { it.copy(parallel = v) } }
            Pick(stringResource(R.string.segments), listOf(1, 4, 8, 16), s.segments, Int::toString) { v -> onChange { it.copy(segments = v) } }

            SiteLinks()

            Head(stringResource(R.string.section_network))
            Toggle(stringResource(R.string.wifi_only), s.wifiOnly) { v -> onChange { it.copy(wifiOnly = v) } }
            Pick(stringResource(R.string.speed_limit), listOf(0, 256, 512, 1024, 2048, 5120), s.speedLimit, { if (it == 0) none else speedText(context, it * 1024L) }) { v -> onChange { it.copy(speedLimit = v) } }
            Toggle(stringResource(R.string.hours), s.hours) { v -> onChange { it.copy(hours = v) } }
            if (s.hours) {
                val hours = (0..23).toList()
                Pick(stringResource(R.string.from), hours, s.fromHour, ::hourText) { v -> onChange { it.copy(fromHour = v) } }
                Pick(stringResource(R.string.to), hours, s.toHour, ::hourText) { v -> onChange { it.copy(toHour = v) } }
            }

            Head(stringResource(R.string.section_app))
            // كل لغة باسمها، ليجدها من لا يقرأ الأخرى.
            val tongues = mapOf("" to stringResource(R.string.language_phone), "ar" to "العربية", "en" to "English")
            Pick(stringResource(R.string.language), tongues.keys.toList(), Tongue.of(context).takeIf { it in tongues } ?: "", tongues::getValue) { v ->
                if (Tongue.set(context, v)) (context as? android.app.Activity)?.recreate()
            }
            val looks = mapOf(Look.SYSTEM to stringResource(R.string.theme_system), Look.LIGHT to stringResource(R.string.theme_light), Look.DARK to stringResource(R.string.theme_dark))
            Pick(stringResource(R.string.theme), Look.entries, s.look, looks::getValue) { v -> onChange { it.copy(look = v) } }
            val note = when (status) {
                EngineStatus.FRESH -> stringResource(R.string.engine_fresh)
                EngineStatus.UPDATED -> stringResource(R.string.engine_updated)
                EngineStatus.FAILED -> stringResource(R.string.trouble_network)
                else -> engine
            }
            Line(stringResource(R.string.engine), note) {
                if (status == EngineStatus.BUSY) CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 3.dp)
                else TextButton(onEngine) { Text(stringResource(R.string.update)) }
            }
            Diagnose()
            Line(stringResource(R.string.version), BuildConfig.VERSION_NAME) { TextButton({ credits = true }) { Text(stringResource(R.string.licenses)) } }
        }
    }
    if (credits) Credits { credits = false }
}

/** نتيجة تُنسخ لتُرسل: ما الذي ينجح على شبكة المستخدم وكم يستغرق. */
@Composable
private fun Diagnose() {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    Line(stringResource(R.string.diagnose), if (done) stringResource(R.string.diagnose_done) else "") {
        if (busy) {
            CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 3.dp)
        } else {
            TextButton({
                busy = true
                done = false
                scope.launch {
                    val app = context.dalw
                    val head = "Dalw ${BuildConfig.VERSION_NAME} · VPN ${app.onVpn()} · IPv4 only ${app.route.check()}\n"
                    val body = try {
                        app.analyzer.diagnose()
                    } catch (e: IOException) {
                        e.message.orEmpty()
                    }
                    clipboard.setClipEntry(ClipData.newPlainText("dalw", head + body + "\n" + withContext(Dispatchers.IO) { Statuses.report(context) }).toClipEntry())
                    busy = false
                    done = true
                }
            }) { Text(stringResource(R.string.run_check)) }
        }
    }
}

private fun hourText(h: Int) = String.format(Locale.US, "%02d:00", h)

@Composable
private fun Head(text: String) =
    Text(text, Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@Composable
private fun Line(title: String, detail: String, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}

/** يفعّل مكوّنًا معطلًا في البيان، ثم يفتح شاشة النظام التي يوافق فيها المستخدم على المواقع. */
@Composable
private fun SiteLinks() {
    val context = LocalContext.current
    val component = remember { ComponentName(context.packageName, "com.khaled.dalw.SiteLinks") }
    var on by remember { mutableStateOf(context.packageManager.getComponentEnabledSetting(component) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) }
    // المفتاح يقول الحقيقة: من عاد دون أن يختار موقعًا لم يُفعّل شيئًا.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 31 && on) {
            val manager = context.getSystemService(android.content.pm.verify.domain.DomainVerificationManager::class.java)
            val hosts = runCatching { manager?.getDomainVerificationUserState(context.packageName)?.hostToStateMap }.getOrNull()
            if (hosts != null) on = hosts.any { (host, state) -> host != "dalw.khaledidrees.com" && state == android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_SELECTED }
        }
        onPauseOrDispose { }
    }
    Toggle(stringResource(R.string.site_links), on) { v ->
        on = v
        val state = if (v) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        context.packageManager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
        if (v && Build.VERSION.SDK_INT >= 31) {
            val screen = Intent(SystemSettings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, "package:${context.packageName}".toUri())
            runCatching { context.startActivity(screen) }
        }
    }
}

@Composable
private fun Go(title: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun Toggle(title: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).heightIn(min = 56.dp).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(on, null)
    }
}

@Composable
private fun <T> Pick(title: String, options: List<T>, value: T, name: (T) -> String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.DropdownList) { open = true }.heightIn(min = 56.dp).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Box {
            Text(name(value), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
            DropdownMenu(open, { open = false }) {
                options.forEach { o ->
                    DropdownMenuItem(
                        text = { Text(name(o)) },
                        onClick = { open = false; onPick(o) },
                        trailingIcon = if (o == value) ({ Icon(painterResource(R.drawable.ic_check), null) }) else null,
                    )
                }
            }
        }
    }
}

private val PROJECTS = listOf(
    Triple("yt-dlp", "Unlicense", "https://github.com/yt-dlp/yt-dlp"),
    Triple("aria2", "GPL-2.0+", "https://github.com/aria2/aria2"),
    Triple("OpenSSL", "Apache-2.0", "https://github.com/openssl/openssl"),
    Triple("gallery-dl", "GPL-2.0", "https://github.com/mikf/gallery-dl"),
    Triple("youtubedl-android", "GPL-3.0", "https://github.com/yausername/youtubedl-android"),
    Triple("FFmpeg", "GPL-3.0", "https://ffmpeg.org"),
    Triple("QuickJS", "MIT", "https://bellard.org/quickjs"),
    Triple("Python", "PSF-2.0", "https://python.org"),
    Triple("dav1d", "BSD-2-Clause", "https://code.videolan.org/videolan/dav1d"),
    Triple("x264", "GPL-2.0", "https://www.videolan.org/developers/x264.html"),
    Triple("LAME", "LGPL-2.0", "https://lame.sourceforge.io"),
    Triple("XZ for Java", "0BSD", "https://tukaani.org/xz/java.html"),
    Triple("OkHttp", "Apache-2.0", "https://github.com/square/okhttp"),
    Triple("Coil", "Apache-2.0", "https://github.com/coil-kt/coil"),
    Triple("IBM Plex Sans Arabic", "OFL-1.1", "https://github.com/IBM/plex"),
)

@Composable
private fun Credits(onClose: () -> Unit) {
    val links = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClose) { Text(stringResource(R.string.close)) } },
        title = { Text(stringResource(R.string.licenses)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.license_self), Modifier.padding(bottom = 8.dp))
                PROJECTS.forEach { (name, license, url) ->
                    Row(Modifier.fillMaxWidth().clickable { runCatching { links.openUri(url) } }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(name, color = MaterialTheme.colorScheme.primary)
                        Text(license, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
    )
}
