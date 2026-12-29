// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import com.khaled.dalw.core.Extracted
import com.khaled.dalw.core.Item
import com.khaled.dalw.core.Kind
import com.khaled.dalw.core.Plan
import com.khaled.dalw.core.Route
import com.khaled.dalw.core.Site
import com.khaled.dalw.core.Trouble
import com.khaled.dalw.core.kindOf
import com.khaled.dalw.core.linksIn
import com.khaled.dalw.core.nameFrom
import com.khaled.dalw.core.parseExtract
import com.khaled.dalw.core.parseGallery
import com.khaled.dalw.core.routeOf
import com.khaled.dalw.core.safeName
import com.khaled.dalw.core.scanPage
import com.khaled.dalw.core.troubleOf
import com.khaled.dalw.core.instagramCode
import com.khaled.dalw.core.parseInstagramEmbed
import kotlinx.serialization.builtins.serializer
import com.khaled.dalw.data.Settings
import com.khaled.dalw.data.compareVersions
import java.time.LocalTime
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.khaled.dalw.core.Codec
import com.khaled.dalw.core.isSingleVideo
import com.khaled.dalw.core.targetBitrate
import com.khaled.dalw.core.Profile
import com.khaled.dalw.core.profileOf
import com.khaled.dalw.core.channelVideos
import com.khaled.dalw.core.facebookPhotoId
import com.khaled.dalw.core.facebookSetId
import com.khaled.dalw.core.parseFacebookEmbed
import com.khaled.dalw.core.parseFacebookPost
import com.khaled.dalw.core.isFacebookPost
import com.khaled.dalw.core.parseInstagramPost
import com.khaled.dalw.core.parseTelegram
import com.khaled.dalw.core.parseFxTwitter
import com.khaled.dalw.core.parseFacebookSet
import com.khaled.dalw.core.parseFacebookPhoto
import org.junit.Test

class CoreTest {
    private fun one(formats: String, extra: String = "") =
        (parseExtract("""{"id":"a","title":"عنوان","duration":100,"webpage_url":"https://e.com/a"$extra,"formats":[$formats]}""") as Extracted.One).info

    private val youtube = """
        {"format_id":"sb0","ext":"mhtml","protocol":"mhtml","url":"https://x/s","vcodec":"none","acodec":"none"},
        {"format_id":"140-drc","ext":"m4a","protocol":"https","url":"https://x/1","vcodec":"none","acodec":"mp4a.40.2","tbr":129,"filesize":1000,"format_note":"medium, DRC","language_preference":-1},
        {"format_id":"140","ext":"m4a","protocol":"https","url":"https://x/2","vcodec":"none","acodec":"mp4a.40.2","tbr":129,"filesize":1000,"language_preference":10},
        {"format_id":"140-5","ext":"m4a","protocol":"https","url":"https://x/2b","vcodec":"none","acodec":"mp4a.40.2","tbr":160,"filesize":1000,"language_preference":-10},
        {"format_id":"251","ext":"webm","protocol":"https","url":"https://x/3","vcodec":"none","acodec":"opus","tbr":150,"filesize":1200,"language_preference":10},
        {"format_id":"18","ext":"mp4","protocol":"https","url":"https://x/4","vcodec":"avc1.42001E","acodec":"mp4a.40.2","width":640,"height":360,"tbr":500,"filesize":5000},
        {"format_id":"136","ext":"mp4","protocol":"https","url":"https://x/5","vcodec":"avc1.4d401f","acodec":"none","width":1280,"height":720,"tbr":1000,"filesize":9000},
        {"format_id":"247","ext":"webm","protocol":"https","url":"https://x/6","vcodec":"vp9","acodec":"none","width":1280,"height":720,"tbr":1500,"filesize":9500},
        {"format_id":"313","ext":"webm","protocol":"https","url":"https://x/7","vcodec":"vp9","acodec":"none","width":3840,"height":2160,"tbr":9000,"filesize":90000}
    """

    @Test
    fun `picks the format every phone plays`() {
        val i = one(youtube)
        assertEquals(listOf(2160, 720, 360), i.qualities.map { it.res })
        assertEquals("136+140", i.video(720)!!.selector)
        assertEquals("mp4", i.video(720)!!.ext)
        assertEquals("18", i.video(480)!!.selector)
        assertEquals("313+140", i.video(0)!!.selector)
        assertEquals("mkv", i.video(0)!!.ext)
        assertEquals("140", i.audio()!!.selector)
        assertEquals(10000L, i.video(720)!!.size)
        assertEquals("18", i.video(144)!!.selector)
    }

    @Test
    fun `twitter prefers the direct file over the stream`() {
        val i = one(
            """{"format_id":"hls-audio","protocol":"m3u8_native","ext":"mp4","vcodec":"none","url":"https://v/a.m3u8"},
            {"format_id":"http-2176","protocol":"https","ext":"mp4","width":720,"height":900,"tbr":2176,"url":"https://v/a.mp4"},
            {"format_id":"hls-473","protocol":"m3u8_native","ext":"mp4","vcodec":"avc1.640028","acodec":"none","width":720,"height":900,"tbr":473,"url":"https://v/b.m3u8"}""",
        )
        assertEquals("http-2176", i.video(1080)!!.selector)
        assertTrue(i.video(1080)!!.plain)
        assertEquals("hls-audio", i.audio()!!.selector)
        assertFalse(i.audio()!!.plain)
    }

    @Test
    fun `portrait video is named by its short side and watermark avoided`() {
        val i = one(
            """{"format_id":"wm","protocol":"https","ext":"mp4","vcodec":"h264","acodec":"aac","width":1080,"height":1920,"tbr":3000,"url":"https://t/w","format_note":"Download video, watermarked","preference":-2},
            {"format_id":"clean","protocol":"https","ext":"mp4","vcodec":"h265","acodec":"aac","width":1080,"height":1920,"tbr":1000,"url":"https://t/c"}""",
        )
        assertEquals(1080, i.qualities.single().res)
        assertEquals("clean", i.video(1080)!!.selector)
    }

    @Test
    fun `protected video is reported not offered`() {
        assertTrue(one("""{"format_id":"1","protocol":"https","ext":"mp4","url":"https://a/b","has_drm":true}""").drm)
    }

    @Test
    fun `playlists and posts with several videos`() {
        val list = parseExtract("""{"_type":"playlist","title":"ق","entries":[{"_type":"url","url":"https://y/1","title":"أ","duration":61.0},{"_type":"url","url":"https://y/2","title":"ب"}]}""") as Extracted.Many
        assertEquals(listOf(0, 0), list.entries.map { it.pick })
        val f = """"formats":[{"format_id":"1","url":"https://a/b","ext":"mp4"}],"webpage_url":"https://x/p""""
        val post = parseExtract("""{"_type":"playlist","title":"","entries":[{"title":"1",$f},{"title":"2",$f}]}""") as Extracted.Many
        assertEquals(listOf(1, 2), post.entries.map { it.pick })
        assertTrue(parseExtract("""{"_type":"playlist","entries":[{"title":"1",$f}]}""") is Extracted.One)
        assertNull(parseExtract("""{"_type":"playlist","entries":[]}"""))
        assertNull(parseExtract(""))
    }

    @Test
    fun `gallery output`() {
        val (album, error) = parseGallery("""[[2,{"category":"twitter"}],[3,"https://pbs.twimg.com/media/A?format=jpg&name=orig",{"content":"نص\nثان","extension":"jpg","filename":"A"}],[3,"https://video.twimg.com/a.mp4?tag=12",{"extension":"mp4","filename":"b"}]]""")
        assertNull(error)
        assertEquals("نص", album!!.title)
        assertEquals(listOf(Kind.IMAGE, Kind.VIDEO), album.pics.map { it.kind })
        assertTrue(album.pics[0].preview!!.endsWith("name=small"))
        val (none, why) = parseGallery("""[[-1,{"error":"AuthRequired","message":"You must be logged in"}]]""")
        assertNull(none)
        assertEquals(Trouble.LOGIN, troubleOf(why!!))
    }

    @Test
    fun `errors map to something the user can act on`() {
        assertEquals(Trouble.BLOCKED, troubleOf("ERROR: [Instagram] X: The webpage request was redirected to the login page. You have exceeded the rate-limit"))
        // النص الكامل كما يصل: يذكر المصادقة وهو ليس محتوى خاصًا.
        assertEquals(Trouble.BLOCKED, troubleOf("ERROR: [youtube] X: Sign in to confirm you’re not a bot. Use --cookies-from-browser or --cookies for the authentication. See https://x"))
        assertEquals(Trouble.LOGIN, troubleOf("ERROR: [youtube] X: Private video. Sign in if you've been granted access"))
        assertEquals(Trouble.BLOCKED, troubleOf("ERROR: [youtube] X: Sign in to confirm you’re not a bot. Use --cookies"))
        assertEquals(Trouble.NETWORK, troubleOf("ERROR: Unable to download webpage: <urlopen error [Errno 7] No address associated with hostname>"))
        assertEquals(Trouble.GONE, troubleOf("ERROR: [youtube] X: Video unavailable"))
        assertEquals(Trouble.UNSUPPORTED, troubleOf("WARNING: use --cookies to log in\nERROR: Unsupported URL: https://a.b"))
        assertEquals(Trouble.UNSUPPORTED, troubleOf("ERROR: [twitter] 1: No video could be found in this tweet"))
        assertEquals(Trouble.DRM, troubleOf("ERROR: This video is DRM protected"))
        assertEquals(Trouble.SPACE, troubleOf("OSError: [Errno 28] No space left on device"))
    }

    @Test
    fun `instagram public embed page`() {
        assertEquals("Ab_1-c", instagramCode("https://www.instagram.com/reel/Ab_1-c/?igsh=x"))
        assertEquals("Ab", instagramCode("https://instagram.com/nasa/p/Ab/"))
        assertNull(instagramCode("https://www.instagram.com/nasa/"))
        val post = """{"gql_data":{"shortcode_media":{"edge_media_to_caption":{"edges":[{"node":{"text":"first\nsecond"}}]},"edge_sidecar_to_children":{"edges":[{"node":{"is_video":false,"display_url":"https://c/1.jpg"}},{"node":{"is_video":true,"display_url":"https://c/2.jpg","video_url":"https://c/2.mp4"}},{"node":{"is_video":true,"display_url":"https://c/3.jpg"}}]}}}}"""
        val html = "<script>x({\"contextJSON\":" + Json.encodeToString(String.serializer(), post) + "})</script>"
        val album = parseInstagramEmbed(html, "Ab")!!
        assertEquals("first", album.title)
        assertEquals(listOf("https://c/1.jpg", "https://c/2.mp4"), album.pics.map { it.url })
        val single = parseInstagramEmbed("""<img class="EmbeddedMediaImage" alt="x" src="https://c/a.jpg?x=1&amp;y=2" />""", "Ab")!!
        assertEquals("https://c/a.jpg?x=1&y=2", single.pics.single().url)
        assertNull(parseInstagramEmbed("<html></html>", "Ab"))
        // صفحة حقيقية يتجاوز فيها النص عشرات آلاف الحروف.
        val long = """{"gql_data":{"shortcode_media":{"display_url":"https://c/1.jpg","pad":"${"x\\\"".repeat(40_000)}"}}}"""
        assertEquals(1, parseInstagramEmbed("\"contextJSON\":" + Json.encodeToString(String.serializer(), long), "Ab")!!.pics.size)
    }

    @Test
    fun `links inside shared text`() {
        assertEquals(listOf("https://youtu.be/abc?si=1"), linksIn("شاهد «هذا» https://youtu.be/abc?si=1."))
        assertEquals(listOf("https://www.instagram.com/p/A/", "https://x.com/a/status/1"), linksIn("www.instagram.com/p/A/ و x.com/a/status/1 و www.instagram.com/p/A/"))
        assertEquals(emptyList<String>(), linksIn("نص بلا رابط me@x.com/ 3.5"))
        assertEquals(listOf("https://a.com/x.com/b"), linksIn("https://a.com/x.com/b"))
    }

    @Test
    fun `routes and sites`() {
        assertEquals(Site.X, Site.of("https://mobile.twitter.com/a"))
        assertEquals(Site.PINTEREST, Site.of("https://www.pinterest.co.uk/pin/1"))
        assertNull(Site.of("https://netflix.com"))
        assertNull(Site.of("https://notx.com/a"))
        assertEquals(Route.IMAGES, routeOf("https://ar.pinterest.com/pin/1"))
        assertEquals(Route.BOTH, routeOf("https://www.instagram.com/p/1"))
        assertEquals(Route.VIDEO, routeOf("https://www.youtube.com/watch?v=1"))
    }

    @Test
    fun `file names`() {
        assertEquals("a b c.mp4", safeName("a/b:c.mp4"))
        assertTrue(safeName("ب".repeat(300)).toByteArray().size <= 180)
        assertEquals("file", safeName("..."))
        assertEquals("تقرير.pdf", nameFrom("https://a.com/d?id=1", "attachment; filename*=UTF-8''%D8%AA%D9%82%D8%B1%D9%8A%D8%B1.pdf", "application/pdf"))
        assertEquals("تقرير.pdf", nameFrom("https://a.com/d", "attachment; filename=\"" + String("تقرير.pdf".toByteArray(), Charsets.ISO_8859_1) + "\"", null))
        assertEquals("clip.mp4", nameFrom("https://a.com/v/clip?x=1", null, "video/mp4"))
        assertEquals("passwd", nameFrom("https://a.com/d", "attachment; filename=\"../../etc/passwd\"", null))
        assertEquals("a+b.zip", nameFrom("https://a.com/a+b.zip", null, "application/octet-stream"))
        assertEquals(Kind.IMAGE, kindOf("JPG"))
    }

    @Test
    fun `page scan finds shared media`() {
        val a = scanPage("""<title>x</title><meta property="og:title" content="A &amp; B"><meta content='/i/cover.jpg?w=1&amp;h=2' property='og:image'><video><source src="v.mp4"></video><img src="data:image/png;base64,xx"><img width=20 src="s.png"><a href="/f/book.pdf">b</a>""", "https://a.com/p/1")!!
        assertEquals("A & B", a.title)
        assertEquals(listOf("https://a.com/p/v.mp4", "https://a.com/f/book.pdf", "https://a.com/i/cover.jpg?w=1&h=2"), a.pics.map { it.url })
        assertTrue(a.direct)
        assertNull(scanPage("<p>لا شيء</p>", "https://a.com"))
    }

    @Test
    fun `smaller size picks a newer codec at the same resolution`() {
        val i = one(
            youtube.trimEnd() + """,{"format_id":"398","ext":"mp4","protocol":"https","url":"https://x/8","vcodec":"av01.0.05M.08","acodec":"none","width":1280,"height":720,"tbr":500,"filesize":4000},
            {"format_id":"398-hdr","ext":"mp4","protocol":"https","url":"https://x/9","vcodec":"av01.0.05M.10","acodec":"none","width":1280,"height":720,"tbr":300,"filesize":2000,"dynamic_range":"HDR10"}""",
        )
        assertEquals("136+140", i.video(720)!!.selector)
        assertEquals("398+140", i.video(720, setOf(Codec.H264, Codec.VP9, Codec.AV1))!!.selector)
        assertEquals("136+140", i.video(720, setOf(Codec.H264, Codec.VP9))!!.selector)
        assertEquals("18", i.video(360, setOf(Codec.AV1))!!.selector)
        assertEquals(5000L, i.qualities(setOf(Codec.AV1)).first { it.res == 720 }.size)
    }

    @Test
    fun `only certain single videos download before analysis`() {
        listOf("https://youtu.be/dQw4w9WgXcQ", "https://www.youtube.com/watch?app=desktop&v=abc", "https://youtube.com/shorts/x", "https://www.tiktok.com/@a/video/1", "https://www.instagram.com/reel/A/", "https://fb.watch/x/")
            .forEach { assertTrue(it, isSingleVideo(it)) }
        listOf("https://www.youtube.com/@nasa", "https://youtube.com/playlist?list=1", "https://youtube.com/watch?v=a&list=b", "https://www.instagram.com/p/A/", "https://x.com/a/status/1", "https://a.com/file.zip")
            .forEach { assertFalse(it, isSingleVideo(it)) }
    }

    @Test
    fun `compression bitrate stays under the source`() {
        assertEquals(1_500_000, targetBitrate(720, 100_000_000, 100.0))
        assertEquals(800_000, targetBitrate(480, 0, 0.0))
        // أصل ضعيف أصلًا: نأخذ 70% منه لا الرقم المعتاد.
        assertEquals(610_400, targetBitrate(720, 12_500_000, 100.0))
        assertEquals(100_000, targetBitrate(360, 1_000, 100.0))
    }

    @Test
    fun `accounts and channels are told apart from single posts`() {
        assertEquals(Profile.Instagram("nasa"), profileOf("https://www.instagram.com/nasa/?hl=ar"))
        assertEquals(Profile.X("NASA"), profileOf("https://mobile.twitter.com/NASA/media"))
        assertEquals(Profile.Telegram("telegram"), profileOf("https://t.me/s/telegram"))
        assertEquals(Profile.Telegram("telegram", 300), profileOf("https://t.me/telegram/300"))
        listOf("https://www.instagram.com/p/abc/", "https://instagram.com/stories/a/1", "https://x.com/NASA/status/1", "https://x.com/home", "https://t.me/+AbCdEf", "https://t.me/joinchat/x", "https://youtube.com/@a")
            .forEach { assertNull(it, profileOf(it)) }
        assertEquals("https://www.youtube.com/@nasa/videos", channelVideos("https://www.youtube.com/@nasa?si=x"))
        assertEquals("https://youtube.com/channel/UC1/videos", channelVideos("https://youtube.com/channel/UC1/"))
        assertEquals("https://youtube.com/@nasa/shorts", channelVideos("https://youtube.com/@nasa/shorts"))
        assertEquals("123", facebookSetId("https://www.facebook.com/a/posts/123?x=1"))
        assertEquals("9", facebookSetId("https://facebook.com/photo/?fbid=1&set=pcb.9"))
        assertTrue(isFacebookPost("https://www.facebook.com/share/p/abc/"))
        assertFalse(isFacebookPost("https://www.facebook.com/watch/?v=1"))
        assertTrue(isFacebookPost("https://www.facebook.com/share/1AbCdEf/"))
        assertFalse(isFacebookPost("https://www.facebook.com/share/r/1AbCdEf/"))
        assertEquals("1770093737821382", facebookPhotoId("https://www.facebook.com/natgeo/photos/a.1/1770093737821382/"))
        val page = """<script type="application/json">{"node_v2":{"attachments":[{"styles":{"attachment":{"all_subattachments":{"count":3,"nodes":[{"media":{"__typename":"Photo","id":"1","image":{"uri":"https://f/s.jpg"},"viewer_image":{"uri":"https://f/b.jpg"}}}]}}}}]},"mediaset_token":"pcb.77"}</script>
            <script type="application/json">{"node_v2":{"attachments":[{"styles":{"attachment":{"media":{"__typename":"Photo","id":"9","photo_image":{"uri":"https://f/other.jpg"}}}}}]}}</script>"""
        val post = parseFacebookPost(page)!!
        assertEquals(listOf("https://f/b.jpg"), post.media.map { it.url })
        assertEquals(3, post.total)
        assertEquals("77", post.set)
        assertEquals("https://www.facebook.com/aljazeera/posts/177", parseFacebookEmbed("""<a href="https://www.facebook.com/aljazeera/posts/177?ref=embed">"""))
    }

    @Test
    fun `public pages give every file of a post`() {
        val post = parseInstagramPost(
            """<script type="application/json" data-x>{"a":[{"xig_polaris_media":{"if_not_gated_logged_out":{"caption":{"text":"أول سطر\nثان"},"display_uri":"https://c/t.jpg","carousel_media":[
            {"image_versions2":{"candidates":[{"url":"https://c/1.jpg"}]}},{"image_versions2":{"candidates":[{"url":"https://c/2.jpg"}]},"video_versions":[{"url":"https://c/2.mp4"}]}]}}}]}</script>""",
            "abc",
        )!!
        assertEquals("أول سطر", post.title)
        assertEquals(listOf("https://c/1.jpg", "https://c/2.mp4"), post.media.map { it.url })
        assertEquals(listOf(false, true), post.media.map { it.video })

        val (tg, older) = parseTelegram(
            """<a data-before="5"></a><div class="tgme_widget_message_wrap"><div data-post="ch/7"><a class="tgme_widget_message_photo_wrap x" style="width:1px;background-image:url('https://c/a.jpg')"></a></div></div>
            <div class="tgme_widget_message_wrap"><div data-post="ch/8"><video src="https://c/v.mp4?t=1&amp;u=2" class="x"></video><div class="tgme_widget_message_text js">مرحبا<br/>بكم</div></div></div>
            <div class="tgme_widget_message_wrap"><div data-post="ch/9">نص فقط</div></div>""",
        )
        assertEquals(listOf("https://t.me/ch/8", "https://t.me/ch/7"), tg.map { it.url })
        assertEquals("https://c/v.mp4?t=1&u=2", tg[0].media.single().url)
        assertEquals("مرحبا", tg[0].title)
        assertEquals(5L, older)

        val (tweets, cursor) = parseFxTwitter("""{"results":[{"url":"https://x.com/a/status/1","text":"t","media":{"photos":[{"url":"https://p/1.jpg?name=orig"}]}},{"url":"https://x.com/a/status/2","text":"no media"}],"cursor":{"bottom":"next"}}""")
        assertEquals("https://p/1.jpg?name=small", tweets.single().thumb)
        assertEquals("next", cursor)

        assertEquals(listOf("11" to "https://f/11.jpg"), parseFacebookSet("""<script type="application/json">{"x":{"album":{"media":{"edges":[{"node":{"id":"11","image":{"uri":"https://f/11.jpg"}}}]}}}}</script>"""))
        assertEquals("https://f/big.jpg", parseFacebookPhoto("""<script type="application/json">{"a":{"id":"11","image":{"uri":"https://f/small.jpg","width":100}},"b":{"id":"11","viewer_image":{"uri":"https://f/big.jpg","width":1080}}}</script>""", "11"))
    }

    @Test
    fun `download hours cross midnight`() {
        val s = Settings(hours = true, fromHour = 23, toHour = 6)
        assertTrue(s.openAt(LocalTime.of(23, 30)))
        assertTrue(s.openAt(LocalTime.of(2, 0)))
        assertFalse(s.openAt(LocalTime.of(6, 0)))
        assertFalse(s.openAt(LocalTime.of(12, 0)))
        assertEquals(661, s.minutesToChange(LocalTime.of(12, 0)))
        assertEquals(241, s.minutesToChange(LocalTime.of(2, 0)))
        assertEquals(421, s.minutesToChange(LocalTime.of(23, 0)))
        assertTrue(Settings().openAt(LocalTime.NOON))
    }

    @Test
    fun `saved items survive new fields`() {
        val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        val item = Item(1, "u", "t", Kind.VIDEO, Plan.Media(720, sub = "ar"))
        val text = json.encodeToString(Item.serializer(), item)
        assertEquals(item, json.decodeFromString(Item.serializer(), text))
        assertEquals(item, json.decodeFromString(Item.serializer(), text.dropLast(1) + ""","later":5}"""))
    }

    @Test
    fun versions() {
        assertTrue(compareVersions("2026.12.12", "2026.9.30") > 0)
        assertEquals(0, compareVersions("1.2", "1.2.0"))
    }
}
