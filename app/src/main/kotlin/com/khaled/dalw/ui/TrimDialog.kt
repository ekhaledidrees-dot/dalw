// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.ui

import android.media.MediaMetadataRetriever
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import com.khaled.dalw.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** أقصر مقطع يمكن قصه. */
private const val SHORTEST = 1000f

private fun durationOf(path: String): Long = MediaMetadataRetriever().let { r ->
    try {
        r.setDataSource(path)
        r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0
    } catch (_: RuntimeException) {
        0
    } finally {
        r.release()
    }
}

/** اختيار بداية المقطع ونهايته. الأوقات بالميلي ثانية. */
@Composable
fun TrimDialog(path: String, onCut: (Long, Long) -> Unit, onClose: () -> Unit) {
    val total by produceState(-1L, path) { value = withContext(Dispatchers.IO) { durationOf(path) } }
    var range by remember(total) { mutableStateOf(0f..total.coerceAtLeast(0).toFloat()) }
    val usable = total > SHORTEST
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.trim)) },
        text = {
            when {
                total < 0 -> CircularProgressIndicator()
                !usable -> Text(stringResource(R.string.trouble_unknown))
                else -> Column {
                    val max = total.toFloat()
                    fun from(v: Float) { range = v.coerceIn(0f, range.endInclusive - SHORTEST)..range.endInclusive }
                    fun to(v: Float) { range = range.start..v.coerceIn(range.start + SHORTEST, max) }
                    RangeSlider(
                        value = range, valueRange = 0f..max,
                        onValueChange = { if (it.endInclusive - it.start >= SHORTEST) range = it },
                    )
                    // السحب تقريبي، والزران يضبطان بالثانية.
                    Edge(stringResource(R.string.from), range.start, { from(range.start - 1000) }, { from(range.start + 1000) })
                    Edge(stringResource(R.string.to), range.endInclusive, { to(range.endInclusive - 1000) }, { to(range.endInclusive + 1000) })
                }
            }
        },
        confirmButton = {
            Button({ onCut(range.start.toLong(), range.endInclusive.toLong()) }, enabled = usable) { Text(stringResource(R.string.cut)) }
        },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun Edge(label: String, at: Float, less: () -> Unit, more: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(less) { Text("−1") }
            Text(clockText((at / 1000).toInt()), style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Ltr))
            TextButton(more) { Text("+1") }
        }
    }
}
