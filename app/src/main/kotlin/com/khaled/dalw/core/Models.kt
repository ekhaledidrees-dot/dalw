// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class Kind { VIDEO, AUDIO, IMAGE, FILE }

enum class State { QUEUED, RUNNING, PAUSED, DONE, FAILED }

enum class Trouble { NETWORK, LOGIN, GONE, UNSUPPORTED, SPACE, DRM, BLOCKED, LIVE, NOGAIN, NOPEERS, QUOTA, UNKNOWN }

/** كيف يُنفَّذ التنزيل. تُحفظ نية المستخدم لا الروابط المؤقتة، فيصح إكمالها بعد أيام. */
@Serializable
sealed interface Plan {
    /** ملفات من تورنت محفوظ. [picks] ترقيم الملفات داخله. */
    @Serializable
    data class Torrent(val source: String, val picks: List<Int>) : Plan

    /** ملف من ميغا؛ [node] حين يكون داخل مجلد. */
    @Serializable
    data class Mega(val link: String, val node: String = "") : Plan

    /** روابط مباشرة لملفات. */
    @Serializable
    @SerialName("direct")
    data class Direct(val urls: List<String>, val headers: Map<String, String> = emptyMap(), val name: String? = null) : Plan

    /** فيديو أو صوت من صفحة. الجودة 0 تعني الأعلى، ومعدل MP3 صفر يعني الصوت الأصلي. */
    @Serializable
    @SerialName("media")
    data class Media(
        val res: Int = 0,
        val audioOnly: Boolean = false,
        val mp3: Int = 0,
        val sub: String? = null,
        val referer: String? = null,
        val pick: Int = 0,
        /** ترميز أحدث يعطي الدقة نفسها بحجم أقل. */
        val small: Boolean = false,
    ) : Plan

    /** صور منشور أو ألبوم. الأرقام من 1، والفراغ يعني الكل. */
    @Serializable
    @SerialName("gallery")
    data class Gallery(val picks: List<Int> = emptyList(), val count: Int = 0) : Plan

    /** تقسيم ملف محفوظ إلى أجزاء. */
    @Serializable
    @SerialName("split")
    data class Split(val path: String, val partBytes: Long) : Plan

    /** استخراج صوت من فيديو محفوظ. */
    @Serializable
    @SerialName("extract")
    data class ToAudio(val path: String) : Plan

    /** إعادة ترميز فيديو محفوظ بدقة أقل ليصغر حجمه. الدقة هي الضلع الأقصر. */
    @Serializable
    @SerialName("compress")
    data class Compress(val path: String, val res: Int) : Plan

    /** قص مقطع من فيديو أو صوت محفوظ دون إعادة ترميز. الأوقات بالميلي ثانية. */
    @Serializable
    @SerialName("trim")
    data class Trim(val path: String, val from: Long, val to: Long) : Plan
}

@Serializable
data class Item(
    val id: Long,
    val url: String,
    val title: String,
    val kind: Kind,
    val plan: Plan,
    val site: String = "",
    val thumb: String? = null,
    val state: State = State.QUEUED,
    val trouble: Trouble? = null,
    val detail: String? = null,
    val files: List<String> = emptyList(),
    val size: Long = 0,
    val done: Long = 0,
    val duration: Int = 0,
    val rank: Long = id,
    /** ملفات من الألبوم لم تعد متاحة على الموقع. */
    val missing: Int = 0,
    /** عنوان للعرض وحده ريثما يكتمل تنزيل أُضيف دون فحص. */
    val shown: String = "",
    /** لا يُعاد قبل هذا الوقت (انتهت حصة الخدمة). */
    val after: Long = 0,
) {
    val local get() = plan is Plan.Split || plan is Plan.ToAudio || plan is Plan.Compress || plan is Plan.Trim
}

enum class Phase { PREPARING, DOWNLOADING, PROCESSING }

/** حال التنزيل الجاري. لا تُحفظ. */
data class Live(
    val phase: Phase = Phase.PREPARING,
    val done: Long = 0,
    val total: Long = 0,
    val speed: Long = 0,
    val slots: List<Slot> = emptyList(),
    val counted: Int = 0,
    val count: Int = 0,
) {
    val fraction: Float?
        get() = when {
            total > 0 -> (done.toFloat() / total).coerceIn(0f, 1f)
            count > 0 -> counted.toFloat() / count
            else -> null
        }
    val eta: Long? get() = if (speed > 0 && total > done) ((total - done) / speed).takeIf { it < 24 * 3600 } else null
}

/** جزء من الملف كنسبة من طوله: أين يبدأ، وأين وصل، وأين ينتهي. */
data class Slot(val start: Float, val pos: Float, val end: Float)
