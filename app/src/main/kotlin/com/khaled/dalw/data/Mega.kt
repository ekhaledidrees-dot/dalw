// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import com.khaled.dalw.core.MegaCrypto
import com.khaled.dalw.core.MegaLink
import com.khaled.dalw.core.Part
import com.khaled.dalw.core.Trouble
import com.khaled.dalw.core.arr
import com.khaled.dalw.core.lenient
import com.khaled.dalw.core.str
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** انتهت حصة التنزيل المجانية: ننتظرها ولا نلتف عليها. */
class Quota(val seconds: Long) : IOException("quota")

class MegaFile(val name: String, val size: Long, val url: String, val key: ByteArray)

/** واجهة ميغا للروابط العامة، بلا حساب. */
class Mega(private val http: OkHttpClient, private val api: String = "https://g.api.mega.co.nz/cs") {
    private val sequence = AtomicLong(System.currentTimeMillis() % 1_000_000)

    private suspend fun call(request: String, folder: String?): JsonObject {
        repeat(4) { attempt ->
            val url = api.toHttpUrl().newBuilder().addQueryParameter("id", "${sequence.incrementAndGet()}")
            folder?.let { url.addQueryParameter("n", it) }
            val reply = withContext(Dispatchers.IO) {
                http.newCall(Request.Builder().url(url.build()).post("[$request]".toRequestBody("application/json".toMediaType())).build()).execute().use { r ->
                    if (r.code == 509) throw Quota(r.header("X-MEGA-Time-Left")?.toLongOrNull() ?: 3600)
                    if (!r.isSuccessful) throw Failed(Trouble.BLOCKED, "mega ${r.code}")
                    r.body.string()
                }
            }
            val root: JsonElement = lenient.parseToJsonElement(reply)
            val first = (root as? kotlinx.serialization.json.JsonArray)?.firstOrNull() ?: root
            if (first is JsonObject && first["e"] == null) return first
            val code = ((first as? JsonObject)?.get("e") ?: first as? JsonPrimitive).let { (it as? JsonPrimitive)?.contentOrNull?.toIntOrNull() }
            when (code) {
                -3, -18 -> delay(1500L shl attempt)
                -17 -> throw Quota(3600)
                -4 -> throw Quota(600)
                -9, -11, -16, -8, -2 -> throw Failed(Trouble.GONE, "mega $code")
                else -> throw Failed(Trouble.UNKNOWN, "mega ${reply.take(200)}")
            }
        }
        throw Failed(Trouble.NETWORK, "mega busy")
    }

    private fun name(attributes: String?, key: ByteArray): String {
        val json = attributes?.let { MegaCrypto.attributes(MegaCrypto.decode(it), key) } ?: throw Failed(Trouble.UNSUPPORTED, "mega key")
        // قد يلي الأقواسَ حشو؛ نقرأ حتى آخر قوس.
        return lenient.parseToJsonElement(json.substring(0, json.lastIndexOf('}') + 1)).let { (it as JsonObject).str("n") } ?: "mega"
    }

    /** ملف واحد: اسمه وحجمه ورابط بياناته المشفرة. [node] حين يكون داخل مجلد. */
    suspend fun file(link: MegaLink, node: String): MegaFile = withContext(Dispatchers.Default) { open(link, node) }

    private suspend fun open(link: MegaLink, node: String): MegaFile {
        val key: ByteArray
        val name: String?
        val reply: JsonObject
        if (link.folder) {
            val entry = nodes(link).firstOrNull { it.handle == node } ?: throw Failed(Trouble.GONE, "mega node")
            key = entry.key
            name = entry.name
            reply = call("""{"a":"g","g":1,"ssl":2,"n":"${entry.handle}"}""", link.id)
        } else {
            key = MegaCrypto.decode(link.key)
            if (key.size != 32) throw Failed(Trouble.UNSUPPORTED, "mega key")
            reply = call("""{"a":"g","g":1,"ssl":2,"p":"${link.id}"}""", null)
            name = null
        }
        val url = reply.str("g") ?: throw Failed(Trouble.GONE, "mega no url")
        return MegaFile(name ?: name(reply.str("at"), key), reply.str("s")?.toLongOrNull() ?: throw Failed(Trouble.UNKNOWN, "mega size"), url, key)
    }

    private class Node(val handle: String, val name: String, val size: Long, val key: ByteArray)

    private suspend fun nodes(link: MegaLink): List<Node> {
        val folderKey = MegaCrypto.decode(link.key)
        if (folderKey.size != 16) throw Failed(Trouble.UNSUPPORTED, "mega key")
        return call("""{"a":"f","c":1,"r":1,"ca":1}""", link.id).arr("f").orEmpty().mapNotNull { it as? JsonObject }.filter { it.str("t") == "0" }.mapNotNull { n ->
            val handle = n.str("h") ?: return@mapNotNull null
            // قد يحمل العنصر أكثر من مفتاح؛ الصحيح هو الذي يفك اسمه.
            n.str("k")?.split('/')?.firstNotNullOfOrNull { pair ->
                runCatching {
                    val key = MegaCrypto.unwrap(MegaCrypto.decode(pair.substringAfter(':')), folderKey)
                    if (key.size != 32) null else Node(handle, name(n.str("a"), key), n.str("s")?.toLongOrNull() ?: 0, key)
                }.getOrNull()
            }
        }
    }

    /** ملفات المجلد، أو الملف الوحيد. */
    suspend fun list(link: MegaLink): List<Part> = if (link.folder) {
        // مجلد كبير يعني آلاف المفاتيح: ليس على خيط الواجهة.
        withContext(Dispatchers.Default) { nodes(link) }.filter { link.only == null || it.handle == link.only }.sortedBy { it.name }.mapIndexed { i, n -> Part(i + 1, n.name, n.size, n.handle) }
    } else {
        file(link, "").let { listOf(Part(1, it.name, it.size)) }
    }
}
