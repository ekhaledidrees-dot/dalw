// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import com.khaled.dalw.data.statusFolderAllowed
import com.khaled.dalw.data.statusFresh
import com.khaled.dalw.data.statusGuesses
import com.khaled.dalw.data.statusNew
import com.khaled.dalw.data.statusWalk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusFolderTest {
    @Test
    fun onlyWhatsappFolders() {
        assertTrue(statusFolderAllowed("primary:Android/media/com.whatsapp"))
        assertTrue(statusFolderAllowed("primary:Android/media/com.whatsapp.w4b/WhatsApp Business/Media"))
        assertTrue(statusFolderAllowed("primary:WhatsApp/Media/.Statuses"))
        assertFalse(statusFolderAllowed("primary:Android/media"))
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
}
