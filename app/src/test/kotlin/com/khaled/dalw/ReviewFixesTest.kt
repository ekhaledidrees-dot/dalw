package com.khaled.dalw

import com.khaled.dalw.core.extOf
import com.khaled.dalw.core.linksIn
import com.khaled.dalw.core.nameFrom
import com.khaled.dalw.core.sameFiles
import java.net.URLEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** أعطال وجدتها مراجعة 1.6.0. */
class ReviewFixesTest {
    @Test
    fun longArabicNameKeepsItsExtension() {
        val name = "محاضرة ".repeat(40) + ".mkv"
        assertEquals("mkv", extOf(nameFrom("https://a.com/" + URLEncoder.encode(name, "UTF-8").replace("+", "%20"), null, null)))
    }

    @Test
    fun freshLinksFollowTheOldOrder() {
        val old = listOf("https://cdn/a.jpg?t=1", "https://cdn/b.jpg?t=1")
        assertEquals(listOf("https://cdn2/a.jpg?t=2", "https://cdn2/b.jpg?t=2"), sameFiles(old, listOf("https://cdn2/b.jpg?t=2", "https://cdn2/c.jpg", "https://cdn2/a.jpg?t=2")))
        assertNull(sameFiles(old, listOf("https://cdn2/c.jpg")))
    }

    @Test
    fun tiktokLiteAdIsNotASecondLink() {
        assertEquals(1, linksIn("https://vt.tiktok.com/ZS123/ This post is shared via TikTok Lite. Download: https://www.tiktok.com/tiktoklite").size)
    }
}
