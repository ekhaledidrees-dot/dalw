// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.core

/** معدل الفيديو المطلوب بالبت في الثانية. لا يتجاوز 70% من معدل الأصل، فيخرج الملف أصغر دائمًا تقريبًا. */
fun targetBitrate(res: Int, sourceBytes: Long, seconds: Double): Int {
    val wanted = when {
        res >= 720 -> 1_500_000
        res >= 480 -> 800_000
        else -> 450_000
    }
    if (sourceBytes <= 0 || seconds <= 0) return wanted
    val source = sourceBytes * 8 / seconds - 128_000
    return minOf(wanted.toDouble(), maxOf(source * 0.7, 100_000.0)).toInt()
}
