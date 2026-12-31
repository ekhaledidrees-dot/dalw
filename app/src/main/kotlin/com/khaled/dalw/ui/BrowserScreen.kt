// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.khaled.dalw.R
import com.khaled.dalw.core.Site
import com.khaled.dalw.core.extOfUrl
import com.khaled.dalw.core.linksIn
import com.khaled.dalw.data.Sniffed
import java.net.URLEncoder

private val MEDIA = setOf("mp4", "webm", "m4v", "mov", "m3u8", "mpd", "mp3", "m4a")

/** متصفح داخلي لأمرين: تسجيل الدخول حيث يلزم، والتقاط وسائط صفحة لا يعرفها المحرك. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(start: String?, onClose: () -> Unit, onDownload: (url: String, found: List<Sniffed>, referer: String?) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var url by rememberSaveable { mutableStateOf(start) }
    var typed by rememberSaveable { mutableStateOf(start ?: "") }
    var progress by remember { mutableIntStateOf(100) }
    var canBack by remember { mutableStateOf(false) }
    val found = remember { mutableStateListOf<Sniffed>() }

    val closed by rememberUpdatedState(onClose)
    val web = remember {
        WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                // مواقع كثيرة ترفض تسجيل الدخول حين ترى وسم WebView.
                userAgentString = userAgentString.replace("; wv", "").replace(Regex("Version/[\\d.]+ "), "")
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                private var page = ""

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    // روابط فتح التطبيقات intent:// وmarket:// تُهمل ونبقى في الصفحة.
                    request.url.scheme !in setOf("http", "https")

                @Deprecated("أندرويد 5 و6 يناديان هذه وحدها")
                override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                    url.substringBefore(':').lowercase() !in setOf("http", "https")

                override fun onPageStarted(view: WebView, address: String, icon: Bitmap?) {
                    found.clear()
                }

                override fun doUpdateVisitedHistory(view: WebView, address: String, reload: Boolean) {
                    if (page != address) {
                        page = address
                        found.clear()
                    }
                    url = address
                    typed = address
                    canBack = view.canGoBack()
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    // صفحة ثقيلة أسقطت محرك العرض: نغلق المتصفح وحده وتبقى التنزيلات.
                    view.context.say(com.khaled.dalw.R.string.browser_closed, long = true)
                    closed()
                    return true
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val address = request.url.toString()
                    val ext = extOfUrl(address)
                    if (ext in MEDIA) {
                        view.post {
                            // جودات البث الواحد قوائم فرعية؛ الأولى هي الرئيسية.
                            val key = address.substringBefore('?')
                            if (found.size < 30 && found.none { it.url.substringBefore('?') == key }) found += Sniffed(address, ext, view.url ?: address)
                        }
                    }
                    return null
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, value: Int) {
                    progress = value
                }
            }
            // الصفحة التي جاء منها الملف: بعض الخوادم ترفض الطلب بدونها.
            setDownloadListener { address, _, _, _, _ -> if (address.startsWith("http")) onDownload(address, emptyList(), this.url) }
            start?.let(::loadUrl)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            CookieManager.getInstance().flush()
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        }
    }
    fun go(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        val target = linksIn(t).firstOrNull()
            ?: if (Regex("^[\\w-]+(\\.[\\w-]+)+(/\\S*)?$").matches(t)) "https://$t" else "https://duckduckgo.com/?q=" + URLEncoder.encode(t, "UTF-8")
        focus.clearFocus()
        url = target
        typed = target
        web.loadUrl(target)
    }
    BackHandler { if (url != null && canBack) web.goBack() else onClose() }

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.statusBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClose) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close)) }
                TextField(
                    typed, { typed = it }, Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(26.dp),
                    placeholder = { Text(stringResource(R.string.address)) },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { go(typed) }),
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                )
                IconButton({ web.reload() }, enabled = url != null) { Icon(painterResource(R.drawable.ic_retry), stringResource(R.string.reload)) }
            }
            if (url == null) {
                LazyVerticalGrid(GridCells.Adaptive(140.dp), contentPadding = PaddingValues(20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(Site.entries - Site.SNAPCHAT) { s ->
                        Surface({ go(s.home) }, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Text(siteText(context, s), Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(20.dp), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                        }
                    }
                }
            } else {
                if (progress < 100) LinearProgressIndicator({ progress / 100f }, Modifier.fillMaxWidth())
                Box(Modifier.fillMaxSize()) {
                    AndroidView({ web }, Modifier.fillMaxSize())
                    val n = found.size
                    ExtendedFloatingActionButton(
                        onClick = { url?.let { onDownload(it, found.toList(), null) } },
                        icon = { Icon(painterResource(R.drawable.ic_download), null) },
                        text = { Text(if (n > 0) stringResource(R.string.download_count, "$n") else stringResource(R.string.download)) },
                        modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp),
                        containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
        }
    }
}
