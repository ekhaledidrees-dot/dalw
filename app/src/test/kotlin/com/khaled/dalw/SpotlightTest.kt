// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import com.khaled.dalw.core.Social
import com.khaled.dalw.core.isSpotlight
import com.khaled.dalw.core.parseSpotlight
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class SpotlightTest {
    private val id = "W7_EDlXWTBiXAEEniNoMPwAAYYWtidGh"
    private fun html(of: String) = """<script type="application/ld+json">{"@type":"BreadcrumbList"}</script>
        <script type="application/ld+json">{"@type":"VideoObject","url":"https://www.snapchat.com/@a/spotlight/$of","name":"درس","duration":"PT1M15S","width":"540","height":"960","thumbnailUrl":"https://cf-st.sc-cdn.net/d/x.256.IRZXSOY","contentUrl":"https://cf-st.sc-cdn.net/d/x.27.IRZXSOY?mo=1&uc=46"}</script>"""

    @Test fun links() {
        assertTrue(isSpotlight("https://www.snapchat.com/spotlight/$id"))
        assertTrue(isSpotlight("https://www.snapchat.com/@name.x/spotlight/$id?share_id=1"))
        assertTrue(isSpotlight("https://snapchat.com/t/AbC123"))
        assertFalse(isSpotlight("https://www.snapchat.com/add/name"))
        assertFalse(isSpotlight("https://example.com/spotlight/$id"))
    }

    @Test fun readsPublicVideo() {
        val m = parseSpotlight(html(id), "https://www.snapchat.com/@a/spotlight/$id")!!
        assertEquals("درس", m.title)
        assertEquals(75.0, m.duration, 0.0)
        val v = m.video(720)!!
        assertTrue(v.plain)
        assertEquals("mp4", v.ext)
        assertEquals("https://cf-st.sc-cdn.net/d/x.27.IRZXSOY?mo=1&uc=46", v.parts.single().url)
        // الصوت وحده يُستخرج من الملف نفسه.
        assertEquals("m4a", m.audio()!!.ext)
        assertEquals(listOf(540), m.qualities.map { it.res })
    }

    @Test fun neverAnotherVideo() {
        assertNull(parseSpotlight(html("W7_another_video_1"), "https://www.snapchat.com/spotlight/$id"))
        assertNull(parseSpotlight(html(id), "https://www.snapchat.com/"))
    }

    /** على الشبكة الحقيقية، بطلب صريح فقط: DALW_LIVE=1. */
    @Test fun live() {
        assumeTrue(System.getenv("DALW_LIVE") == "1")
        val a = runBlocking { Social(OkHttpClient()).spotlight("https://www.snapchat.com/spotlight/W7_EDlXWTBiXAEEniNoMPwAAYYWtidGhudGZpAX1TKn0JAX1TKnXJAAAAAA") }!!
        println("LIVE " + a.title + " " + a.video(0)!!.size + " " + a.duration + " " + a.qualities.map { it.res } + " " + a.video(0)!!.parts.single().url)
    }
}
