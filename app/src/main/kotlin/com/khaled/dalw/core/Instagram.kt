// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private val POST = Regex("instagram\\.com/(?:[^/?#]+/)?(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)")
private val PHOTO = Regex("<img\\s[^>]*class=\"EmbeddedMediaImage\"[^>]*?\\ssrc=\"([^\"]+)\"")

/** رمز المنشور من رابطه، أو null إن لم يكن رابط منشور إنستغرام. */
fun instagramCode(url: String): String? = POST.find(url)?.groupValues?.get(1)

/** النص المقتبس بعد contextJSON. يُقرأ حرفًا حرفًا: التعبير النمطي يفيض المكدس على نص بهذا الطول. */
private fun context(html: String): String? {
    val key = "\"contextJSON\":\""
    val start = html.indexOf(key).takeIf { it >= 0 }?.let { it + key.length - 1 } ?: return null
    var i = start + 1
    while (i < html.length) {
        when (html[i]) {
            '\\' -> i++
            '"' -> return html.substring(start, i + 1)
        }
        i++
    }
    return null
}

/** صفحة تضمين الحساب: آخر ستة منشورات. احتياط حين ترفض صفحة الحساب. */
fun parseInstagramProfileEmbed(html: String): List<Post> {
    val root = context(html)?.let { quoted ->
        runCatching { lenient.parseToJsonElement((lenient.parseToJsonElement(quoted) as JsonPrimitive).contentOrNull!!) as JsonObject }.getOrNull()
    } ?: return emptyList()
    return root.obj("context")?.arr("graphql_media")?.mapNotNull {
        val post = (it as? JsonObject)?.obj("shortcode_media") ?: return@mapNotNull null
        val code = post.str("shortcode") ?: return@mapNotNull null
        val caption = (post.obj("edge_media_to_caption")?.arr("edges")?.firstOrNull() as? JsonObject)?.obj("node")?.str("text")
        Post("https://www.instagram.com/p/$code/", caption?.trim()?.lineSequence()?.first()?.take(80)?.ifBlank { null } ?: code, post.str("display_url"))
    }.orEmpty()
}

/** صفحة التضمين العامة: بيانات المنشور كاملة داخل نص JSON، أو صورة واحدة إن غابت. */
fun parseInstagramEmbed(html: String, code: String): Album? {
    val post = context(html)?.let { quoted ->
        runCatching {
            val text = (lenient.parseToJsonElement(quoted) as JsonPrimitive).contentOrNull!!
            val root = lenient.parseToJsonElement(text) as JsonObject
            (root.obj("gql_data") ?: root).obj("shortcode_media")
        }.getOrNull()
    }
    if (post == null) {
        val src = PHOTO.find(html)?.groupValues?.get(1)?.replace("&amp;", "&") ?: return null
        return Album("", listOf(Pic(src, "instagram_$code", "jpg", src, 1)), true)
    }
    val nodes = post.obj("edge_sidecar_to_children")?.arr("edges")?.mapNotNull { (it as? JsonObject)?.obj("node") } ?: listOf(post)
    val pics = nodes.mapIndexedNotNull { i, n ->
        val video = n.str("is_video") == "true"
        val photo = n.str("display_url")
        // فيديو بلا رابط لا نعرض صورته مكانه.
        val url = (if (video) n.str("video_url") else photo) ?: return@mapIndexedNotNull null
        Pic(url, "instagram_${code}_${i + 1}", if (video) "mp4" else "jpg", photo, i + 1)
    }
    val caption = (post.obj("edge_media_to_caption")?.arr("edges")?.firstOrNull() as? JsonObject)?.obj("node")?.str("text")
    return if (pics.isEmpty()) null else Album(caption?.trim()?.lineSequence()?.first()?.take(120).orEmpty(), pics, true)
}
