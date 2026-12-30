// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import com.khaled.dalw.core.Social
import com.khaled.dalw.core.parseSnapStory
import com.khaled.dalw.core.parseSpotlight
import kotlinx.serialization.json.JsonPrimitive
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

    private fun flight(vararg chunks: String) = chunks.joinToString("") { "<script>self.__next_f.push([1," + JsonPrimitive(it) + "])</script>" }

    private fun items(vararg ids: Pair<String, String>) = ids.joinToString(",") { (id, kind) -> """{"kind":"$kind","id":"$id","src":"https://cf-st.sc-cdn.net/d/$id","posterSrc":"https://cf-st.sc-cdn.net/d/$id.256"}""" }

    private val profile = flight(
        """22:[{"entry":{"id":"now2","href":"/@a/now2","playback":{"kind":"story","sequence":{"items":[${items("now1" to "video", "now2" to "image")}],"startIndex":0}}}}""",
        """,{"playback":{"kind":"story","sequence":{"items":[${items("old1" to "video")}]}}}]""",
    )

    @Test fun currentStory() {
        val s = parseSnapStory(profile, "https://www.snapchat.com/@a")!!
        assertEquals(listOf(true, false), s.post.media.map { it.video })
        assertNull(s.video)
    }

    @Test fun oneSnapByItsLink() {
        val s = parseSnapStory(profile, "https://www.snapchat.com/@a/now1?share_id=x")!!
        assertEquals("https://cf-st.sc-cdn.net/d/now1", s.video!!.video(0)!!.parts.single().url)
        // مقطع من المقتطفات المحفوظة يُطلب برقمه أيضًا.
        assertEquals("https://cf-st.sc-cdn.net/d/old1", parseSnapStory(profile, "https://www.snapchat.com/@a/old1")!!.post.media.single().url)
    }

    @Test fun nothingPublic() {
        assertNull(parseSnapStory(flight("""{"a":1}"""), "https://www.snapchat.com/@a"))
        assertNull(parseSnapStory("<html></html>", "https://www.snapchat.com/@a"))
    }

    /** على الشبكة الحقيقية، بطلب صريح فقط: DALW_LIVE=1. */
    @Test fun live() {
        assumeTrue(System.getenv("DALW_LIVE") == "1")
        val social = Social(OkHttpClient())
        for (url in (System.getenv("DALW_SNAP") ?: "").split(' ').filter { it.isNotEmpty() }) {
            val r = runCatching { runBlocking { social.snapchat(url) } }
            println("LIVE $url -> " + r.fold({ s -> "media=${s.post.media.size} video=${s.video?.video(0)?.size} ${s.video?.title ?: s.post.title}" }, { it.toString() }))
        }
    }
}
