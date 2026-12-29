// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class Shape(val shortSide: Int, val seconds: Double, val audio: Boolean)

suspend fun shapeOf(file: File): Shape = withContext(Dispatchers.IO) {
    val r = MediaMetadataRetriever()
    try {
        r.setDataSource(file.path)
        fun number(key: Int) = r.extractMetadata(key)?.toLongOrNull() ?: 0
        Shape(
            minOf(number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH), number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)).toInt(),
            number(MediaMetadataRetriever.METADATA_KEY_DURATION) / 1000.0,
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null,
        )
    } catch (_: RuntimeException) {
        Shape(0, 0.0, true)
    } finally {
        r.release()
    }
}

/** بعتاد الهاتف: أسرع بكثير من الترميز البرمجي ولا يسخّنه. يرمي [ExportException] حين لا يقدر على الملف. */
@OptIn(UnstableApi::class)
suspend fun hardwareCompress(context: Context, input: File, output: File, shape: Shape, res: Int, bitrate: Int, onProgress: (Int) -> Unit) =
    withContext(Dispatchers.Main) {
        val app = context.applicationContext
        val done = CompletableDeferred<Unit>()
        val transformer = Transformer.Builder(app)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(
                DefaultEncoderFactory.Builder(app)
                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                    .build(),
            )
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    done.complete(Unit)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    done.completeExceptionally(exportException)
                }
            })
            .build()
        // لا نكبّر فيديو أصغر من المطلوب.
        val effects: List<Effect> = if (shape.shortSide > res) listOf(Presentation.createForShortSide(res)) else emptyList()
        val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(input))).setEffects(Effects(emptyList(), effects)).build()
        val sequence = if (shape.audio) EditedMediaItemSequence.withAudioAndVideoFrom(listOf(item)) else EditedMediaItemSequence.withVideoFrom(listOf(item))
        try {
            transformer.start(Composition.Builder(sequence).setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL).build(), output.path)
            val progress = ProgressHolder()
            while (!done.isCompleted) {
                if (transformer.getProgress(progress) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(progress.progress)
                delay(400)
            }
            done.await()
        } finally {
            // يشمل الإيقاف المؤقت والإلغاء، ونحن ما زلنا على الخيط الرئيسي.
            if (!done.isCompleted) transformer.cancel()
        }
    }
