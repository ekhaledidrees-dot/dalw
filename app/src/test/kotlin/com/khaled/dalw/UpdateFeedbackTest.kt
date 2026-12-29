// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import com.khaled.dalw.data.RELEASES
import com.khaled.dalw.data.newerRelease
import com.khaled.dalw.data.scrub
import com.khaled.dalw.data.suggestDue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateFeedbackTest {
    private fun latest(code: Int, url: String = RELEASES + "a.apk") =
        """{"code":$code,"name":"9.9","notes":"n","files":{"arm64-v8a":{"url":"$url","sha256":"AB"}}}"""

    @Test fun onlyNewerFromOurRepository() {
        val abis = listOf("arm64-v8a", "armeabi-v7a")
        assertEquals("ab", newerRelease(latest(9), 8, abis)?.sha256)
        assertNull(newerRelease(latest(8), 8, abis))
        assertNull(newerRelease(latest(9, "https://example.com/a.apk"), 8, abis))
        assertNull(newerRelease(latest(9, RELEASES + "../x.apk"), 8, abis))
        assertNull(newerRelease(latest(9), 8, listOf("x86")))
        assertNull(newerRelease("not json", 8, abis))
    }

    @Test fun reportsCarryNoLinksPathsOrIds() {
        val out = scrub("ERROR: [youtube] dQw4w9WgXcQ: blocked https://youtu.be/dQw4w9WgXcQ?x=1\nopen failed /storage/emulated/0/Download/Dalw/My secret video.mp4")
        assertFalse("dQw4w9WgXcQ" in out)
        assertFalse("secret" in out)
        assertTrue("[youtube]" in out && "blocked" in out)
    }

    @Test fun suggestionsEveryTwoWeeks() {
        val day = 24 * 3600_000L
        assertFalse(suggestDue(1, 0, 0, 13 * day))
        assertTrue(suggestDue(1, 0, 0, 14 * day))
        assertFalse(suggestDue(0, 0, 0, 30 * day))
        assertFalse(suggestDue(1, 0, 30 * day, 30 * day))
    }
}
