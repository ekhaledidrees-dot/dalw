// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.khaled.dalw.R
import com.khaled.dalw.core.Kind
import com.khaled.dalw.dalw
import com.khaled.dalw.keepStatus
import com.khaled.dalw.keptStatuses
import com.khaled.dalw.rememberStatuses
import com.khaled.dalw.seenStatuses
import com.khaled.dalw.data.statusNew
import com.khaled.dalw.data.statusOrder
import com.khaled.dalw.data.Status
import com.khaled.dalw.data.StatusScan
import com.khaled.dalw.data.Statuses
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tree by remember { mutableStateOf<Uri?>(Statuses.granted(context)) }
    var found by remember { mutableStateOf<StatusScan?>(null) }
    var busy by remember { mutableStateOf(false) }
    // أسماء ما عرفناه قبل هذه الزيارة: ما عداها «جديد».
    var known by remember { mutableStateOf(context.seenStatuses()) }
    // اسم الحالة الأصلي وملفها المحفوظ: يبقى بعد إغلاق الشاشة فلا تُحفظ مرتين.
    var saved by remember { mutableStateOf(context.keptStatuses()) }
    var saving by remember { mutableStateOf(emptySet<Uri>()) }
    // أندرويد 10 فأقدم لا يحتاج اختيار مجلد: يكفي إذن التخزين.
    val old = Build.VERSION.SDK_INT <= 29
    var allowed by remember {
        mutableStateOf(old && ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED)
    }
    val owner = LocalLifecycleOwner.current
    val snack = remember { SnackbarHostState() }
    val reading = remember { Mutex() }
    suspend fun load(quick: Boolean): StatusScan? = reading.withLock {
        val scan = when {
            tree != null -> withContext(Dispatchers.IO) { Statuses.list(context, quick) }
            allowed -> withContext(Dispatchers.IO) { Statuses.direct() }
            else -> null
        } ?: return@withLock null
        val names = scan.items.map { it.name }.toSet()
        // مجلد فارغ في أول زيارة يعني أن كل ما يأتي بعده جديد.
        if (scan.folder) {
            if (known == null) known = names
            context.rememberStatuses(names)
        }
        found = scan
        scan
    }
    // العودة من واتساب تعرض ما شوهد للتو، ثم نعيد النظر كل ثانيتين ما دامت الشاشة أمام المستخدم.
    LaunchedEffect(tree, allowed) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                load(quick = true)
                delay(2000)
            }
        }
    }
    fun refresh() {
        if (busy) return
        busy = true
        scope.launch {
            val before = found?.items.orEmpty().map { it.name }.toSet()
            val started = SystemClock.elapsedRealtime()
            val scan = load(quick = false)
            // الدائرة تبقى لحظة كافية لتُرى.
            delay(500 - (SystemClock.elapsedRealtime() - started))
            busy = false
            if (scan == null) return@launch
            val more = scan.items.count { it.name !in before }
            val text = if (more == 0) context.dalw.getString(R.string.status_nothing_new) else context.dalw.getString(R.string.status_found, more)
            snack.currentSnackbarData?.dismiss()
            snack.showSnackbar(text, duration = SnackbarDuration.Short)
        }
    }
    val wrong = stringResource(R.string.status_wrong_folder)
    val failed = stringResource(R.string.trouble_unknown)
    val pressed = stringResource(R.string.status_pick_hint)
    val kept = stringResource(R.string.status_saved)
    val show = stringResource(R.string.open)
    val denied = stringResource(R.string.storage_needed)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) {
            Toast.makeText(context, pressed, Toast.LENGTH_LONG).show()
            return@rememberLauncherForActivityResult
        }
        if (Statuses.keep(context, uri)) tree = uri else Toast.makeText(context, wrong, Toast.LENGTH_LONG).show()
    }
    /** الحفظ على عمر التطبيق: من يخرج من الشاشة لا يقطع ما طلبه. */
    fun save(all: List<Status>) {
        val app = context.dalw
        val fresh = all.filter { it.uri !in saving && it.name !in saved }
        if (fresh.isEmpty()) return
        saving = saving + fresh.map { it.uri }
        val work = app.scope.async(Dispatchers.IO) { fresh.mapNotNull { s -> runCatching { app.keepStatus(s) }.getOrNull()?.let { s.name to it } } }
        scope.launch {
            val done = work.await()
            saving = saving - fresh.map { it.uri }.toSet()
            saved = saved + done
            if (done.isEmpty()) {
                Toast.makeText(context, failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val text = if (done.size == fresh.size) kept else app.getString(R.string.status_saved_some, done.size, fresh.size)
            snack.currentSnackbarData?.dismiss()
            if (snack.showSnackbar(text, show, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) open(context, done.first().second)
        }
    }
    var waiting by remember { mutableStateOf(emptyList<Status>()) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = old && it
        // ما طلبه المستخدم قبل الإذن يكتمل بعده.
        if (it) save(waiting) else Toast.makeText(context, denied, Toast.LENGTH_LONG).show()
        waiting = emptyList()
    }
    fun want(s: List<Status>) {
        // أندرويد 10 فأقدم: الكتابة في التنزيلات تحتاج إذنًا.
        if (Build.VERSION.SDK_INT <= 29 && ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            waiting = s
            permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            save(s)
        }
    }
    val ready = tree != null || allowed
    var refused by remember { mutableStateOf(false) }
    val read = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        refused = !it
    }
    fun allow() {
        // من رفض الإذن نهائيًا يبقى أمامه اختيار المجلد.
        if (old && !allowed && !refused) read.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        else runCatching { pick.launch(Statuses.start(context)) }.recoverCatching { pick.launch(null) }.onFailure { Toast.makeText(context, failed, Toast.LENGTH_LONG).show() }
    }
    val whatsapp = remember { listOf("com.whatsapp", "com.whatsapp.w4b").firstNotNullOfOrNull { context.packageManager.getLaunchIntentForPackage(it) } }
    val items = statusOrder(found?.items.orEmpty(), known)
    val grid = rememberLazyGridState()
    // القائمة تبقي أول عنصر ظاهرًا مكانه، فتختفي الحالة الجديدة فوقه: نصعد إليها.
    LaunchedEffect(items.firstOrNull()?.uri) { if (items.isNotEmpty()) grid.scrollToItem(0) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snack) { SwipeAway(it, it::dismiss) { androidx.compose.material3.Snackbar(it) } } },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.status_title), maxLines = 1) },
                navigationIcon = { IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) } },
                // متاح دائمًا: من اختار مجلدًا خاطئًا يغيّره من هنا.
                actions = {
                    val left = items.filter { it.name !in saved }
                    if (left.size > 1) TextButton({ want(left) }, enabled = saving.isEmpty()) { Text(stringResource(R.string.save_all)) }
                    if (ready) IconButton(::refresh) {
                        val refresh = stringResource(R.string.status_refresh)
                        if (busy) CircularProgressIndicator(Modifier.size(22.dp).semantics { contentDescription = refresh }, strokeWidth = 2.dp)
                        else Icon(painterResource(R.drawable.ic_retry), refresh)
                    }
                    if (tree != null && !old) IconButton(::allow) { Icon(painterResource(R.drawable.ic_folder), stringResource(R.string.status_change)) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { inner ->
        val scan = found
        if (!ready || scan != null && scan.items.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(inner).padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                val lost = ready && scan?.folder == false
                val hint = when {
                    lost -> R.string.status_lost
                    ready -> R.string.status_empty
                    old -> R.string.status_allow_hint
                    else -> R.string.status_pick_hint
                }
                Text(stringResource(hint), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
                if (ready && whatsapp != null) Button({ runCatching { context.startActivity(whatsapp) } }) { Text(stringResource(R.string.open_whatsapp)) }
                // يبقى متاحًا مع قائمة فارغة: قد يكون واتساب في مكان آخر.
                if (ready) OutlinedButton(::allow) { Text(stringResource(R.string.status_change)) } else Button(::allow) { Text(stringResource(R.string.status_pick)) }
            }
        } else if (scan != null) {
            LazyVerticalGrid(
                GridCells.Adaptive(100.dp), Modifier.fillMaxSize().padding(inner).padding(horizontal = 12.dp), state = grid,
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(items, key = { it.uri.toString() }) { s ->
                    val kept = saved[s.name]
                    val done = kept != null
                    val label = stringResource(if (done) R.string.open else R.string.download)
                    Box(Modifier.aspectRatio(3f / 4).clickable(enabled = s.uri !in saving, role = Role.Button) { if (kept != null) open(context, kept) else want(listOf(s)) }.semantics { contentDescription = label }) {
                        Thumb(s.uri.toString(), if (s.video) Kind.VIDEO else Kind.IMAGE, Modifier.matchParentSize())
                        if (s.video) Icon(painterResource(R.drawable.ic_play), null, Modifier.align(Alignment.Center).background(Color(0x99000000), androidx.compose.foundation.shape.CircleShape).padding(6.dp).size(28.dp), tint = Color.White)
                        if (statusNew(s.name, known)) Fresh(Modifier.align(Alignment.TopStart).padding(6.dp))
                        Badge(Modifier.align(Alignment.BottomEnd).padding(6.dp), done)
                    }
                }
            }
        }
    }
}

@Composable
private fun Fresh(modifier: Modifier) {
    androidx.compose.material3.Surface(modifier, shape = androidx.compose.foundation.shape.CircleShape, color = MaterialTheme.colorScheme.tertiary) {
        Text(stringResource(R.string.status_new), Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onTertiary)
    }
}

@Composable
private fun Badge(modifier: Modifier, done: Boolean) {
    androidx.compose.material3.Surface(modifier, shape = androidx.compose.foundation.shape.CircleShape, color = MaterialTheme.colorScheme.primary) {
        Icon(painterResource(if (done) R.drawable.ic_check else R.drawable.ic_download), null, Modifier.padding(8.dp).size(20.dp), tint = MaterialTheme.colorScheme.onPrimary)
    }
}
