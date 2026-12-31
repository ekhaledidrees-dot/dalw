// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.khaled.dalw.R
import com.khaled.dalw.dalw
import com.khaled.dalw.data.Release
import kotlinx.coroutines.launch

private val KINDS = listOf("suggestion" to R.string.fb_suggest, "problem" to R.string.fb_problem, "contact" to R.string.fb_contact)

private enum class Sending { IDLE, BUSY, SENT, FAILED }

/** اقتراحات وتواصل. ما يُرفق من تقرير يظهر كله قبل الإرسال. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedbackScreen(report: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val links = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var kind by rememberSaveable { mutableIntStateOf(if (report.isEmpty()) 0 else 1) }
    // رسالة لم تُرسل تبقى حتى تُرسل، ولو خرج من الشاشة.
    val draft = remember { context.getSharedPreferences("draft", android.content.Context.MODE_PRIVATE) }
    var text by rememberSaveable { mutableStateOf(draft.getString("text", "").orEmpty()) }
    var contact by rememberSaveable { mutableStateOf("") }
    var state by remember { mutableStateOf(Sending.IDLE) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.feedback)) },
                navigationIcon = { IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { inner ->
        Column(
            Modifier.padding(inner).imePadding().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state == Sending.SENT) {
                Text(stringResource(R.string.fb_sent), style = MaterialTheme.typography.titleLarge)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KINDS.forEachIndexed { i, k -> FilterChip(kind == i, { kind = i }, { Text(stringResource(k.second)) }) }
                }
                OutlinedTextField(text, {
                    text = it.take(3000)
                    draft.edit().putString("text", text).apply()
                }, Modifier.fillMaxWidth(), minLines = 5, label = { Text(stringResource(R.string.fb_hint)) })
                OutlinedTextField(contact, { contact = it.take(120) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.fb_reply)) })
                Text(stringResource(R.string.fb_device), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (report.isNotEmpty()) {
                    Text(stringResource(R.string.fb_attached), style = MaterialTheme.typography.titleSmall)
                    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                        Text(report, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr), maxLines = 12)
                    }
                }
                Button(
                    {
                        state = Sending.BUSY
                        scope.launch {
                            state = if (context.dalw.feedback.send(KINDS[kind].first, text, contact, report)) Sending.SENT else Sending.FAILED
                            if (state == Sending.SENT) draft.edit().clear().apply()
                        }
                    },
                    Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = state != Sending.BUSY && (text.isNotBlank() || report.isNotEmpty()),
                ) { Text(stringResource(R.string.send)) }
                if (state == Sending.FAILED) Text(stringResource(R.string.fb_failed), color = MaterialTheme.colorScheme.error)
                TextButton({
                    val message = listOf(text, report).filter { it.isNotBlank() }.joinToString("\n\n").take(1500)
                    runCatching { links.openUri("https://wa.me/${Owner.WHATSAPP}?text=" + android.net.Uri.encode(message)) }
                }) { Text(stringResource(R.string.fb_whatsapp)) }
            }
        }
    }
}

@Composable
fun CrashPrompt(onSend: () -> Unit, onNo: () -> Unit) {
    AlertDialog(
        onDismissRequest = onNo,
        text = { Text(stringResource(R.string.crash_ask), style = MaterialTheme.typography.bodyLarge) },
        confirmButton = { Button(onSend) { Text(stringResource(R.string.send)) } },
        dismissButton = { TextButton(onNo) { Text(stringResource(R.string.no)) } },
    )
}

@Composable
fun SuggestPrompt(onWrite: () -> Unit, onLater: () -> Unit) {
    AlertDialog(
        onDismissRequest = onLater,
        text = { Text(stringResource(R.string.suggest_ask), style = MaterialTheme.typography.bodyLarge) },
        confirmButton = { Button(onWrite) { Text(stringResource(R.string.suggest_write)) } },
        dismissButton = { TextButton(onLater) { Text(stringResource(R.string.later)) } },
    )
}

@Composable
fun UpdatePrompt(release: Release, onLater: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var percent by remember { mutableStateOf(0) }
    AlertDialog(
        // لمسة خارج النافذة أثناء التنزيل لا تلغيه.
        onDismissRequest = { if (!busy) onLater() },
        title = { Text(stringResource(R.string.update_title, release.name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (release.notes.isNotEmpty()) Text(release.notes)
                Text(stringResource(R.string.update_keep))
                if (failed) Text(stringResource(R.string.update_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            Button(
                {
                    busy = true
                    failed = false
                    scope.launch {
                        failed = !context.dalw.updates.install(release) { percent = it }
                        busy = false
                    }
                },
                enabled = !busy,
            ) { Text(if (!busy) stringResource(R.string.update_now) else if (percent > 0) percentText(percent) else stringResource(R.string.preparing)) }
        },
        dismissButton = { TextButton(onLater) { Text(stringResource(R.string.later)) } },
    )
}
