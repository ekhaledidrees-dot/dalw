// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence

/** مكتبة Media3 الأقدم تعرف مسارات الملف بنفسها. */
@OptIn(UnstableApi::class)
internal fun sequence(item: EditedMediaItem, @Suppress("UNUSED_PARAMETER") audio: Boolean): EditedMediaItemSequence =
    EditedMediaItemSequence.Builder(item).build()
