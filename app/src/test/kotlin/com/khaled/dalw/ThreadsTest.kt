// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import com.khaled.dalw.core.Social
import com.khaled.dalw.core.isThread
import com.khaled.dalw.core.parseThread
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ThreadsTest {
    private val page = "https://www.threads.com/@name/post/DhBo9uzkuuy"
    private fun html(vararg posts: String) = """<script type="application/json" data-sjs>{"a":[${posts.joinToString(",")}]}</script>"""
    private val other = """{"code":"DhOther00001","image_versions2":{"candidates":[{"url":"https://c/other.jpg"}]},"video_versions":[{"url":"https://c/other.mp4","width":720,"height":720}]}"""
    private val dash = """<MPD mediaPresentationDuration=\"PT1M7.37S\"><Representation id=\"1v\" bandwidth=\"1130000\" codecs=\"vp09.00.40.08\" mimeType=\"video/mp4\" FBContentLength=\"800\" width=\"1440\" height=\"1080\"><BaseURL>https://c/v.mp4?a=1&amp;b=2</BaseURL></Representation><Representation id=\"2a\" bandwidth=\"73000\" codecs=\"mp4a.40.5\" mimeType=\"audio/mp4\" FBContentLength=\"50\"><BaseURL>https://c/a.mp4</BaseURL></Representation></MPD>"""
    private val video = """{"code":"DhBo9uzkuuy","caption":{"text":"عنوان\nسطر"},"has_audio":true,"image_versions2":{"candidates":[{"url":"https://c/t.jpg"}]},"video_versions":[{"url":"https://c/p.mp4","width":960,"height":720}],"video_dash_manifest":"$dash"}"""

    @Test fun links() {
        assertTrue(isThread(page))
        assertTrue(isThread("https://www.threads.net/@name/post/DhBo9uzkuuy?xmt=1"))
        assertTrue(isThread("https://threads.com/t/DhBo9uzkuuy"))
        assertFalse(isThread("https://www.threads.com/@name"))
        assertFalse(isThread("https://example.com/@name/post/DhBo9uzkuuy"))
    }

    @Test fun videoWithQualities() {
        val t = parseThread(html(other, video), page)!!
        val m = t.video!!
        assertEquals("عنوان", m.title)
        assertEquals(67.0, m.duration, 0.0)
        assertEquals(listOf(1080, 720), m.qualities.map { it.res })
        assertEquals(listOf("https://c/v.mp4?a=1&b=2", "https://c/a.mp4"), m.video(1080)!!.parts.map { it.url })
        assertEquals("mp4", m.video(1080)!!.ext)
        assertEquals("https://c/p.mp4", m.video(720)!!.parts.single().url)
        assertEquals("https://c/a.mp4", m.audio()!!.parts.single().url)
    }

    @Test fun albumAndQuote() {
        val image = """{"image_versions2":{"candidates":[{"url":"https://c/1.jpg"},{"url":"https://c/1s.jpg"}]},"video_versions":null}"""
        val clip = """{"image_versions2":{"candidates":[{"url":"https://c/2.jpg"}]},"video_versions":[{"url":"https://c/2.mp4"}]}"""
        val album = parseThread(html("""{"code":"DhBo9uzkuuy","image_versions2":{"candidates":[]},"carousel_media":[$image,$clip]}"""), page)!!
        assertNull(album.video)
        assertEquals(listOf("https://c/1.jpg", "https://c/2.mp4"), album.post.media.map { it.url })
        val quote = parseThread(html("""{"code":"DhBo9uzkuuy","image_versions2":{"candidates":[]},"text_post_app_info":{"share_info":{"quoted_post":$other}}}"""), page)!!
        assertEquals("https://c/other.mp4", quote.video!!.video(0)!!.parts.single().url)
    }

    @Test fun neverAnotherPost() {
        assertNull(parseThread(html(other), page))
        assertNull(parseThread(html("""{"code":"DhBo9uzkuuy","image_versions2":{"candidates":[]}}"""), page))
    }

    /** على الشبكة الحقيقية، بطلب صريح فقط: DALW_LIVE=1. */
    @Test fun live() {
        assumeTrue(System.getenv("DALW_LIVE") == "1")
        val social = Social(OkHttpClient())
        val v = runBlocking { social.thread("https://www.threads.net/@zuck/post/DhBo9uzkuuy") }!!.video!!
        println("LIVE " + v.title + " " + v.duration + " " + v.qualities.map { "${it.res}:${it.size}" } + " " + v.video(0)!!.parts.map { it.url })
        val a = runBlocking { social.thread("https://www.threads.com/@zuck/post/DhD-7YKEjlC") }!!
        println("LIVE " + a.post.title + " " + a.post.media.map { it.url.take(60) })
    }
}
