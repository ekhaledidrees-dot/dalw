package com.khaled.dalw.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.khaled.dalw.R
import kotlinx.coroutines.launch

private const val OWNER_CARD = 1

/** أيقونة كل بطاقة، بترتيب العناوين في الموارد. */
private val ICONS = listOf(
    R.drawable.ic_download, R.drawable.ic_check, R.drawable.ic_globe, R.drawable.ic_heart, R.drawable.ic_paste, R.drawable.ic_share, R.drawable.ic_copy, R.drawable.ic_link, R.drawable.ic_download, R.drawable.ic_settings, R.drawable.ic_globe, R.drawable.ic_video, R.drawable.ic_video, R.drawable.ic_top, R.drawable.ic_cut, R.drawable.ic_audio, R.drawable.ic_file, R.drawable.ic_image, R.drawable.ic_download, R.drawable.ic_link, R.drawable.ic_file, R.drawable.ic_download, R.drawable.ic_lock, R.drawable.ic_image, R.drawable.ic_pause, R.drawable.ic_top, R.drawable.ic_audio, R.drawable.ic_video, R.drawable.ic_trim, R.drawable.ic_cut, R.drawable.ic_status, R.drawable.ic_settings, R.drawable.ic_offline, R.drawable.ic_pause, R.drawable.ic_retry, R.drawable.ic_globe, R.drawable.ic_lock, R.drawable.ic_check, R.drawable.ic_share, R.drawable.ic_top, R.drawable.ic_share, R.drawable.ic_download,
)

/** رحلة تعليمية: بطاقات تُقلَّب، تعرّف بالميزات وبصاحب التطبيق، وآخرها الدعم. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuideScreen(onBack: () -> Unit, onSupport: () -> Unit) {
    val titles = stringArrayResource(R.array.guide_titles)
    val texts = stringArrayResource(R.array.guide_texts)
    val pager = rememberPagerState { titles.size }
    val scope = rememberCoroutineScope()
    val last = pager.currentPage == titles.lastIndex
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.guide)) },
                navigationIcon = { IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) } },
                actions = { if (!last) TextButton(onBack) { Text(stringResource(R.string.guide_skip)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { inner ->
        Column(Modifier.padding(inner).fillMaxSize().navigationBarsPadding().padding(bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            LinearProgressIndicator({ (pager.currentPage + 1f) / titles.size }, Modifier.fillMaxWidth().padding(horizontal = 20.dp))
            Text("\u2066${pager.currentPage + 1} / ${titles.size}\u2069", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalPager(pager, Modifier.weight(1f)) { page ->
                Box(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)) {
                    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxSize()) {
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                            if (page == OWNER_CARD) {
                                Image(painterResource(R.drawable.owner), null, Modifier.size(160.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                            } else {
                                Box(Modifier.size(112.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                                    Icon(painterResource(ICONS[page]), null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                }
                            }
                            Text(titles[page], Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                            Text(texts[page], style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                            if (page == titles.lastIndex) Button(onSupport, Modifier.heightIn(min = 52.dp)) { Text(stringResource(R.string.support)) }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), Arrangement.spacedBy(12.dp)) {
                OutlinedButton({ scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }, Modifier.weight(1f).heightIn(min = 52.dp), enabled = pager.currentPage > 0) {
                    Text(stringResource(R.string.guide_prev))
                }
                Button({ if (last) onBack() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }, Modifier.weight(2f).heightIn(min = 52.dp)) {
                    Text(stringResource(if (last) R.string.guide_start else R.string.guide_next))
                }
            }
        }
    }
}

/** دعوة واحدة على الشاشة الرئيسية لمن لم يبدأ الرحلة بعد. */
@Composable
fun GuideOffer(onStart: () -> Unit, onLater: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
            Text(stringResource(R.string.guide_offer), style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(), Arrangement.End) {
                TextButton(onLater) { Text(stringResource(R.string.later)) }
                TextButton(onStart) { Text(stringResource(R.string.guide_start)) }
            }
        }
    }
}
