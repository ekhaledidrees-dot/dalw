// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi

const val ACTION_PASTE = "com.khaled.dalw.PASTE"

/** بلاطة الإعدادات السريعة: تفتح نافذة التنزيل على الرابط المنسوخ. */
@RequiresApi(24)
class PasteTile : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            updateTile()
        }
    }

    // الفرع القديم لأندرويد 13 فأقل؛ الأحدث يأخذ PendingIntent.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        val open = Intent(this, ShareActivity::class.java).setAction(ACTION_PASTE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(open)
        }
    }
}
