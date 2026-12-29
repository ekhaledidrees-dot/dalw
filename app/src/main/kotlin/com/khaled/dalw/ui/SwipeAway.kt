// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import kotlin.math.abs
import kotlinx.coroutines.launch

/** رسالة أسفل الشاشة تُسحب يمينًا أو يسارًا فتختفي. [key] رسالة جديدة تبدأ من مكانها. */
@Composable
fun SwipeAway(key: Any?, onGone: () -> Unit, content: @Composable () -> Unit) {
    val shift = remember(key) { Animatable(0f) }
    var width by remember { mutableIntStateOf(1) }
    val scope = rememberCoroutineScope()
    Box(
        Modifier.fillMaxWidth().onSizeChanged { width = it.width.coerceAtLeast(1) }
            .graphicsLayer {
                translationX = shift.value
                alpha = 1f - (abs(shift.value) / width).coerceIn(0f, 1f)
            }
            .draggable(
                rememberDraggableState { by -> scope.launch { shift.snapTo(shift.value + by) } }, Orientation.Horizontal,
                onDragStopped = { speed ->
                    if (abs(shift.value) > width / 4f || abs(speed) > 1200f) {
                        val side = if (abs(speed) > 1200f) speed else shift.value
                        shift.animateTo(if (side > 0) width.toFloat() else -width.toFloat())
                        onGone()
                    } else {
                        shift.animateTo(0f)
                    }
                },
            ),
    ) { content() }
}
