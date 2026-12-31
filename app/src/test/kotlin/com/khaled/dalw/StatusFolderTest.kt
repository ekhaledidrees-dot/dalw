// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import com.khaled.dalw.data.statusFolderAllowed
import com.khaled.dalw.data.statusFresh
import com.khaled.dalw.data.statusGuesses
import com.khaled.dalw.data.statusHome
import com.khaled.dalw.data.statusKind
import com.khaled.dalw.data.statusMissing
import com.khaled.dalw.data.statusNew
import com.khaled.dalw.data.statusSettled
import com.khaled.dalw.data.statusWalk
import com.khaled.dalw.data.streamPart
import com.khaled.dalw.data.streamStem
import com.khaled.dalw.data.streamTotal
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusFolderTest {
    @Test
    fun onlyWhatsappFolders() {
        assertTrue(statusFolderAllowed("primary:Android/media/com.whatsapp"))
        assertTrue(statusFolderAllowed("primary:Android/media/com.whatsapp.w4b/WhatsApp Business/Media"))
        assertTrue(statusFolderAllowed("primary:WhatsApp/Media/.Statuses"))
        assertTrue(statusFolderAllowed("primary:Android/media"))
        assertFalse(statusFolderAllowed("primary:Android"))
        assertFalse(statusFolderAllowed("primary:DCIM/Camera"))
        assertFalse(statusFolderAllowed("primary:"))
    }

    @Test
    fun walksOnlyTowardsStatuses() {
        listOf("WhatsApp", "Media", ".Statuses", "accounts", "1001").forEach { assertTrue(it, statusWalk(it)) }
        listOf("Databases", "WhatsApp Images", "Backups", "").forEach { assertFalse(it, statusWalk(it)) }
    }

    @Test
    fun guessesHiddenFolderFromAnyLevel() {
        val base = "primary:Android/media/com.whatsapp"
        val main = "$base/WhatsApp/Media/.Statuses"
        assertTrue(main in statusGuesses(base))
        assertTrue("$base/WhatsApp/accounts/1001/Media/.Statuses" in statusGuesses("$base/"))
        assertTrue(main in statusGuesses("$base/WhatsApp"))
        assertTrue(statusGuesses("$base/WhatsApp/Media") == listOf(main))
        assertTrue(statusGuesses(main) == listOf(main))
        assertTrue("primary:WhatsApp/Media/.Statuses" in statusGuesses("primary:WhatsApp"))
    }

    @Test
    fun oldLeftoversAreHidden() {
        val now = 10L * 24 * 3600_000
        assertTrue(statusFresh(now - 23 * 3600_000L, now))
        assertFalse(statusFresh(now - 72 * 3600_000L, now))
    }

    @Test
    fun newStatusesComeFirst() {
        assertFalse(statusNew("a", null))
        assertFalse(statusNew("a", setOf("a")))
        assertTrue(statusNew("b", setOf("a")))
    }

    @Test
    fun secondWhatsAppIsAskedFor() {
        val both = listOf("com.whatsapp", "com.whatsapp.w4b")
        assertTrue(statusMissing(both, listOf("primary:Android/media/com.whatsapp")) == listOf("com.whatsapp.w4b"))
        assertTrue(statusMissing(both, listOf("primary:Android/media/com.whatsapp.w4b/WhatsApp Business/Media")) == listOf("com.whatsapp"))
        assertTrue(statusMissing(both, listOf("primary:Android/media")).isEmpty())
        assertTrue(statusMissing(listOf("com.whatsapp"), listOf("primary:Android/media/com.whatsapp")).isEmpty())
        assertTrue("primary:Android/media/com.whatsapp.w4b/WhatsApp Business/Media/.Statuses" in statusGuesses("primary:Android/media"))
    }

    @Test
    fun unnamedFilesAreKnownByTheirFirstBytes() {
        assertTrue(statusKind(byteArrayOf(-1, -40, -1, -32)) == com.khaled.dalw.core.Kind.IMAGE)
        assertTrue(statusKind("\u0000\u0000\u0000\u0018ftypmp42".toByteArray(Charsets.ISO_8859_1)) == com.khaled.dalw.core.Kind.VIDEO)
        assertTrue(statusKind("hello world 1234".toByteArray()) == null)
        assertTrue(statusHome(".Statuses") && statusHome(".StatusMedia") && !statusHome("WhatsApp Images"))
        assertFalse(statusSettled(1000, 2000))
    }

    /** القيم من فحص هاتف حقيقي: واتساب الأعمال 2.26.49.78 على سامسونج. */
    @Test
    fun streamingVideoTellsHowMuchArrived() {
        val head = byteArrayOf(0, 0, 0, 0, 0, 0xa1.toByte(), 0xfc.toByte(), 0x2a, 0, 0, 0, 0)
        assertTrue(streamTotal(head) == 10_615_850L)
        assertTrue(streamPart(640 * 1024L, 10_615_850L) == 6)
        assertTrue(streamPart(10_615_850L, 10_615_850L) == 100)
        assertTrue(streamStem("AbC=.tmp") == "AbC=")
        assertTrue(streamStem("AbC=.chk.tmp") == null && streamStem("AbC=.thumb.tmp") == null && streamStem("a.mp4") == null)
    }
}
