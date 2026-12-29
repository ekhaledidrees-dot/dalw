package com.khaled.dalw.ui

import android.content.ClipData
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.khaled.dalw.R
import kotlinx.coroutines.launch

/** حسابات دعم صاحب التطبيق وروابطه. تُغيَّر من هنا وحده. */
object Owner {
    const val SHAM_NAME = "خالد ادريس الخاني"
    const val SHAM_CODE = "402cea97ca3c2015b82def4814d45418"
    const val PAYPAL = "fadyamr@gmail.com"
    const val PAYPAL_HOME = "https://www.paypal.com"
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
    val receipt = stringResource(R.string.receipt_message)
    val message = stringResource(R.string.donate_message)
    Page(stringResource(R.string.support), onBack) {
        Text(stringResource(R.string.support_free), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(stringResource(R.string.support_why), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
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
            runCatching { links.openUri("https://wa.me/${Owner.WHATSAPP}?text=" + android.net.Uri.encode("$receipt $message")) }
        }) { Text(stringResource(R.string.send_receipt)) }
    }
}

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val links = LocalUriHandler.current
    Page(stringResource(R.string.about_me), onBack) {
        Image(painterResource(R.drawable.owner), null, Modifier.size(144.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainer), contentScale = ContentScale.Crop)
        Text(stringResource(R.string.owner_name), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.owner_role), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.owner_bio), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        val wide = Modifier.fillMaxWidth().heightIn(min = 52.dp)
        Button({ runCatching { links.openUri(Owner.SITE) } }, wide) { Text(stringResource(R.string.my_site)) }
        OutlinedButton({ runCatching { links.openUri(Owner.LINKEDIN) } }, wide) { Text(stringResource(R.string.linkedin)) }
        OutlinedButton({ runCatching { links.openUri(Owner.FACEBOOK) } }, wide) { Text(stringResource(R.string.site_facebook)) }
    }
}

@Composable
fun PrivacyScreen(sendOn: Boolean, onSend: (Boolean) -> Unit, onBack: () -> Unit) {
    Page(stringResource(R.string.privacy), onBack) {
        Text(stringResource(R.string.privacy_none), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Panel(stringResource(R.string.privacy_sent_title)) {
            Text(stringResource(R.string.privacy_sent), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            Row(Modifier.fillMaxWidth().clickable(role = Role.Switch) { onSend(!sendOn) }.heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.send_counts), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Switch(sendOn, null)
            }
        }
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
                TextButton(onNever) { Text(stringResource(R.string.never_remind)) }
            }
        },
        confirmButton = { Button(onSupport) { Text(stringResource(R.string.support_now)) } },
        dismissButton = { TextButton(onLater) { Text(stringResource(R.string.later)) } },
    )
}

/** يظهر مرة واحدة: ما الذي يخرج من الهاتف، مع زر إيقافه. */
@Composable
fun CountsNotice(onOk: () -> Unit, onOff: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Box(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
            Column {
                Text(stringResource(R.string.counts_notice), style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onOff) { Text(stringResource(R.string.turn_off)) }
                    TextButton(onOk) { Text(stringResource(R.string.ok)) }
                }
            }
        }
    }
}
