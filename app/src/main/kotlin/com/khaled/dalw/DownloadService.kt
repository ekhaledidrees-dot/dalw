// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import com.khaled.dalw.core.Item
import com.khaled.dalw.core.State
import com.khaled.dalw.data.Hold
import com.khaled.dalw.ui.holdText
import com.khaled.dalw.ui.isolated
import com.khaled.dalw.ui.label
import com.khaled.dalw.ui.openIntent
import com.khaled.dalw.ui.percentText
import com.khaled.dalw.ui.speedText
import com.khaled.dalw.ui.troubleText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** يبقي التنزيل حيًا والشاشة مطفأة، ويعرض تقدمًا واحدًا لكل ما يعمل. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        channels(this)
        wake = getSystemService<PowerManager>()?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dalw:download")?.apply { setReferenceCounted(false) }
        @Suppress("DEPRECATION")
        wifi = applicationContext.getSystemService<WifiManager>()?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "dalw:download")?.apply { setReferenceCounted(false) }
        scope.launch { dalw.downloads.done.collect(::announce) }
        scope.launch { follow() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        // بعد أن يقتل النظام التطبيق قد يمنع أندرويد 12 عودته من الخلفية: نتوقف بهدوء، ونكمل عند فتحه.
        val allowed = runCatching { ServiceCompat.startForeground(this, ONGOING, ongoing(), type) }.isSuccess
        running = allowed
        asked = false
        if (!allowed) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == PAUSE_ALL) dalw.downloads.pauseAll()
        return START_STICKY
    }

    private suspend fun follow() {
        var idle = 0
        while (true) {
            val downloads = dalw.downloads
            val active = downloads.live.value.isNotEmpty()
            if (active) {
                // قفل بمهلة تتجدد: لو علقت الحلقة لا يستنزف البطارية.
                wake?.acquire(60_000)
                wifi?.takeIf { !it.isHeld }?.acquire()
            } else {
                wake?.takeIf { it.isHeld }?.release()
                wifi?.takeIf { it.isHeld }?.release()
            }
            if (downloads.pending) {
                idle = 0
                getSystemService<NotificationManager>()?.notify(ONGOING, ongoing())
            } else if (++idle >= 2) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }
            delay(1000)
        }
    }

    private fun ongoing(): Notification {
        val downloads = dalw.downloads
        val live = downloads.live.value
        val items = downloads.items.value
        val running = items.filter { it.id in live }
        val waiting = items.count { it.state == State.QUEUED }
        val b = NotificationCompat.Builder(this, CHANNEL_ACTIVE)
            .setSmallIcon(R.drawable.ic_download)
            .setColor(ContextCompat.getColor(this, R.color.brand))
            // مجموعة مستقلة: لا يدفنه ما اكتمل تحته.
            .setGroup("active").setSortKey("0")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(open(this))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (running.isEmpty()) {
            val hold = downloads.hold.value
            return b.setContentTitle(if (hold == Hold.NONE) getString(R.string.preparing) else holdText(this, hold)).build()
        }
        val known = live.values.filter { it.total > 0 }
        val total = known.sumOf { it.total }
        val percent = if (total > 0) (known.sumOf { it.done } * 100 / total).toInt() else 0
        val title = if (running.size == 1) isolated(running[0].label) else getString(R.string.downloading_many, "${running.size}")
        val speed = live.values.sumOf { it.speed }
        val parts = listOfNotNull(
            percentText(percent).takeIf { total > 0 }, speedText(this, speed).takeIf { speed > 0 },
            getString(R.string.waiting_count, "$waiting").takeIf { waiting > 0 },
        )
        val stop = PendingIntent.getService(this, 1, Intent(this, DownloadService::class.java).setAction(PAUSE_ALL), PendingIntent.FLAG_IMMUTABLE)
        return b.setContentTitle(title).setContentText(parts.joinToString(" · "))
            .setProgress(100, percent, total == 0L)
            .addAction(R.drawable.ic_pause, getString(R.string.pause_all), stop)
            .build()
    }

    private fun announce(item: Item) {
        val ok = item.state == State.DONE
        val text = if (ok) getString(R.string.done) else troubleText(this, item)
        val target = if (ok && item.files.size == 1) openIntent(this, item) else null
        val tap = target?.let { PendingIntent.getActivity(this, item.id.toInt(), it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) } ?: open(this)
        val n = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(if (ok) R.drawable.ic_check else R.drawable.ic_close)
            .setColor(ContextCompat.getColor(this, R.color.brand))
            .setContentTitle(isolated(item.label))
            .setContentText(text)
            .setGroup("done").setSortKey("1")
            .setAutoCancel(true)
            .setContentIntent(tap)
            .build()
        getSystemService<NotificationManager>()?.notify("done", item.id.hashCode(), n)
    }

    override fun onDestroy() {
        running = false
        asked = false
        wake?.takeIf { it.isHeld }?.release()
        wifi?.takeIf { it.isHeld }?.release()
        scope.cancel()
        getSystemService<NotificationManager>()?.cancel(ONGOING)
        super.onDestroy()
    }

    companion object {
        private const val ONGOING = 1
        private const val CHANNEL_ACTIVE = "active"
        private const val CHANNEL_DONE = "done"
        private const val PAUSE_ALL = "pause_all"

        @Volatile private var running = false
        @Volatile private var asked = false

        fun start(context: Context) {
            if (running || asked) return
            asked = true
            // من الخلفية يمنع أندرويد 12 بدء الخدمة؛ يبدأ التنزيل عند فتح التطبيق.
            runCatching { ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java)) }.onFailure { asked = false }
        }

        private fun open(context: Context) =
            PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

        fun channels(context: Context) = NotificationManagerCompat.from(context).createNotificationChannelsCompat(
            listOf(
                NotificationChannelCompat.Builder(CHANNEL_ACTIVE, NotificationManagerCompat.IMPORTANCE_LOW).setName(context.getString(R.string.channel_active)).build(),
                NotificationChannelCompat.Builder(CHANNEL_DONE, NotificationManagerCompat.IMPORTANCE_DEFAULT).setName(context.getString(R.string.channel_done)).build(),
            ),
        )
    }
}
