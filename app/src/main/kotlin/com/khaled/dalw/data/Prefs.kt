// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import android.content.Context
import androidx.core.content.edit
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class Look { SYSTEM, LIGHT, DARK }

@Serializable
data class Settings(
    val parallel: Int = 3,
    val segments: Int = 8,
    /** كيلوبايت في الثانية. الصفر بلا حد. */
    val speedLimit: Int = 0,
    val wifiOnly: Boolean = false,
    /** ساعات التنزيل المسموحة لمن باقته مجانية ليلًا. */
    val hours: Boolean = false,
    val fromHour: Int = 0,
    val toHour: Int = 7,
    val quality: Int = 720,
    val smallFiles: Boolean = true,
    val look: Look = Look.SYSTEM,
    val engineCheck: Long = 0,
    /** طريقة يوتيوب التي نجحت آخر مرة، مع VPN ودونه. */
    val likedVpn: String? = null,
    val liked: String? = null,
) {
    fun openAt(now: LocalTime): Boolean {
        if (!hours || fromHour == toHour) return true
        val h = now.hour
        return if (fromHour < toHour) h in fromHour until toHour else h >= fromHour || h < toHour
    }

    /** كم دقيقة حتى يتغير السماح. */
    fun minutesToChange(now: LocalTime): Long {
        val edge = LocalTime.of(if (openAt(now)) toHour else fromHour, 0)
        val m = now.until(edge, ChronoUnit.MINUTES)
        return (if (m < 0 || (m == 0L && !edge.isAfter(now))) m + 24 * 60 else m) + 1
    }
}

class Prefs(context: Context) {
    private val file = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val state = MutableStateFlow(
        file.getString("all", null)?.let { runCatching { json.decodeFromString(Settings.serializer(), it) }.getOrNull() } ?: Settings(),
    )
    val flow: StateFlow<Settings> = state
    val now get() = state.value

    @Synchronized
    fun update(change: (Settings) -> Settings) {
        state.value = change(state.value)
        file.edit { putString("all", json.encodeToString(Settings.serializer(), state.value)) }
    }
}
