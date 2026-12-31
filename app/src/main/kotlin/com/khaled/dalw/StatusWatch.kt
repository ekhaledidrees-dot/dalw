// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import com.khaled.dalw.data.Statuses
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * المستخدم في واتساب: نأخذ كل حالة لحظة نزولها، ويقول الإشعار كم جاء.
 * يبدأ حين يترك شاشة الحالات، ويقف وحده بعد مدة بلا جديد أو حين يعود.
 */
class StatusWatch : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var going = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        channel(this)
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        val allowed = runCatching { ServiceCompat.startForeground(this, ID, notice(0, null), type) }.isSuccess
        if (!allowed || intent == null || intent.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!going) {
            going = true
            scope.launch { watch() }
        }
        return START_NOT_STICKY
    }

    private suspend fun watch() {
        val power = getSystemService<PowerManager>()
        val before = Statuses.list(this).items.also { dalw.statuses.take(it) }.map { it.name }.toSet()
        val fresh = HashSet<String>()
        var last = SystemClock.elapsedRealtime()
        var round = 0
        var parts = emptyMap<String, Int>()
        var shown: Int? = null
        while (SystemClock.elapsedRealtime() - last < QUIET) {
            if (power?.isInteractive == false) {
                delay(5000)
                continue
            }
            val now = Statuses.list(this, quick = round++ % 10 != 0).items
            dalw.statuses.take(now)
            val more = now.filter { it.part == 100 }.map { it.name }.filter { it !in before }
            // الفيديو الذي يكبر الآن هو الذي يشاهده.
            val growing = now.filter { it.part < 100 && it.part > (parts[it.name] ?: it.part) }.maxOfOrNull { it.part }
            parts = now.filter { it.part < 100 }.associate { it.name to it.part }
            val added = fresh.addAll(more)
            if (added || (growing != null && growing != shown)) {
                last = SystemClock.elapsedRealtime()
                shown = if (added) null else growing
                getSystemService<NotificationManager>()?.notify(ID, notice(fresh.size, shown))
            }
            delay(700)
        }
        stopSelf()
    }

    private fun notice(count: Int, part: Int?): Notification {
        val open = PendingIntent.getActivity(this, 2, MainActivity.statuses(this), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 3, Intent(this, StatusWatch::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setColor(ContextCompat.getColor(this, R.color.brand))
            .setContentTitle(if (count == 0) getString(R.string.status_watching) else getString(R.string.status_found, "$count"))
            .setContentText(part?.let { getString(R.string.status_coming, "$it") })
            .setProgress(if (part == null) 0 else 100, part ?: 0, false)
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(R.drawable.ic_close, getString(R.string.status_stop), stop)
            .build()
    }

    override fun onDestroy() {
        on = false
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        @Volatile private var on = false
        private const val ID = 4
        private const val CHANNEL = "statuses"
        private const val STOP = "stop"

        /** بلا جديد عشرين دقيقة: انتهى من الحالات. */
        private const val QUIET = 20L * 60_000

        fun start(context: Context) {
            if (on) return
            on = runCatching { ContextCompat.startForegroundService(context, Intent(context, StatusWatch::class.java).setAction("watch")) }.isSuccess
        }

        fun stop(context: Context) {
            if (!on) return
            on = false
            // بأمر لا بإيقاف مباشر: أندرويد يُسقط التطبيق إن أُوقفت الخدمة قبل أن تعرض إشعارها.
            runCatching { context.startService(Intent(context, StatusWatch::class.java).setAction(STOP)) }
        }

        private fun channel(context: Context) = NotificationManagerCompat.from(context).createNotificationChannelsCompat(
            listOf(NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW).setName(context.getString(R.string.statuses)).build()),
        )
    }
}
