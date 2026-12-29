// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.core

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * يجرّب المحاولات بالترتيب دون أن ينتظر البطيئة: التالية تبدأ بعد [stagger] أو فور فشل ما قبلها،
 * ولا يعمل أكثر من [parallel] معًا. أول نتيجة [good] تُنهي الباقي، والأقل جودة تنتظر غيرها [patience] فقط.
 * [run] يعيد null عند الفشل، و[stop] يمنع بدء محاولات جديدة.
 */
suspend fun <T : Any> hedge(
    count: Int,
    stagger: Long,
    patience: Long,
    good: (T) -> Boolean,
    rank: (T) -> Int,
    stop: () -> Boolean = { false },
    parallel: Int = 2,
    run: suspend (Int) -> T?,
): Pair<Int, T>? = coroutineScope {
    val results = Channel<Pair<Int, T?>>(Channel.UNLIMITED)
    var next = 0
    var running = 0
    var best: Pair<Int, T>? = null
    var upgraded = false
    fun start() {
        val i = next++
        running++
        launch { results.send(i to run(i)) }
    }
    if (count > 0) start()
    while (running > 0) {
        val more = next < count && running < parallel && !stop()
        val wait = if (best != null) patience else if (more) stagger else null
        val got = if (wait == null) results.receive() else withTimeoutOrNull(wait) { results.receive() }
        if (got == null) {
            if (best != null) break
            start()
            continue
        }
        running--
        val (i, value) = got
        if (value != null) {
            if (best.let { it == null || rank(value) > rank(it.second) }) best = i to value
            if (good(value)) break
            // نتيجة ضعيفة ولا أحد يعمل: محاولة واحدة أخرى علّها أجود.
            if (running == 0 && !upgraded && next < count && !stop()) {
                upgraded = true
                start()
            }
        } else if (best == null && next < count && !stop()) {
            start()
        }
    }
    coroutineContext.cancelChildren()
    best
}

/**
 * طلبان للشيء نفسه عملٌ واحد. وإن ترك الجميع الانتظار يُلغى بعد [grace]،
 * فضغط «نزّل فورًا» أثناء الفحص يكمل الفحص نفسه ولا يبدؤه من الصفر.
 */
class Shared<T>(private val scope: CoroutineScope, private val grace: Long) {
    private class Flight<T>(val task: Deferred<T>) {
        var waiters = 0
    }

    private val flights = HashMap<String, Flight<T>>()

    suspend fun get(key: String, block: suspend () -> T): T {
        val flight = synchronized(flights) {
            (flights[key]?.takeIf { it.task.isActive } ?: Flight(scope.async { block() }).also { flights[key] = it }).also { it.waiters++ }
        }
        try {
            return flight.task.await()
        } finally {
            if (synchronized(flights) { --flight.waiters == 0 }) {
                scope.launch {
                    if (!flight.task.isCompleted) delay(grace)
                    synchronized(flights) {
                        if (flight.waiters == 0) {
                            flight.task.cancel()
                            if (flights[key] === flight) flights.remove(key)
                        }
                    }
                }
            }
        }
    }
}

/** شبكة تعلن IPv6 ولا توصله (شائع مع VPN): بايثون ينتظر كل عنوان حتى المهلة قبل أن يجرب IPv4. */
fun brokenIpv6(addresses: List<InetAddress>, reaches: (InetAddress) -> Boolean): Boolean {
    val six = addresses.firstOrNull { it is Inet6Address } ?: return false
    val four = addresses.firstOrNull { it is Inet4Address } ?: return false
    return !reaches(six) && reaches(four)
}
