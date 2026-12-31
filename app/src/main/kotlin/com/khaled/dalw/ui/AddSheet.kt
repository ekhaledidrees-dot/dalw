// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.rememberCoroutineScope
import com.khaled.dalw.copyTorrent
import com.khaled.dalw.core.Part
import com.khaled.dalw.data.Bundle
import com.khaled.dalw.data.isTorrent
import kotlinx.coroutines.launch
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.video.VideoFrameDecoder
import com.khaled.dalw.R
import com.khaled.dalw.core.Album
import com.khaled.dalw.core.Entry
import com.khaled.dalw.core.Kind
import com.khaled.dalw.core.MediaInfo
import com.khaled.dalw.core.Pic
import com.khaled.dalw.core.Trouble
import com.khaled.dalw.core.Sub
import com.khaled.dalw.data.FileInfo
import com.khaled.dalw.data.searchWords

/** قائمة الجودات حين لا نعرف صيغ كل فيديو بعد: قوائم التشغيل والروابط المتعددة. */
val CAPS = listOf(0, 1080, 720, 480, 360)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddSheet(add: AddFlow, state: AddState, preferred: Int, small: Boolean, onSmall: (Boolean) -> Unit, onClose: () -> Unit, onBrowse: (String) -> Unit, onAdded: (Int) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    fun enqueue(n: Int) {
        if (n > 0) onAdded(n)
    }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().animateContentSize().navigationBarsPadding()) {
            when (state) {
                AddState.Closed -> Unit
                is AddState.Typing -> Typing(state.text, onSearch = add::search, onGo = { add.submit(it) })
                is AddState.Looking -> Looking(state.url, preferred) { audio ->
                    enqueue(add.batch(listOf(state.url), preferred, audio))
                }
                is AddState.Trouble -> TroubleView(
                    state,
                    // البحث ليس رابطًا: يُعاد بالكلمات نفسها.
                    onRetry = { searchWords(state.url)?.let(add::search) ?: add.submit(state.url) },
                    onBrowse = { onBrowse(state.url) }, onClose = onClose,
                )
                is AddState.Batch -> Batch(state.urls, preferred) { res, audio -> enqueue(add.batch(state.urls, res, audio)) }
                is AddState.Ready -> {
                    val f = state.found
                    when {
                        f.bundle != null -> BundleView(f.bundle) { enqueue(add.bundle(f, it)) }
                        f.file != null -> FileView(f.file) { enqueue(add.file(f)) }
                        f.entries.isNotEmpty() -> ListView(f.listTitle, f.entries, preferred, none = searchWords(f.url) != null) { picks, res, audio -> enqueue(add.entries(f, picks, res, audio)) }
                        f.media != null -> MediaView(f.media, f.album, f.searching, f.url, preferred, small, onSmall, onMedia = { r, a, m, s -> enqueue(add.media(f, r, a, m, s)) }, onPics = { enqueue(add.pics(f, it)) })
                        f.album != null -> AlbumView(f.album) { enqueue(add.pics(f, it)) }
                    }
                }
            }
        }
    }
}

private val edge = Modifier.padding(horizontal = 20.dp)

@Composable
private fun Typing(initial: String, onSearch: (String) -> Unit, onGo: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    fun go() {
        if (text.isBlank()) return
        if (com.khaled.dalw.core.linksIn(text).isEmpty() && com.khaled.dalw.core.magnetIn(text) == null) onSearch(text) else onGo(text)
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(edge.fillMaxWidth().padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text(stringResource(R.string.address)) },
            maxLines = 4,
            textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { go() }),
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
        Button(onClick = ::go, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(R.string.search)) }
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) scope.launch { onGo(copyTorrent(context, uri) ?: return@launch) }
        }
        TextButton(onClick = { open.launch(arrayOf("application/x-bittorrent", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.torrent_file))
        }
    }
}

@Composable
private fun Looking(url: String, preferred: Int, onQuick: (audio: Boolean) -> Unit) {
    val single = com.khaled.dalw.core.isSingleVideo(url)
    Row(edge.fillMaxWidth().padding(top = 16.dp, bottom = if (single) 20.dp else 40.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
        Text(searchWords(url) ?: if (isTorrent(url)) stringResource(R.string.torrent) else siteText(LocalContext.current, url), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (single) {
        Row(edge.fillMaxWidth().padding(bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val quality = if (preferred == 0) stringResource(R.string.best) else "${preferred}p"
            Button({ onQuick(false) }, Modifier.weight(2f).heightIn(min = 52.dp)) { Text(stringResource(R.string.download_now, quality)) }
            OutlinedButton({ onQuick(true) }, Modifier.weight(1f).heightIn(min = 52.dp)) { Text(stringResource(R.string.kind_audio)) }
        }
    }
}

@Composable
private fun TroubleView(state: AddState.Trouble, onRetry: () -> Unit, onBrowse: () -> Unit, onClose: () -> Unit) {
    val t = state.trouble
    val searched = searchWords(state.url) != null
    val empty = searched && (t == Trouble.UNSUPPORTED || t == Trouble.UNKNOWN || t == Trouble.GONE)
    Column(edge.fillMaxWidth().padding(top = 4.dp, bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        val icon = when (t) {
            Trouble.LOGIN, Trouble.DRM -> R.drawable.ic_lock
            Trouble.NETWORK -> R.drawable.ic_offline
            else -> R.drawable.ic_link
        }
        Icon(painterResource(icon), null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(if (empty) R.string.no_results else troubleText(t)), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        val wide = Modifier.fillMaxWidth().heightIn(min = 52.dp)
        if (empty) {
            Button(onRetry, wide) { Text(stringResource(R.string.retry)) }
            TextButton(onClose) { Text(stringResource(R.string.close)) }
        } else when (t) {
            Trouble.UNSUPPORTED, Trouble.UNKNOWN -> {
                Button(onBrowse, wide) { Text(stringResource(R.string.open_in_browser)) }
                TextButton(onRetry) { Text(stringResource(R.string.retry)) }
            }
            Trouble.NETWORK, Trouble.BLOCKED -> Button(onRetry, wide) { Text(stringResource(R.string.retry)) }
            else -> Button(onClose, wide) { Text(stringResource(R.string.close)) }
        }
    }
}

@Composable
private fun Header(title: String, detail: String, thumb: String?, kind: Kind) {
    Row(edge.fillMaxWidth().padding(bottom = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Thumb(thumb, kind, Modifier.width(104.dp).aspectRatio(16f / 10))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title, style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content), maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(), textAlign = leading(),
            )
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun Thumb(url: String?, kind: Kind, modifier: Modifier = Modifier, referer: String? = null) {
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.secondaryContainer), Alignment.Center) {
        Icon(painterResource(kindIcon(kind)), null, Modifier.size(26.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.6f))
        if (url != null) {
            val context = LocalContext.current
            val model = remember(url) {
                ImageRequest.Builder(context).data(url).apply {
                    // ملف فيديو بلا لاحقة: النوع معروف لدينا، فلا نتركه يُخمَّن من الاسم.
                    if (kind == Kind.VIDEO && url.startsWith("content:")) decoderFactory { result, options, _ -> VideoFrameDecoder(result.source, options) }
                    if (url.startsWith("http")) httpHeaders(NetworkHeaders.Builder().set("User-Agent", com.khaled.dalw.data.Analyzer.AGENT).apply { referer?.let { set("Referer", it) } }.build())
                }.build()
            }
            AsyncImage(model, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        }
    }
}

@Composable
private fun Section(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = edge.padding(top = 8.dp, bottom = 8.dp).semantics { heading() })
}

/** زر لكل صيغة: الضغطة نفسها تبدأ التنزيل. الجودة المفضلة وحدها ممتلئة اللون. */
@Composable
private fun Option(label: String, size: Long, lead: Boolean, modifier: Modifier, exact: Boolean = true, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, shape = RoundedCornerShape(14.dp), modifier = modifier.heightIn(min = 56.dp),
        color = if (lead) colors.primary else colors.surfaceContainerHigh, contentColor = if (lead) colors.onPrimary else colors.onSurface,
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, style = MaterialTheme.typography.titleSmall.copy(textDirection = TextDirection.Content), fontWeight = FontWeight.SemiBold, maxLines = 1)
            if (size > 0) Text((if (exact) "" else "≈ ") + sizeText(LocalContext.current, size), style = MaterialTheme.typography.bodySmall, maxLines = 1)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.MediaView(
    info: MediaInfo, album: Album?, searching: Boolean, url: String, preferred: Int, small: Boolean, onSmall: (Boolean) -> Unit,
    onMedia: (res: Int, audio: Boolean, mp3: Int, sub: String?) -> Unit, onPics: (List<Pic>) -> Unit,
) {
    val context = LocalContext.current
    var sub by rememberSaveable { mutableStateOf<String?>(null) }
    val site = siteText(context, url)
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 20.dp)) {
        val length = info.duration.toInt()
        Header(info.title, if (length > 0) "$site · ${clockText(length)}" else site, info.thumb, if (info.qualities.isEmpty()) Kind.AUDIO else Kind.VIDEO)
        if (info.qualities.isNotEmpty()) {
            Section(stringResource(R.string.kind_video))
            val normal = info.qualities
            val compact = remember(info) { info.qualities(com.khaled.dalw.data.decodable) }
            // لا نعرض الخيار حين لا يصغّر شيئًا.
            if (normal.zip(compact).any { (a, b) -> b.size < a.size }) {
                FilterChip(small, { onSmall(!small) }, { Text(stringResource(R.string.small_size)) }, edge)
            }
            val qualities = if (small) compact else normal
            val lead = qualities.firstOrNull { preferred == 0 || it.res <= preferred } ?: qualities.last()
            FlowRow(edge.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = 3) {
                qualities.forEach { q ->
                    val label = if (q.res > 0) "${q.res}p" else stringResource(R.string.best)
                    Option(label, q.size, q == lead, Modifier.weight(1f), q.exact) { onMedia(q.res, false, 0, sub) }
                }
                repeat((3 - info.qualities.size % 3) % 3) { Spacer(Modifier.weight(1f)) }
            }
            if (info.subs.isNotEmpty()) Subtitles(info.subs, sub) { sub = it }
        }
        if (info.hasAudio) {
            Section(stringResource(R.string.kind_audio))
            val lead = info.qualities.isEmpty()
            Row(edge.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val seconds = info.duration.toLong()
                Option("MP3 192", seconds * 192 * 125, lead, Modifier.weight(1f)) { onMedia(0, true, 192, null) }
                Option("MP3 320", seconds * 320 * 125, false, Modifier.weight(1f)) { onMedia(0, true, 320, null) }
                Option(stringResource(R.string.audio_original), info.audioSize, false, Modifier.weight(1f), info.audio()?.exact == true) { onMedia(0, true, 0, null) }
            }
        }
        // الفيديو معروض أعلاه بدقاته، فلا نكرره بين الصور.
        val images = album?.pics?.filter { it.kind == Kind.IMAGE }.orEmpty()
        if (images.isNotEmpty()) {
            Section(stringResource(R.string.kind_images))
            Pics(images, onPics, scrolls = false)
        } else if (searching) {
            LinearProgressIndicator(edge.fillMaxWidth().padding(top = 20.dp))
        }
    }
}

@Composable
private fun Subtitles(subs: List<Sub>, chosen: String?, onPick: (String?) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.subtitles), style = MaterialTheme.typography.bodyMedium)
        FilterChip(chosen == null, { onPick(null) }, { Text(stringResource(R.string.none)) })
        subs.take(12).forEach { s ->
            val name = remember(s.lang) { java.util.Locale.forLanguageTag(s.lang).getDisplayName(locale).ifBlank { s.lang } }
            FilterChip(chosen == s.lang, { onPick(s.lang) }, { Text(name) })
        }
    }
}

@Composable
private fun ColumnScope.AlbumView(album: Album, onPics: (List<Pic>) -> Unit) {
    if (album.title.isNotEmpty()) {
        Text(
            album.title, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = edge.fillMaxWidth().padding(bottom = 12.dp), textAlign = leading(),
            style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
        )
    }
    Box(Modifier.weight(1f, fill = false)) { Pics(album.pics, onPics, scrolls = true) }
}

@Composable
private fun Pics(pics: List<Pic>, onDone: (List<Pic>) -> Unit, scrolls: Boolean) {
    // المنشور يُختار كله، وصفحة عامة فيها عشرات العناصر يختار منها المستخدم.
    var chosen by rememberSaveable(pics) { mutableStateOf(if (pics.size <= 20 || !scrolls) pics.map { it.index } else pics.filter { it.kind != Kind.IMAGE }.map { it.index }) }
    Column {
        val tile: @Composable (Pic, Modifier) -> Unit = { p, m ->
            Tile(p, p.index in chosen, m) { chosen = if (p.index in chosen) chosen - p.index else chosen + p.index }
        }
        if (scrolls) {
            LazyVerticalGrid(GridCells.Adaptive(96.dp), Modifier.weight(1f, fill = false).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(pics, key = { it.index }) { tile(it, Modifier) }
            }
        } else {
            Column(edge, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                pics.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { tile(it, Modifier.weight(1f)) }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        SheetAction(chosen.size, pics.size, lead = scrolls, onAll = { chosen = if (chosen.size == pics.size) emptyList() else pics.map { it.index } }) { onDone(pics.filter { it.index in chosen }) }
    }
}

@Composable
private fun Tile(p: Pic, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val label = stringResource(if (p.kind == Kind.VIDEO) R.string.kind_video else if (p.kind == Kind.IMAGE) R.string.kind_images else R.string.kind_file) + " ${p.index}"
    Box(
        modifier.aspectRatio(1f).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Checkbox, onClick = onClick).semantics { selected = on; contentDescription = label },
    ) {
        Thumb(p.preview, p.kind, Modifier.matchParentSize(), p.referer)
        if (p.preview == null) {
            Text(
                "${p.name.take(24)}.${p.ext}", style = MaterialTheme.typography.labelSmall.copy(textDirection = TextDirection.Ltr), maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomCenter).padding(6.dp), textAlign = TextAlign.Center,
            )
        }
        if (!on) Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)))
        Box(
            Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).clip(RoundedCornerShape(12.dp))
                .background(if (on) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.35f)),
            Alignment.Center,
        ) { if (on) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimary) }
        if (p.kind == Kind.VIDEO && p.preview != null) Icon(painterResource(R.drawable.ic_play), null, Modifier.align(Alignment.Center).background(Color(0x99000000), androidx.compose.foundation.shape.CircleShape).padding(6.dp).size(28.dp), tint = Color.White)
    }
}

/** شريط الأسفل: زر التنزيل بعدد المختار، واختيار الكل. */
@Composable
private fun SheetAction(chosen: Int, total: Int, onAll: () -> Unit, lead: Boolean = true, onGo: () -> Unit) {
    Row(edge.fillMaxWidth().padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onGo, Modifier.weight(1f).heightIn(min = 52.dp), enabled = chosen > 0, colors = if (lead) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors()) {
            Text(if (total == 1) stringResource(R.string.download) else stringResource(R.string.download_count, "${chosen}"))
        }
        if (total > 1) TextButton(onAll) { Text(stringResource(if (chosen == total) R.string.select_none else R.string.select_all)) }
    }
}

@Composable
private fun Caps(cap: Int, audio: Boolean, onCap: (Int) -> Unit, onAudio: () -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CAPS.forEach { c -> FilterChip(!audio && cap == c, { onCap(c) }, { Text(if (c == 0) stringResource(R.string.best) else "${c}p") }) }
        FilterChip(audio, onAudio, { Text(stringResource(R.string.audio_mp3)) })
    }
}

@Composable
private fun ColumnScope.ListView(title: String, entries: List<Entry>, preferred: Int, none: Boolean, onGo: (List<Entry>, Int, Boolean) -> Unit) {
    // نتائج البحث يختار منها المستخدم، أما قائمة أو قناة فالأصل تنزيلها كلها.
    var chosen by rememberSaveable(entries) { mutableStateOf(if (none) emptyList() else entries.indices.toList()) }
    var cap by rememberSaveable { mutableIntStateOf(preferred) }
    var audio by rememberSaveable { mutableStateOf(false) }
    if (title.isNotEmpty()) {
        Text(
            title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = edge.fillMaxWidth().padding(bottom = 8.dp), textAlign = leading(),
            style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
        )
    }
    // لا جودة تُختار لملفات جاهزة كما هي.
    if (!entries.all { it.direct.isNotEmpty() || it.later && ("instagram.com" in it.url || "t.me/" in it.url) }) {
        Caps(cap, audio, { cap = it; audio = false }, { audio = true })
    }
    if (entries.size > 10 && !none) {
        // قناة أو قائمة طويلة: «آخر كذا» بضغطة.
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(10, 20, 50, 100).filter { it < entries.size }.forEach { n ->
                FilterChip(chosen.size == n && chosen.all { it < n }, { chosen = (0 until n).toList() }, { Text(stringResource(R.string.first_count, "$n")) })
            }
        }
    }
    LazyColumn(Modifier.weight(1f, fill = false)) {
        itemsIndexed(entries) { i, e ->
            val toggle = { chosen = if (i in chosen) chosen - i else chosen + i }
            Row(Modifier.fillMaxWidth().clickable(role = Role.Checkbox, onClick = toggle).padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Thumb(e.thumb, if (e.direct.any { !it.video }) Kind.IMAGE else Kind.VIDEO, Modifier.width(72.dp).aspectRatio(16f / 10))
                Column(Modifier.weight(1f)) {
                    Text(e.title, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(), textAlign = leading(), style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content))
                    if (e.duration > 0) Text(clockText(e.duration), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Checkbox(i in chosen, null, Modifier.padding(12.dp))
            }
        }
    }
    SheetAction(chosen.size, entries.size, { chosen = if (chosen.size == entries.size) emptyList() else entries.indices.toList() }) {
        onGo(entries.filterIndexed { i, _ -> i in chosen }, cap, audio)
    }
}

@Composable
private fun Batch(urls: List<String>, preferred: Int, onGo: (Int, Boolean) -> Unit) {
    var cap by rememberSaveable { mutableIntStateOf(preferred) }
    var audio by rememberSaveable { mutableStateOf(false) }
    Text(stringResource(R.string.links_count, "${urls.size}"), style = MaterialTheme.typography.titleMedium, modifier = edge.padding(bottom = 8.dp))
    Caps(cap, audio, { cap = it; audio = false }, { audio = true })
    Button({ onGo(cap, audio) }, edge.fillMaxWidth().padding(vertical = 16.dp).heightIn(min = 52.dp)) { Text(stringResource(R.string.download_count, "${urls.size}")) }
}

@Composable
private fun FileView(file: FileInfo, onGo: () -> Unit) {
    Header(file.name, if (file.size > 0) sizeText(LocalContext.current, file.size) else "", file.url.takeIf { file.kind == Kind.IMAGE }, file.kind)
    Button(onGo, edge.fillMaxWidth().padding(bottom = 20.dp).heightIn(min = 52.dp)) { Text(stringResource(R.string.download)) }
}

/** ملفات التورنت أو مجلد ميغا: نختار ثم ننزّل. */
@Composable
private fun BundleView(bundle: Bundle, onAdd: (List<Part>) -> Unit) {
    val context = LocalContext.current
    var off by rememberSaveable(bundle.title) { mutableStateOf(listOf<Int>()) }
    val picks = bundle.files.filter { it.index !in off }
    Column(edge.fillMaxWidth().padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(bundle.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (bundle.files.size > 1) {
                Checkbox(off.isEmpty(), { all -> off = if (all) emptyList() else bundle.files.map { it.index } })
            }
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
            items(bundle.files, key = { it.index }) { part ->
                val on = part.index !in off
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(on, role = Role.Checkbox) { off = if (it) off - part.index else off + part.index },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(part.name, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(sizeText(context, part.size), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (bundle.files.size > 1) Checkbox(on, null, Modifier.padding(12.dp))
                }
            }
        }
        Button({ onAdd(picks) }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = picks.isNotEmpty()) {
            Text(stringResource(R.string.download) + " · " + sizeText(context, picks.sumOf { it.size }))
        }
    }
}
