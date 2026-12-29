// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.core

/** رابط magnet داخل نص ملصق أو مشارَك. */
fun magnetIn(text: String): String? = Regex("magnet:\\?[^\\s\"'<>]+", RegexOption.IGNORE_CASE).findAll(text).map { it.value }
    .firstOrNull { "xt=urn:bt" in it.lowercase() }

/** ملف داخل تورنت أو مجلد ميغا. [index] ترقيم التورنت، و[id] مقبض ميغا. */
data class Part(val index: Int, val name: String, val size: Long, val id: String = "")

data class TorrentInfo(val name: String, val files: List<Part>, val paths: List<String>)

/** يقرأ ملف ‎.torrent: الاسم والملفات. null إن لم يكن ملف تورنت سليمًا. */
fun parseTorrent(data: ByteArray): TorrentInfo? = try {
    val info = (Bencode(data).read() as Map<*, *>)["info"] as Map<*, *>
    fun text(v: Any?) = String(v as ByteArray, Charsets.UTF_8)
    val name = text(info["name.utf-8"] ?: info["name"])
    val list = info["files"] as List<*>?
    val entries = if (list == null) {
        listOf(name to info["length"] as Long)
    } else {
        list.map { f ->
            f as Map<*, *>
            val path = (f["path.utf-8"] ?: f["path"]) as List<*>
            (name + "/" + path.joinToString("/") { text(it) }) to f["length"] as Long
        }
    }
    // ملفات الحشو التي تضيفها بعض البرامج لا تهم المستخدم.
    val files = entries.mapIndexed { i, (path, size) -> Part(i + 1, path.substringAfterLast('/'), size) }
        .filterIndexed { i, _ -> "_____padding_file" !in entries[i].first && "/.pad/" !in entries[i].first }
    if (files.isEmpty()) null else TorrentInfo(name, files, entries.map { it.first })
} catch (_: RuntimeException) {
    null
}

private class Bencode(val data: ByteArray) {
    var at = 0
    var depth = 0

    fun read(): Any {
        check(++depth < 40)
        val value: Any = when (data[at].toInt().toChar()) {
            'i' -> {
                at++
                number('e')
            }
            'l' -> {
                at++
                buildList { while (data[at].toInt().toChar() != 'e') add(read()) }.also { at++ }
            }
            'd' -> {
                at++
                buildMap {
                    while (data[at].toInt().toChar() != 'e') {
                        val key = String(read() as ByteArray, Charsets.UTF_8)
                        put(key, read())
                    }
                }.also { at++ }
            }
            else -> {
                val length = number(':')
                check(length >= 0 && length <= data.size - at)
                data.copyOfRange(at, at + length.toInt()).also { at += length.toInt() }
            }
        }
        depth--
        return value
    }

    private fun number(end: Char): Long {
        val from = at
        while (data[at].toInt().toChar() != end) at++
        return String(data, from, at - from, Charsets.US_ASCII).toLong().also { at++ }
    }
}

data class TorrentProgress(val done: Long, val total: Long, val speed: Long)

private val READOUT = Regex("\\[#\\w+ ([\\d.]+)([KMGT]?i?)B/([\\d.]+)([KMGT]?i?)B(?:\\(\\d+%\\))?[^\\]]*?(?:DL:([\\d.]+)([KMGT]?i?)B[^\\]]*)?]")

/** سطر التقدم الذي يطبعه aria2. */
fun parseReadout(line: String): TorrentProgress? {
    if ("SEED(" in line) return null
    val m = READOUT.find(line) ?: return null
    fun bytes(n: String, unit: String): Long {
        if (n.isEmpty()) return 0
        val power = when (unit.firstOrNull()) {
            'K' -> 1
            'M' -> 2
            'G' -> 3
            'T' -> 4
            else -> 0
        }
        return (n.toDouble() * (1L shl (10 * power))).toLong()
    }
    val v = m.groupValues
    return TorrentProgress(bytes(v[1], v[2]), bytes(v[3], v[4]), bytes(v[5], v[6]))
}
