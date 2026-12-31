// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.ui

import android.content.ClipData
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.selected
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.khaled.dalw.R
import com.khaled.dalw.core.Item
import com.khaled.dalw.core.Kind
import com.khaled.dalw.core.Live
import com.khaled.dalw.core.Phase
import com.khaled.dalw.core.Plan
import com.khaled.dalw.core.Slot
import com.khaled.dalw.core.State
import com.khaled.dalw.core.Trouble
import com.khaled.dalw.data.Hold
import kotlinx.coroutines.launch

class HomeActions(
    val paste: () -> Unit,
    val browser: (String?) -> Unit,
    val settings: () -> Unit,
    val statuses: () -> Unit,
    val pause: (Long) -> Unit,
    val resume: (Long) -> Unit,
    val first: (Long) -> Unit,
    val pauseAll: () -> Unit,
    val resumeAll: () -> Unit,
    val remove: (List<Item>, Boolean) -> Unit,
    val report: (Item) -> Unit,
    val split: (Item, Long) -> Unit,
    val toAudio: (Item) -> Unit,
    val compress: (Item, Int) -> Unit,
    val trim: (Item, Long, Long) -> Unit,
    val open: (Item) -> Unit,
    val share: (Item) -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(items: List<Item>, live: Map<Long, Live>, hold: Hold, snack: SnackbarHostState, on: HomeActions, notice: @Composable () -> Unit = {}) {
    var filter by rememberSaveable { mutableStateOf<Kind?>(null) }
    var menu by rememberSaveable { mutableStateOf<Long?>(null) }
    // ضغطة مطوّلة تبدأ الاختيار، وما بعدها ضغطات عادية.
    var picked by rememberSaveable { mutableStateOf<List<Long>>(emptyList()) }
    val chosen = items.filter { it.id in picked }
    val picking = chosen.isNotEmpty()
    fun toggle(id: Long) {
        picked = if (id in picked) picked - id else picked + id
    }
    fun removeChosen() {
        on.remove(chosen, false)
        picked = emptyList()
    }
    BackHandler(picking) { picked = emptyList() }
    // الحذف من الهاتف نهائي: سؤال واحد بالعدد والحجم.
    var asking by remember { mutableStateOf(emptyList<Item>()) }
    if (asking.isNotEmpty()) androidx.compose.material3.AlertDialog(
        onDismissRequest = { asking = emptyList() },
        title = { Text(stringResource(R.string.delete_ask)) },
        text = {
            val count = asking.sumOf { maxOf(it.files.size, 1) }
            val size = sizeText(LocalContext.current, asking.sumOf { it.size })
            Text(if (count == 1) "${neat(asking[0].label)}\n$size" else "${stringResource(R.string.files_count, "$count")} · $size")
        },
        confirmButton = {
            Button(
                {
                    on.remove(asking, true)
                    asking = emptyList()
                    picked = emptyList()
                },
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
            ) { Text(stringResource(R.string.delete)) }
        },
        dismissButton = { TextButton({ asking = emptyList() }) { Text(stringResource(R.string.no)) } },
    )
    val kinds = items.map { it.kind }.distinct().sorted()
    val shown = if (filter != null && filter in kinds) items.filter { it.kind == filter } else items
    // تنزيل جديد لا تخفيه التصفية: نعود إلى الكل ليُرى.
    val newest = items.maxOfOrNull { it.id } ?: 0
    var last by rememberSaveable { mutableStateOf(newest) }
    val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(newest) {
        // القائمة تثبت على ما كان ظاهرًا، فيختفي الجديد فوقها.
        if (newest > last && items.isNotEmpty()) scroll.scrollToItem(0)
        if (newest > last && items.firstOrNull { it.id == newest }?.kind != filter) filter = null
        last = newest
    }
    // الجاري والمنتظر أولًا: هو ما يفتح المستخدم التطبيق ليراه.
    val ordered = shown.sortedWith(compareBy<Item> { if (it.state == State.DONE) 1 else 0 }.thenBy { if (it.state == State.DONE) -it.id else it.rank })

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snack) { SwipeAway(it, it::dismiss) { Snackbar(it) } } },
        topBar = {
            if (picking) TopAppBar(
                title = { Text("${chosen.size}") },
                navigationIcon = { IconButton({ picked = emptyList() }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.select_none)) } },
                actions = {
                    val all = shown.all { it.id in picked }
                    TextButton({ picked = if (all) emptyList() else shown.map { it.id } }) { Text(stringResource(if (all) R.string.select_none else R.string.select_all)) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) else TopAppBar(
                title = { Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium) },
                actions = {
                    IconButton(on.statuses) { Icon(painterResource(R.drawable.ic_status), stringResource(R.string.statuses)) }
                    IconButton({ on.browser(null) }) { Icon(painterResource(R.drawable.ic_globe), stringResource(R.string.browser)) }
                    IconButton(on.settings) { Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.settings)) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer),
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.background) {
                if (picking) {
                    Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp), Arrangement.spacedBy(10.dp)) {
                        androidx.compose.material3.OutlinedButton({ removeChosen() }, Modifier.weight(1f).heightIn(min = 56.dp)) { Text(stringResource(R.string.remove_from_list), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
                        Button(
                            { asking = chosen }, Modifier.weight(1f).heightIn(min = 56.dp),
                            colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                        ) { Text(stringResource(R.string.delete_phone), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
                    }
                    return@Surface
                }
                Column(Modifier.navigationBarsPadding()) {
                    notice()
                    Button(on.paste, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).heightIn(min = 56.dp)) {
                        Icon(painterResource(R.drawable.ic_paste), null, Modifier.size(22.dp))
                        Text(stringResource(R.string.paste_link), Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        },
    ) { inner ->
        if (items.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(inner), Arrangement.Center, Alignment.CenterHorizontally) {
                Image(painterResource(R.drawable.art_bucket), null, Modifier.size(132.dp))
                Text(stringResource(R.string.empty), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(inner), state = scroll, contentPadding = PaddingValues(bottom = 12.dp)) {
                val busy = items.any { it.state == State.RUNNING || it.state == State.QUEUED }
                val paused = items.any { it.state == State.PAUSED }
                if (busy || paused) item(key = "bar") { Overall(items, live, hold, busy, on) }
                if (kinds.size > 1) {
                    item(key = "kinds") {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(filter == null || filter !in kinds, { filter = null }, { Text(stringResource(R.string.all)) })
                            kinds.forEach { k -> FilterChip(filter == k, { filter = k }, { Text(stringResource(kindName(k))) }) }
                        }
                    }
                }
                items(ordered, key = { it.id }) { item ->
                    ItemRow(item, live[item.id], hold, Modifier.animateItem(), on, picking, item.id in picked, { toggle(item.id) }) { menu = item.id }
                }
            }
        }
    }
    items.firstOrNull { it.id == menu }?.let { item -> ItemMenu(item, on, { toggle(item.id) }, { asking = listOf(item) }) { menu = null } }
}

fun kindName(k: Kind) = when (k) {
    Kind.VIDEO -> R.string.kind_video
    Kind.AUDIO -> R.string.kind_audio
    Kind.IMAGE -> R.string.kind_images
    Kind.FILE -> R.string.kind_file
}

@Composable
private fun Overall(items: List<Item>, live: Map<Long, Live>, hold: Hold, busy: Boolean, on: HomeActions) {
    val context = LocalContext.current
    val speed = live.values.sumOf { it.speed }
    val waiting = busy && live.isEmpty() && hold != Hold.NONE
    val text = when {
        waiting -> holdText(context, hold)
        busy -> if (speed > 0) speedText(context, speed) else ""
        else -> stringResource(R.string.paused)
    }
    if (items.count { it.state != State.DONE && it.state != State.FAILED } < 2 && !waiting) return
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        // من رفض إذن التخزين لا طريق له إلا إعدادات التطبيق.
        val fix = if (waiting && hold == Hold.STORAGE) Modifier.clickable {
            runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null))) }
        } else Modifier
        Text(text, Modifier.weight(1f).then(fix), style = MaterialTheme.typography.titleSmall, color = if (waiting) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
        if (busy) TextButton(on.pauseAll) { Text(stringResource(R.string.pause_all)) } else TextButton(on.resumeAll) { Text(stringResource(R.string.resume_all)) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemRow(item: Item, live: Live?, hold: Hold, modifier: Modifier, on: HomeActions, picking: Boolean, picked: Boolean, onPick: () -> Unit, onMenu: () -> Unit) {
    val context = LocalContext.current
    val more = stringResource(R.string.more)
    Row(
        modifier.fillMaxWidth().background(if (picked) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .combinedClickable(onClick = { if (picking) onPick() else if (item.state == State.DONE) on.open(item) else onMenu() }, onLongClick = onPick, onLongClickLabel = stringResource(R.string.select))
            .semantics { selected = picked }
            .padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        // بعد الحفظ نعرض من الملف نفسه، فتبقى الصورة بلا إنترنت.
        val local = item.files.firstOrNull()?.takeIf { item.state == State.DONE && item.kind != Kind.AUDIO && item.kind != Kind.FILE }
        Thumb(local ?: item.thumb, item.kind, Modifier.size(76.dp, 60.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                neat(item.label), maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = leading(), modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
            )
            when (item.state) {
                State.RUNNING -> Running(live ?: Live(done = item.done, total = item.size))
                State.PAUSED -> {
                    if (item.size > 0 && item.done > 0) SlotBar(listOf(Slot(0f, item.done.toFloat() / item.size, 1f)), dim = true)
                    Status(if (item.size > 0 && item.done > 0) "${stringResource(R.string.paused)} · ${percentText((item.done * 100 / item.size).toInt())}" else stringResource(R.string.paused))
                }
                State.QUEUED -> {
                    // المنتظر يُظهر ما نزل منه: انقطاع الشبكة لا يعني ضياعه.
                    val part = if (item.size > 0 && item.done > 0) percentText((item.done * 100 / item.size).toInt()) else null
                    if (part != null) SlotBar(listOf(Slot(0f, item.done.toFloat() / item.size, 1f)), dim = true)
                    val text = if (item.after > System.currentTimeMillis()) {
                        stringResource(R.string.quota_until, android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(item.after)))
                    } else {
                        holdText(context, if (item.local) Hold.NONE else hold)
                    }
                    Status(listOfNotNull(text, part).joinToString(" · "))
                }
                State.FAILED -> Status(troubleText(context, item), MaterialTheme.colorScheme.error)
                State.DONE -> {
                    val n = item.files.size
                    val parts = listOfNotNull(sizeText(context, item.size), stringResource(R.string.files_count, "$n").takeIf { n > 1 }, item.duration.takeIf { it > 0 }?.let(::clockText), stringResource(R.string.missing, "${item.missing}").takeIf { item.missing > 0 })
                    Status(parts.joinToString(" · "))
                }
            }
        }
        if (picking) {
            androidx.compose.material3.Checkbox(picked, { onPick() })
        } else when (item.state) {
            State.RUNNING, State.QUEUED -> FilledTonalIconButton({ on.pause(item.id) }) { Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.pause)) }
            State.PAUSED -> FilledTonalIconButton({ on.resume(item.id) }) { Icon(painterResource(R.drawable.ic_play), stringResource(R.string.resume)) }
            State.FAILED -> FilledTonalIconButton({ on.resume(item.id) }) { Icon(painterResource(R.drawable.ic_retry), stringResource(R.string.retry)) }
            State.DONE -> IconButton(onMenu) { Icon(painterResource(R.drawable.ic_more), more) }
        }
    }
}

@Composable
private fun Status(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Running(live: Live) {
    val context = LocalContext.current
    val fraction = live.fraction
    if (fraction == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp))
    } else {
        SlotBar(live.slots.ifEmpty { listOf(Slot(0f, fraction, 1f)) }, fraction = fraction)
    }
    val text = when (live.phase) {
        Phase.PREPARING -> stringResource(R.string.preparing)
        Phase.PROCESSING -> stringResource(R.string.processing)
        Phase.DOWNLOADING -> listOfNotNull(
            if (live.count > 1) "${live.counted}/${live.count}" else fraction?.let { percentText((it * 100).toInt()) } ?: sizeText(context, live.done),
            live.speed.takeIf { it > 0 }?.let { speedText(context, it) },
            live.eta?.let { etaText(context, it) },
        ).joinToString(" · ")
    }
    Status(text)
}

/** شريط التقدم المجزأ: كل جزء من الملف يمتلئ وحده، فيُرى التقسيم وهو يعمل. */
@Composable
fun SlotBar(slots: List<Slot>, dim: Boolean = false, fraction: Float = slots.firstOrNull()?.pos ?: 0f) {
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val fill = if (dim) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(Modifier.fillMaxWidth().height(6.dp).semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction.coerceIn(0f, 1f), 0f..1f) }) {
        val gap = if (slots.size > 1) 2.dp.toPx() else 0f
        val round = CornerRadius(size.height / 2)
        fun bar(from: Float, to: Float, color: Color) {
            val a = from * size.width
            val w = ((to - from) * size.width).coerceAtLeast(0f)
            if (w > 0.5f) drawRoundRect(color, Offset(if (rtl) size.width - a - w else a, 0f), Size(w, size.height), round)
        }
        val inset = gap / size.width / 2
        slots.forEach { s ->
            val from = s.start + if (s.start > 0f) inset else 0f
            val to = (s.end - if (s.end < 1f) inset else 0f).coerceAtLeast(from)
            bar(from, to, track)
            bar(from, s.pos.coerceIn(from, to), fill)
        }
    }
}

@Composable
private fun MenuRow(icon: Int, text: String, color: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) {
    Surface(onClick = onClick, color = Color.Transparent, contentColor = color) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Icon(painterResource(icon), null)
            Text(text, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

private const val MB = 1024L * 1024

/** أحجام تقف عندها التطبيقات: مرفق بريد، واتساب، ملف تلغرام، بطاقة FAT32. */
private val PARTS = listOf(16 * MB, 50 * MB, 100 * MB, 500 * MB, 1950 * MB, 3900 * MB)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ItemMenu(item: Item, on: HomeActions, onPick: () -> Unit, onErase: () -> Unit, onClose: () -> Unit) {
    var splitting by remember { mutableStateOf(false) }
    var shrinking by remember { mutableStateOf(false) }
    var trimming by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    fun act(block: () -> Unit): () -> Unit = {
        onClose()
        block()
    }
    if (trimming) {
        TrimDialog(item.files[0], onCut = { from, to -> onClose(); on.trim(item, from, to) }, onClose = onClose)
        return
    }
    ModalBottomSheet(onClose, sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 8.dp)) {
            Text(
                neat(item.label), maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = leading(),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 8.dp), style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
            )
            if (splitting) {
                Text(stringResource(R.string.part_size), Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PARTS.filter { it < item.size }.forEach { p -> FilterChip(false, act { on.split(item, p) }, { Text(sizeText(context, p)) }) }
                }
                return@Column
            }
            if (shrinking) {
                val seconds by androidx.compose.runtime.produceState(item.duration.toDouble()) { if (value <= 0) value = com.khaled.dalw.data.shapeOf(java.io.File(item.files[0])).seconds }
                FlowRow(Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(720, 480, 360).forEach { res ->
                        // الحجم المتوقع يقول أيها الأصغر بلا شرح.
                        val guess = if (seconds > 0) ((com.khaled.dalw.core.targetBitrate(res, item.size, seconds) + 128_000L) * seconds / 8).toLong() else 0
                        FilterChip(false, act { on.compress(item, res) }, { Text(if (guess in 1 until item.size) "${res}p · ${sizeText(context, guess)}" else "${res}p") })
                    }
                }
                return@Column
            }
            val done = item.state == State.DONE
            if (done) {
                MenuRow(R.drawable.ic_share, stringResource(R.string.share), onClick = act { on.share(item) })
                if (item.kind == Kind.VIDEO && item.files.size == 1) MenuRow(R.drawable.ic_audio, stringResource(R.string.extract_audio), onClick = act { on.toAudio(item) })
                if (item.kind == Kind.VIDEO && item.files.size == 1) MenuRow(R.drawable.ic_video, stringResource(R.string.shrink)) { shrinking = true }
                if ((item.kind == Kind.VIDEO || item.kind == Kind.AUDIO) && item.files.size == 1) MenuRow(R.drawable.ic_trim, stringResource(R.string.trim)) { trimming = true }
                if (item.files.size == 1 && item.size > PARTS[0]) MenuRow(R.drawable.ic_cut, stringResource(R.string.split)) { splitting = true }
            } else {
                if (item.state != State.RUNNING) MenuRow(R.drawable.ic_top, stringResource(R.string.start_now), onClick = act { on.first(item.id) })
            }
            // حالة واتساب محفوظة لا رابط لها.
            if (!item.local && (item.plan as? Plan.Direct)?.urls?.isEmpty() != true) {
                MenuRow(R.drawable.ic_copy, stringResource(R.string.copy_link), onClick = act { scope.launch { clipboard.setClipEntry(ClipData.newPlainText("", item.url).toClipEntry()) } })
            }
            if (item.state == State.FAILED && item.detail != null) {
                MenuRow(R.drawable.ic_file, stringResource(R.string.copy_error), onClick = act { scope.launch { clipboard.setClipEntry(ClipData.newPlainText("", "${Build.VERSION.SDK_INT}\n${item.url}\n${item.detail}").toClipEntry()) } })
                MenuRow(R.drawable.ic_share, stringResource(R.string.report_error), onClick = act { on.report(item) })
            }
            MenuRow(R.drawable.ic_check, stringResource(R.string.select), onClick = act(onPick))
            if (done) MenuRow(R.drawable.ic_close, stringResource(R.string.remove_from_list), onClick = act { on.remove(listOf(item), false) })
            MenuRow(R.drawable.ic_delete, stringResource(if (done) R.string.delete_phone else R.string.delete), MaterialTheme.colorScheme.error, act { if (done) onErase() else on.remove(listOf(item), true) })
        }
    }
}

/** تاريخ ووقت ولاحقة في آخر اسم عربي: تُقرأ كتلة واحدة فلا ينقلب ترتيبها. */
private fun neat(label: String) = TAIL.replace(label) { "\u2066${it.value}\u2069" }
private val TAIL = Regex("\\d{4}-\\d{2}-\\d{2}[ \\d-]*(\\(\\d+\\))?(\\.\\w{2,4})?$")
