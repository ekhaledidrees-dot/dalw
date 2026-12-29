// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import com.khaled.dalw.core.brokenIpv6
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** هل نلزم IPv4 على الشبكة الحالية؟ يُفحص مرة لكل شبكة. */
class Route4(
    /** نفق VPN بلا عنوان IPv6: الجواب معروف دون فحص، والفحص نفسه يستغرق ثواني على الأنفاق البطيئة. */
    private val onlyFour: () -> Boolean = { false },
) {
    private val gate = Mutex()

    @Volatile
    var forced: Boolean? = null
        private set

    @Volatile
    private var network = 0

    fun reset() {
        network++
        forced = null
    }

    suspend fun check(): Boolean = forced ?: if (onlyFour()) true.also { forced = it } else gate.withLock {
        forced ?: withContext(Dispatchers.IO) {
            val asked = network
            val answer = try {
                brokenIpv6(InetAddress.getAllByName(HOST).toList(), ::reaches)
            } catch (_: IOException) {
                return@withContext false
            }
            // تبدلت الشبكة أثناء الفحص: الجواب لا يخصها.
            if (asked == network) forced = answer
            answer
        }
    }

    /** مصافحة TLS لا اتصال TCP وحده: بعض الأنفاق تفتح الاتصال ثم تبتلع البيانات. */
    private fun reaches(address: InetAddress): Boolean = try {
        val limit = if (address is Inet6Address) 2_500 else 8_000
        Socket().use { plain ->
            plain.connect(InetSocketAddress(address, 443), limit)
            plain.soTimeout = limit
            ((SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, HOST, 443, true) as SSLSocket).use { it.startHandshake() }
        }
        true
    } catch (_: IOException) {
        false
    }

    private companion object {
        const val HOST = "www.youtube.com"
    }
}
