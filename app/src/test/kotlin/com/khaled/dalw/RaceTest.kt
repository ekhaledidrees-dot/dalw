// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import com.khaled.dalw.core.Shared
import com.khaled.dalw.core.brokenIpv6
import com.khaled.dalw.core.hedge
import com.khaled.dalw.data.Analyzer
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RaceTest {
    @Test
    fun slowFirstDoesNotBlockTheSecond() = runBlocking {
        var cancelled = false
        val won = hedge<Int>(3, stagger = 50, patience = 50, good = { true }, rank = { it }) { i ->
            if (i == 0) {
                try {
                    delay(10_000)
                } finally {
                    cancelled = true
                }
            }
            i
        }
        assertEquals(1, won?.first)
        assertTrue(cancelled)
    }

    @Test
    fun failureStartsTheNextAtOnce() = runBlocking {
        val started = System.currentTimeMillis()
        val won = hedge<Int>(4, stagger = 10_000, patience = 10, good = { true }, rank = { it }) { i -> if (i < 3) null else i }
        assertEquals(3, won?.first)
        assertTrue(System.currentTimeMillis() - started < 2_000)
    }

    @Test
    fun poorResultWaitsBrieflyForABetterOne() = runBlocking {
        val won = hedge<Int>(3, stagger = 20, patience = 500, good = { it >= 720 }, rank = { it }) { i ->
            delay(if (i == 0) 100 else 10)
            if (i == 0) 1080 else 360
        }
        assertEquals(1080, won?.second)
    }

    @Test
    fun poorResultIsKeptWhenNothingBetterComes() = runBlocking {
        val won = hedge<Int>(2, stagger = 20, patience = 50, good = { it >= 720 }, rank = { it }) { i ->
            if (i == 0) delay(10_000)
            360
        }
        assertEquals(360, won?.second)
    }

    @Test
    fun aLonePoorResultGetsOneMoreTry() = runBlocking {
        val runs = AtomicInteger()
        val won = hedge<Int>(4, stagger = 10_000, patience = 500, good = { it > 360 }, rank = { it }) { i ->
            runs.incrementAndGet()
            if (i == 0) 360 else 1080
        }
        assertEquals(1080, won?.second)
        assertEquals(2, runs.get())
    }

    @Test
    fun allFailingGivesNothingAndStopIsRespected() = runBlocking {
        val runs = AtomicInteger()
        assertNull(hedge<Int>(4, 10, 10, { true }, { it }, stop = { runs.get() >= 2 }) { runs.incrementAndGet(); null })
        assertEquals(2, runs.get())
    }

    @Test
    fun aSecondCallerJoinsTheSameWork() = runBlocking {
        val shared = Shared<Int>(CoroutineScope(SupervisorJob() + Dispatchers.Default), grace = 500)
        val runs = AtomicInteger()
        val work: suspend () -> Int = { delay(200); runs.incrementAndGet() }
        val first = async { shared.get("a", work) }
        delay(50)
        // النافذة تُغلق ثم يطلب التنزيلُ الفيديو نفسه.
        first.cancelAndJoin()
        assertEquals(1, shared.get("a", work))
        assertEquals(1, runs.get())
    }

    @Test
    fun abandonedWorkIsCancelled() = runBlocking {
        val shared = Shared<Int>(CoroutineScope(SupervisorJob() + Dispatchers.Default), grace = 50)
        var cancelled = false
        val first = async {
            shared.get("a") {
                try {
                    delay(10_000)
                    1
                } finally {
                    cancelled = true
                }
            }
        }
        delay(50)
        first.cancelAndJoin()
        delay(300)
        assertTrue(cancelled)
        assertEquals(2, shared.get("a") { 2 })
    }

    @Test
    fun ipv6IsDroppedOnlyWhenItFailsAndIpv4Works() {
        val four = InetAddress.getByName("192.0.2.1")
        val six = InetAddress.getByName("2001:db8::1")
        assertTrue(brokenIpv6(listOf(six, four)) { it == four })
        assertFalse(brokenIpv6(listOf(six, four)) { true })
        assertFalse(brokenIpv6(listOf(six, four)) { false })
        assertFalse(brokenIpv6(listOf(six)) { false })
        assertFalse(brokenIpv6(listOf(four)) { false })
    }

    @Test
    fun clientOrderPrefersWhatWorkedLast() {
        assertEquals("visionos", Analyzer.clientOrder(false, null).first())
        assertEquals("web_embedded,mweb", Analyzer.clientOrder(true, null)[1])
        assertEquals(listOf("android_vr,tv_simply", "visionos", "web_embedded,mweb", ""), Analyzer.clientOrder(true, "android_vr,tv_simply"))
    }
}
