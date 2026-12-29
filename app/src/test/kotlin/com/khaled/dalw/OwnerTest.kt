// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import com.khaled.dalw.data.Counts
import com.khaled.dalw.data.pingBody
import com.khaled.dalw.data.searchUrl
import com.khaled.dalw.data.searchWords
import com.khaled.dalw.data.supportDue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnerTest {
    private val day = 24 * 3600_000L
    private val now = 1_800_000_000_000L

    @Test
    fun `counts files by kind`() {
        val c = Counts(videos = 1) + listOf("/a/x.mp4", "/a/y.jpg", "/a/z.PNG", "/a/s.mp3", "/a/d.pdf")
        assertEquals(Counts(videos = 2, images = 2, audios = 1, files = 1), c)
    }

    @Test
    fun `ping carries numbers only`() {
        val body = pingBody("abc", "1.3.0", Counts(1, 2, 3, 4, 5L * 1024 * 1024 + 9, 125))
        assertEquals("""{"id":"abc","v":"1.3.0","videos":1,"images":2,"audios":3,"files":4,"mb":5,"minutes":2}""", body)
    }

    @Test
    fun `support reminder is weekly and can be silenced`() {
        assertFalse(supportDue(completed = 0, askedAt = 0, never = false, now = now))
        assertTrue(supportDue(completed = 1, askedAt = 0, never = false, now = now))
        assertFalse(supportDue(completed = 50, askedAt = now - 6 * day, never = false, now = now))
        assertTrue(supportDue(completed = 50, askedAt = now - 8 * day, never = false, now = now))
        assertFalse(supportDue(completed = 50, askedAt = 0, never = true, now = now))
    }

    @Test
    fun `search words travel as a yt-dlp search address`() {
        val url = searchUrl("  سورة   الكهف ")
        assertEquals("ytsearch20:سورة الكهف", url)
        assertEquals("سورة الكهف", searchWords(url))
        assertNull(searchWords("https://youtu.be/x"))
    }
}
