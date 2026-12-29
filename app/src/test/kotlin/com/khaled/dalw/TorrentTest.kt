// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import com.khaled.dalw.core.MegaCrypto
import com.khaled.dalw.core.MegaLink
import com.khaled.dalw.core.magnetIn
import com.khaled.dalw.core.megaLink
import com.khaled.dalw.core.parseReadout
import com.khaled.dalw.core.parseTorrent
import com.khaled.dalw.data.isTorrent
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentTest {
    private fun s(text: String) = "${text.toByteArray().size}:$text"

    @Test fun multiFileTorrentSkipsPadding() {
        fun file(length: Int, vararg path: String) = "d6:lengthi${length}e4:pathl${path.joinToString("") { s(it) }}ee"
        val data = "d4:infod5:filesl${file(10, "a", "درس ١.mp4")}${file(5, ".pad", "5")}${file(7, "ملف.pdf")}e4:name${s("دورة")}ee"
        val info = parseTorrent(data.toByteArray())!!
        assertEquals("دورة", info.name)
        // الترقيم يبقى كما يعرفه aria2 ولو أخفينا ملف الحشو.
        assertEquals(listOf(1, 3), info.files.map { it.index })
        assertEquals(listOf("درس ١.mp4", "ملف.pdf"), info.files.map { it.name })
        assertEquals("دورة/ملف.pdf", info.paths[2])
    }

    @Test fun singleFileAndBrokenInput() {
        val info = parseTorrent("d4:infod6:lengthi42e4:name5:a.isoee".toByteArray())!!
        assertEquals(42L, info.files.single().size)
        assertNull(parseTorrent("<html>no</html>".toByteArray()))
        assertNull(parseTorrent("d4:infod4:name999999:x".toByteArray()))
        assertNull(parseTorrent(ByteArray(0)))
        assertNull(parseTorrent("l".repeat(5000).toByteArray()))
    }

    @Test fun magnetInsideSharedText() {
        val link = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=x&tr=http://t.example/a"
        assertEquals(link, magnetIn("خذ هذا $link شكرًا"))
        assertNull(magnetIn("magnet:?dn=only"))
        assertTrue(isTorrent("https://example.org/a.torrent?x=1"))
        assertFalse(isTorrent("https://example.org/a.mp4"))
    }

    @Test fun progressLine() {
        val p = parseReadout("[#2089b0 1.5MiB/10MiB(15%) CN:3 SD:1 DL:512KiB ETA:17s]")!!
        assertEquals(1_572_864L, p.done)
        assertEquals(10_485_760L, p.total)
        assertEquals(524_288L, p.speed)
        assertNull(parseReadout("[#2089b0 SEED(0.0) CN:1]"))
        assertNull(parseReadout("Download Results:"))
    }

    @Test fun megaLinks() {
        assertEquals(MegaLink(false, "AbC", "k-y_"), megaLink("https://mega.nz/file/AbC#k-y_"))
        assertEquals(MegaLink(true, "F1", "K", "N2"), megaLink("https://mega.nz/folder/F1#K/file/N2"))
        assertEquals(MegaLink(true, "F1", "K"), megaLink("https://mega.co.nz/#F!F1!K"))
        assertEquals(MegaLink(false, "A", "B"), megaLink("https://mega.nz/#!A!B"))
        assertNull(megaLink("https://mega.nz/start"))
    }

    // المرجع من مكتبة megajs: ملف 1500007 بايتًا مشفر بمفتاح معروف.
    private val key = MegaCrypto.decode("EBAQEBAQEBC0tciz2f6uNRAREhMUFRYXvLzCuNXzoDo")
    private val plain = ByteArray(1_500_007) { ((it * 31 + (it shr 8)) % 251).toByte() }

    @Test fun megaEncryptionMatchesReference() {
        // CTR متناظر: تشفير الأصل يعطي ما أنتجته المكتبة المرجعية.
        val encrypted = MegaCrypto.cipher(key, 0).doFinal(plain)
        val sha = MessageDigest.getInstance("SHA-256").digest(encrypted).joinToString("") { "%02x".format(it) }
        assertEquals("79a5e2b0c9fbb85c84f39579f8bbf5d9d78abb63d06c46f6b271f070d43e6e46", sha)
        // الإكمال من موضع ليس على حد كتلة.
        assertArrayEquals(plain.copyOfRange(100_003, plain.size), MegaCrypto.cipher(key, 100_003).doFinal(encrypted, 100_003, encrypted.size - 100_003))
    }

    @Test fun megaChecksum() {
        assertTrue(MegaCrypto.matches(ByteArrayInputStream(plain), key))
        plain[700_000] = (plain[700_000] + 1).toByte()
        assertFalse(MegaCrypto.matches(ByteArrayInputStream(plain), key))
    }
}
