package com.khaled.dalw.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.khaled.dalw.R
import com.khaled.dalw.core.Kind
import com.khaled.dalw.dalw
import com.khaled.dalw.data.Status
import com.khaled.dalw.data.Statuses
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tree by remember { mutableStateOf<Uri?>(Statuses.granted(context)) }
    var round by remember { mutableStateOf(0) }
    var saved by remember { mutableStateOf(emptySet<Uri>()) }
    var saving by remember { mutableStateOf(emptySet<Uri>()) }
    // العودة من واتساب تعرض ما شوهد للتو.
    LifecycleResumeEffect(Unit) {
        round++
        onPauseOrDispose {}
    }
    val found by produceState<List<Status>?>(null, tree, round) {
        value = tree?.let { withContext(Dispatchers.IO) { Statuses.list(context, it) } }
    }
    val wrong = stringResource(R.string.status_wrong_folder)
    val failed = stringResource(R.string.trouble_unknown)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (Statuses.keep(context, uri)) tree = uri else Toast.makeText(context, wrong, Toast.LENGTH_LONG).show()
    }
    fun save(s: Status) {
        if (s.uri in saving) return
        saving = saving + s.uri
        scope.launch {
            val file = withContext(Dispatchers.IO) { runCatching { Statuses.save(context, context.dalw.storage, s) } }.getOrNull()
            saving = saving - s.uri
            if (file == null) {
                Toast.makeText(context, failed, Toast.LENGTH_SHORT).show()
            } else {
                saved = saved + s.uri
                context.dalw.saved(listOf(file.path))
            }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    fun want(s: Status) {
        // أندرويد 10 فأقدم: الكتابة في التنزيلات تحتاج إذنًا.
        if (Build.VERSION.SDK_INT <= 29 && ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            save(s)
        }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.statuses)) },
                navigationIcon = { IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { inner ->
        val list = found
        if (tree == null || list != null && list.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(inner).padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                Text(stringResource(if (tree == null) R.string.status_pick_hint else R.string.status_empty), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
                // يبقى متاحًا مع مجلد فارغ: قد يكون المستخدم اختار مجلدًا قديمًا.
                Button({ runCatching { pick.launch(Statuses.start()) } }) { Text(stringResource(R.string.status_pick)) }
            }
        } else if (list != null) {
            LazyVerticalGrid(
                GridCells.Adaptive(108.dp), Modifier.fillMaxSize().padding(inner).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(list, key = { it.uri }) { s ->
                    val done = s.uri in saved
                    val label = stringResource(if (done) R.string.done else R.string.download)
                    Box(Modifier.aspectRatio(3f / 4).clickable(enabled = !done && s.uri !in saving, role = Role.Button) { want(s) }.semantics { contentDescription = label }) {
                        Thumb(s.uri.toString(), if (s.video) Kind.VIDEO else Kind.IMAGE, Modifier.matchParentSize())
                        if (s.video) Icon(painterResource(R.drawable.ic_play), null, Modifier.align(Alignment.Center).size(32.dp), tint = Color.White)
                        Badge(Modifier.align(Alignment.BottomEnd).padding(6.dp), done)
                    }
                }
            }
        }
    }
}

@Composable
private fun Badge(modifier: Modifier, done: Boolean) {
    androidx.compose.material3.Surface(modifier, shape = androidx.compose.foundation.shape.CircleShape, color = MaterialTheme.colorScheme.primary) {
        Icon(painterResource(if (done) R.drawable.ic_check else R.drawable.ic_download), null, Modifier.padding(8.dp).size(20.dp), tint = MaterialTheme.colorScheme.onPrimary)
    }
}
