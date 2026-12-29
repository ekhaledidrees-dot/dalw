// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import com.khaled.dalw.core.megaLink
import com.khaled.dalw.data.Mega
import com.khaled.dalw.data.Quota
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** خادم وهمي يرد كما ترد واجهة ميغا. */
class MegaFolderTest {
    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    private val folderKey = ByteArray(16) { (it + 1).toByte() }
    private val fileKey = ByteArray(32) { (it * 7).toByte() }

    private fun encryptedName(name: String): String {
        val aes = ByteArray(16) { (fileKey[it].toInt() xor fileKey[it + 16].toInt()).toByte() }
        val json = "MEGA{\"n\":\"$name\"}".toByteArray()
        val padded = json.copyOf((json.size + 15) / 16 * 16)
        return b64(Cipher.getInstance("AES/CBC/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(aes, "AES"), IvParameterSpec(ByteArray(16))) }.doFinal(padded))
    }

    private fun server(reply: String, block: (Mega) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/cs") { x ->
            val body = reply.toByteArray()
            x.sendResponseHeaders(200, body.size.toLong())
            x.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            block(Mega(OkHttpClient(), "http://127.0.0.1:${server.address.port}/cs"))
        } finally {
            server.stop(0)
        }
    }

    @Test fun listsFolderFilesAndPicksTheRightKey() {
        val wrapped = b64(Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(folderKey, "AES")) }.doFinal(fileKey))
        val other = b64(ByteArray(32) { 9 })
        val reply = """[{"f":[{"t":1,"h":"root"},{"t":0,"h":"n1","s":1234,"k":"x:$other/root:$wrapped","a":"${encryptedName("كتاب.pdf")}"}]}]"""
        server(reply) { mega ->
            val files = runBlocking { mega.list(megaLink("https://mega.nz/folder/root#${b64(folderKey)}")!!) }
            assertEquals("كتاب.pdf", files.single().name)
            assertEquals(1234L, files.single().size)
            assertEquals("n1", files.single().id)
        }
    }

    @Test fun quotaIsReportedNotBypassed() {
        server("[-17]") { mega ->
            val e = assertThrows(Quota::class.java) { runBlocking { mega.list(megaLink("https://mega.nz/folder/root#${b64(folderKey)}")!!) } }
            assertEquals(3600L, e.seconds)
        }
    }
}
