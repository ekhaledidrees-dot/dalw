// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import android.media.MediaCodecList
import android.os.Build
import com.khaled.dalw.core.Codec

/** ما يفكّه هذا الهاتف بسلاسة. AV1 البرمجي ثقيل قبل أندرويد 14 فلا نعتمد عليه. */
val decodable: Set<Codec> by lazy {
    val decoders = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder } }.getOrDefault(emptyList())
    fun has(mime: String, hardwareOnly: Boolean) = decoders.any { d ->
        d.supportedTypes.any { it.equals(mime, true) } && (!hardwareOnly || Build.VERSION.SDK_INT >= 29 && d.isHardwareAccelerated)
    }
    buildSet {
        add(Codec.H264)
        if (has("video/x-vnd.on2.vp9", false)) add(Codec.VP9)
        if (has("video/av01", Build.VERSION.SDK_INT < 34)) add(Codec.AV1)
    }
}
