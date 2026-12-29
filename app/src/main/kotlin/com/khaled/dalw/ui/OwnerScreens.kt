// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.ui

import android.content.ClipData
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.khaled.dalw.R
import com.khaled.dalw.data.VERIFY
import com.khaled.dalw.data.isOfficial
import kotlinx.coroutines.launch

/** حسابات دعم صاحب التطبيق وروابطه. تُغيَّر من هنا وحده. */
object Owner {
    const val SHAM_NAME = "خالد ادريس الخاني"
    const val SHAM_CODE = "402cea97ca3c2015b82def4814d45418"
    const val PAYPAL = "fadyamr@gmail.com"
    const val PAYPAL_HOME = "https://www.paypal.com"
    val AMOUNTS = listOf(2, 5, 10, 20)
    const val WHATSAPP = "963951816852"
    const val SITE = "https://khaledidrees.com"
    const val LINKEDIN = "https://www.linkedin.com/in/khaled-idrees-a4707b210/"
    const val FACEBOOK = "https://www.facebook.com/khald.adrys.894170"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Page(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { inner ->
        Column(
            Modifier.padding(inner).fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally, content = content,
        )
    }
}

@Composable
private fun Panel(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.semantics { heading() })
            content()
        }
    }
}

/** صدقة عن والدة صاحب التطبيق، ونص الدعاء نفسه حتى يدعو لها من يقرأ. */
@Composable
private fun Mother() {
    Panel(stringResource(R.string.mother_title)) {
        Text(stringResource(R.string.mother_text), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Text(stringResource(R.string.mother_dua), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(stringResource(R.string.mother_ask), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
}

/** بريد أو رمز لاتيني، مع زر نسخ. */
@Composable
private fun Copy(value: String) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    SelectionContainer {
        Text(value, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr), textAlign = TextAlign.Center)
    }
    OutlinedButton({
        scope.launch { clipboard.setClipEntry(ClipData.newPlainText("", value).toClipEntry()) }
        copied = true
    }) { Text(stringResource(if (copied) R.string.copied else R.string.copy)) }
}

@Composable
private fun Note() {
    Text(stringResource(R.string.donate_note), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    Text(stringResource(R.string.donate_message), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
}

@Composable
fun SupportScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val links = LocalUriHandler.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val qr = remember { context.assets.open("support/shamcash.png").use { android.graphics.BitmapFactory.decodeStream(it) }.asImageBitmap() }
    var amount by rememberSaveable { mutableIntStateOf(5) }
    val receipt = stringResource(R.string.receipt_message)
    val message = stringResource(R.string.donate_message)
    Page(stringResource(R.string.support), onBack) {
        Text(stringResource(R.string.support_free), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(stringResource(R.string.support_why), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Text(stringResource(R.string.mother_short), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            Owner.AMOUNTS.forEachIndexed { i, value ->
                SegmentedButton(amount == value, { amount = value }, SegmentedButtonDefaults.itemShape(i, Owner.AMOUNTS.size), Modifier.heightIn(min = 52.dp), icon = {}) {
                    Text("$value$", style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Ltr))
                }
            }
        }
        Text(stringResource(R.string.send_amount, "\u2066$amount$\u2069"), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        Panel(stringResource(R.string.inside_syria)) {
            Image(qr, stringResource(R.string.qr_code), Modifier.widthIn(max = 240.dp).fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp)))
            Text(Owner.SHAM_NAME, style = MaterialTheme.typography.titleMedium)
            Copy(Owner.SHAM_CODE)
            Note()
        }
        Panel(stringResource(R.string.outside_syria)) {
            Text(stringResource(R.string.paypal_friend), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            Copy(Owner.PAYPAL)
            Button({
                scope.launch { clipboard.setClipEntry(ClipData.newPlainText("", Owner.PAYPAL).toClipEntry()) }
                runCatching { links.openUri(Owner.PAYPAL_HOME) }
            }) { Text(stringResource(R.string.open_paypal)) }
            Note()
        }
        TextButton({
            runCatching { links.openUri("https://wa.me/${Owner.WHATSAPP}?text=" + android.net.Uri.encode("$receipt $message ($amount\$)")) }
        }) { Text(stringResource(R.string.send_receipt)) }
    }
}

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val links = LocalUriHandler.current
    Page(stringResource(R.string.about_me), onBack) {
        Image(painterResource(R.drawable.owner), null, Modifier.size(144.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainer), contentScale = ContentScale.Crop)
        Text(stringResource(R.string.owner_name), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.owner_role), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.owner_bio), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Mother()
        if (remember { isOfficial(context) }) {
            Panel(stringResource(R.string.official)) {
                Text(stringResource(R.string.official_by), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                TextButton({ runCatching { links.openUri(VERIFY) } }) { Text(stringResource(R.string.official_check)) }
            }
        }
        val wide = Modifier.fillMaxWidth().heightIn(min = 52.dp)
        Button({ runCatching { links.openUri(Owner.SITE) } }, wide) { Text(stringResource(R.string.my_site)) }
        OutlinedButton({ runCatching { links.openUri(Owner.LINKEDIN) } }, wide) { Text(stringResource(R.string.linkedin)) }
        OutlinedButton({ runCatching { links.openUri(Owner.FACEBOOK) } }, wide) { Text(stringResource(R.string.site_facebook)) }
    }
}

@Composable
fun PrivacyScreen(onBack: () -> Unit) {
    Page(stringResource(R.string.privacy), onBack) {
        Text(stringResource(R.string.privacy_none), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Panel(stringResource(R.string.privacy_sent_title)) {
            Text(stringResource(R.string.privacy_sent), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        }
        Text(stringResource(R.string.privacy_send), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Panel(stringResource(R.string.privacy_local_title)) {
            Text(stringResource(R.string.privacy_local), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        }
        Panel(stringResource(R.string.privacy_out_title)) {
            Text(stringResource(R.string.privacy_out), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            Text(stringResource(R.string.privacy_torrent), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        }
    }
}

/** تذكير لطيف يظهر نادرًا، ويمكن إسكاته للأبد. */
@Composable
fun SupportPrompt(onSupport: () -> Unit, onLater: () -> Unit, onNever: () -> Unit) {
    AlertDialog(
        onDismissRequest = onLater,
        title = { Text(stringResource(R.string.support)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.support_prompt))
                Text(stringResource(R.string.mother_short))
                TextButton(onNever) { Text(stringResource(R.string.never_remind)) }
            }
        },
        confirmButton = { Button(onSupport) { Text(stringResource(R.string.support_now)) } },
        dismissButton = { TextButton(onLater) { Text(stringResource(R.string.later)) } },
    )
}

/** يظهر حتى يختار المستخدم: ما الذي يخرج من الهاتف، ثم موافقة أو حذف التطبيق. */
@Composable
fun CountsNotice(onOk: () -> Unit, onUninstall: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        text = { Text(stringResource(R.string.counts_notice), style = MaterialTheme.typography.bodyLarge) },
        confirmButton = { Button(onOk) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onUninstall) { Text(stringResource(R.string.uninstall_app)) } },
    )
}

/** نسخة عدّلها غير صاحبها: نقولها للمستخدم ونعطيه الأصل، ولا نوقف التطبيق. */
@Composable
fun NotOfficial() {
    val links = LocalUriHandler.current
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.not_official), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            TextButton({ runCatching { links.openUri(VERIFY) } }) { Text(stringResource(R.string.get_official)) }
        }
    }
}
