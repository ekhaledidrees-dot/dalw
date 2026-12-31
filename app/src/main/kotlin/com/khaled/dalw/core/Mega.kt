// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.core

import java.io.InputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import okio.ByteString.Companion.decodeBase64

/** رابط ميغا عام: ملف أو مجلد. مفتاح فك التشفير في الرابط نفسه. */
data class MegaLink(val folder: Boolean, val id: String, val key: String, val only: String? = null)

private val NEW = Regex("mega(?:\\.co)?\\.nz/(file|folder)/([\\w-]+)#([\\w-]+)(?:/(?:file|folder)/([\\w-]+))?")
private val OLD = Regex("mega(?:\\.co)?\\.nz/#(F?)!([\\w-]+)!([\\w-]+)(?:!([\\w-]+))?")

fun megaLink(url: String): MegaLink? {
    NEW.find(url)?.let { m -> return MegaLink(m.groupValues[1] == "folder", m.groupValues[2], m.groupValues[3], m.groupValues[4].ifEmpty { null }) }
    val m = OLD.find(url) ?: return null
    return MegaLink(m.groupValues[1] == "F", m.groupValues[2], m.groupValues[3], m.groupValues[4].ifEmpty { null })
}

object MegaCrypto {
    fun decode(text: String): ByteArray = (text.replace(",", "").trimEnd('=').decodeBase64() ?: throw IllegalArgumentException("base64")).toByteArray()

    private fun aes(key: ByteArray, mode: Int, transform: String, iv: ByteArray? = null): Cipher = Cipher.getInstance(transform).apply {
        if (iv == null) init(mode, SecretKeySpec(key, "AES")) else init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
    }

    /** مفاتيح الملفات داخل المجلد مشفرة بمفتاح المجلد. */
    fun unwrap(wrapped: ByteArray, folderKey: ByteArray): ByteArray = aes(folderKey, Cipher.DECRYPT_MODE, "AES/ECB/NoPadding").doFinal(wrapped)

    /** مفتاح الملف 32 بايتًا يُطوى إلى 16؛ ومفتاح المجلد 16 كما هو. */
    fun aesKey(key: ByteArray): ByteArray = if (key.size == 32) ByteArray(16) { (key[it].toInt() xor key[it + 16].toInt()).toByte() } else key.copyOf(16)

    /** نص JSON الذي يحمل اسم الملف. null يعني أن المفتاح خاطئ. */
    fun attributes(encrypted: ByteArray, key: ByteArray): String? {
        if (encrypted.isEmpty() || encrypted.size % 16 != 0) return null
        val plain = String(aes(aesKey(key), Cipher.DECRYPT_MODE, "AES/CBC/NoPadding", ByteArray(16)).doFinal(encrypted), Charsets.UTF_8)
        return plain.takeIf { it.startsWith("MEGA{") }?.substring(4)?.trimEnd('\u0000')
    }

    /** فاك تشفير CTR يبدأ من أي موضع، للإكمال بعد الانقطاع. */
    fun cipher(key: ByteArray, offset: Long): Cipher {
        val iv = ByteArray(16)
        key.copyInto(iv, 0, 16, 24)
        var block = offset / 16
        for (i in 15 downTo 8) {
            iv[i] = block.toByte()
            block = block ushr 8
        }
        return aes(aesKey(key), Cipher.DECRYPT_MODE, "AES/CTR/NoPadding", iv).also { c ->
            val skip = (offset % 16).toInt()
            if (skip > 0) c.update(ByteArray(skip))
        }
    }

    /** بصمة ميغا للملف بعد فك تشفيره: تكشف أي تلف. */
    fun matches(input: InputStream, key: ByteArray): Boolean {
        val aesKey = aesKey(key)
        val start = ByteArray(16) { key[16 + it % 8] }
        val total = aes(aesKey, Cipher.ENCRYPT_MODE, "AES/ECB/NoPadding")
        var mac = ByteArray(16)
        val buffer = ByteArray(1 shl 16)
        var n = 0
        var more = true
        while (more) {
            // القطع تكبر 128 كيلوبايت كل مرة حتى ميغابايت ثم تثبت.
            var left = minOf(++n, 8) * 131072
            val chunk = aes(aesKey, Cipher.ENCRYPT_MODE, "AES/CBC/NoPadding", start)
            var last = ByteArray(0)
            var any = false
            while (left > 0) {
                var filled = 0
                val want = minOf(left, buffer.size)
                while (filled < want) {
                    val got = input.read(buffer, filled, want - filled)
                    if (got < 0) break
                    filled += got
                }
                if (filled == 0) {
                    more = false
                    break
                }
                val padded = (filled + 15) / 16 * 16
                buffer.fill(0, filled, padded)
                last = chunk.update(buffer, 0, padded)
                any = true
                left -= filled
                if (filled < want) {
                    more = false
                    break
                }
            }
            if (any) mac = total.doFinal(ByteArray(16) { (mac[it].toInt() xor last[last.size - 16 + it].toInt()).toByte() })
        }
        return (0 until 4).all { (mac[it].toInt() xor mac[it + 4].toInt()).toByte() == key[24 + it] && (mac[8 + it].toInt() xor mac[12 + it].toInt()).toByte() == key[28 + it] }
    }
}
