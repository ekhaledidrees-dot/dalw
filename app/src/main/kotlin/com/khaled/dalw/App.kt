// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.core.app.AlarmManagerCompat
import androidx.core.content.getSystemService
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import coil3.video.VideoFrameDecoder
import com.khaled.dalw.core.Kind
import com.khaled.dalw.core.SpeedLimit
import com.khaled.dalw.core.State
import com.khaled.dalw.data.Analyzer
import com.khaled.dalw.data.Cookies
import com.khaled.dalw.data.Downloads
import com.khaled.dalw.data.Engine
import com.khaled.dalw.data.Feedback
import com.khaled.dalw.data.ItemDb
import com.khaled.dalw.data.Net
import com.khaled.dalw.data.Prefs
import com.khaled.dalw.data.Route4
import com.khaled.dalw.data.Runner
import com.khaled.dalw.data.Storage
import com.khaled.dalw.data.Tally
import com.khaled.dalw.data.Tongue
import com.khaled.dalw.data.Updates
import com.khaled.dalw.data.modernRoots
import java.net.Inet4Address
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.OkHttpClient

val Context.dalw: App get() = applicationContext as App

class App : Application(), SingletonImageLoader.Factory {
    /**
     * ظهرت أول شاشة. أندرويد يُسقط التطبيق إن تأخرت الخدمة بعد طلبها، والخيط الرئيسي في أول
     * التشغيل مشغول ببناء الشاشة، فلا نطلبها قبل ذلك.
     */
    @Volatile private var shown = false

    fun onShown() {
        shown = true
        cookies.forgetAccounts(this)
        downloads.poke()
        if (tally.told) agreed()
    }

    /** بعد «حسنًا» فقط: لا اتصال من تلقاء التطبيق قبلها. */
    fun agreed() {
        scope.launch { tally.send() }
        scope.launch { updates.check() }
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var prefs: Prefs private set
    lateinit var cookies: Cookies private set
    lateinit var http: OkHttpClient private set
    lateinit var engine: Engine private set
    lateinit var analyzer: Analyzer private set
    lateinit var storage: Storage private set
    lateinit var downloads: Downloads private set
    lateinit var tally: Tally private set
    lateinit var updates: Updates private set
    lateinit var feedback: Feedback private set
    val statuses by lazy { com.khaled.dalw.data.StatusCache(this) }
    val route = Route4(::vpnWithoutIpv6)

    /** ملفات وصلت إلى الهاتف من خارج الطابور (حالات واتساب). */
    fun saved(paths: List<String>, bytes: Long, seconds: Int = 0) {
        tally.record(paths, bytes, seconds)
        scope.launch { tally.send() }
    }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Tongue.wrap(base))

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        cookies = Cookies()
        http = OkHttpClient.Builder().modernRoots(this)
            .dispatcher(Dispatcher().apply { maxRequests = 128; maxRequestsPerHost = 64 })
            .connectionPool(ConnectionPool(32, 1, TimeUnit.MINUTES))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .cookieJar(cookies.jar)
            // اتصال متجمد داخل نفق VPN لا يعود: نقطعه مبكرًا ونكمل من الموضع نفسه باتصال جديد.
            .addInterceptor { chain ->
                if (!tunnel) chain.proceed(chain.request())
                else chain.withConnectTimeout(8, TimeUnit.SECONDS).withReadTimeout(12, TimeUnit.SECONDS).proceed(chain.request())
            }
            // روابط يوتيوب مربوطة بعنوان من طلبها، فالتنزيل يتبع ما اختاره المحرك.
            .dns { host -> Dns.SYSTEM.lookup(host).let { all -> if (route.forced == true) all.filterIsInstance<Inet4Address>().ifEmpty { all } else all } }
            .build()
        engine = Engine(this, http, scope, route) { tunnel }
        analyzer = Analyzer(engine, http, ::onVpn, java.io.File(filesDir, "torrents"), prefs)
        storage = Storage(this)
        val limit = SpeedLimit()
        val runner = { Runner(this, engine, analyzer, http, storage, prefs, limit) }
        downloads = Downloads(ItemDb(this), prefs, runner, storage, limit, scope, { if (shown) DownloadService.start(this) }, ::wakeIn)
        tally = Tally(this, http)
        updates = Updates(this, http)
        updates.schedule()
        feedback = Feedback(this, http)
        feedback.watchCrashes()
        // المهام المحلية (قص وتقسيم وضغط) ليست تنزيلات فلا تُعدّ. البدء فوري كي لا يفوتنا أول اكتمال.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            downloads.done.collect { if (it.state == State.DONE && !it.local) saved(it.files, it.size, if (it.kind == Kind.VIDEO || it.kind == Kind.AUDIO) it.duration else 0) }
        }
        downloads.start()
        watchNetwork()
        scope.launch { refreshEngine() }
    }

    private fun wakeIn(minutes: Long) {
        val tap = PendingIntent.getBroadcast(this, 0, Intent(this, WakeReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val at = System.currentTimeMillis() + minutes * 60_000
        getSystemService<AlarmManager>()?.let { AlarmManagerCompat.setAndAllowWhileIdle(it, AlarmManager.RTC_WAKEUP, at, tap) }
    }

    /** المواقع تتغير كل أسبوع تقريبًا، ومحرك قديم يعني روابط لا تعمل. التحديث صامت وعلى الواي فاي فقط. */
    private suspend fun refreshEngine() {
        delay(20_000)
        if (!tally.told) return
        val day = 24 * 3600_000L
        if (System.currentTimeMillis() - prefs.now.engineCheck < 2 * day || network() != Net.FREE) return
        if (downloads.live.value.isNotEmpty()) return
        runCatching { engine.update() }.onSuccess { prefs.update { it.copy(engineCheck = System.currentTimeMillis()) } }
    }

    /** أندرويد 5 لا يعرف «الشبكة الحالية»: نأخذ شبكة VPN إن وُجدت، ثم التي نوعها نوع الاتصال القائم. */
    @Suppress("DEPRECATION")
    private fun active(manager: ConnectivityManager): Network? {
        if (Build.VERSION.SDK_INT >= 23) return manager.activeNetwork
        val now = manager.activeNetworkInfo?.takeIf { it.isConnected } ?: return null
        val all = manager.allNetworks
        return all.firstOrNull { manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
            ?: all.firstOrNull { manager.getNetworkInfo(it)?.type == now.type }
    }

    private fun network(): Net {
        val manager = getSystemService<ConnectivityManager>() ?: return Net.FREE
        val caps = manager.getNetworkCapabilities(active(manager)) ?: return Net.NONE
        return kind(caps)
    }

    private fun kind(caps: NetworkCapabilities): Net = when {
        !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> Net.NONE
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> Net.FREE
        // تطبيقات VPN كثيرة تعلن نفسها «محدودة» ولو فوق الواي فاي.
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && freeWifi() -> Net.FREE
        else -> Net.METERED
    }

    @Suppress("DEPRECATION")
    private fun freeWifi(): Boolean {
        val manager = getSystemService<ConnectivityManager>() ?: return false
        return manager.allNetworks.mapNotNull(manager::getNetworkCapabilities).any {
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }
    }

    fun onVpn(): Boolean {
        val manager = getSystemService<ConnectivityManager>() ?: return false
        return manager.getNetworkCapabilities(active(manager))?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    /** معظم خدمات VPN تمرّر IPv4 وحده. */
    private fun vpnWithoutIpv6(): Boolean {
        val manager = getSystemService<ConnectivityManager>() ?: return false
        if (!onVpn()) return false
        val links = manager.getLinkProperties(active(manager))?.linkAddresses?.map { it.address } ?: return false
        return links.any { it is Inet4Address } && links.none { it is java.net.Inet6Address && !it.isLinkLocalAddress }
    }

    @Volatile private var tunnel = false

    private fun watchNetwork() {
        val manager = getSystemService<ConnectivityManager>() ?: return downloads.network(Net.FREE)
        downloads.network(network())
        val watch = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                route.reset()
                analyzer.networkChanged()
                // الفحص الآن حتى لا ينتظره أول رابط.
                if (tally.told) scope.launch { route.check() }
                // قبل أندرويد 8 قد لا يصل خبر الخصائص بعد هذا، فيبقى الطابور ينتظر شبكة موجودة.
                if (Build.VERSION.SDK_INT < 26) {
                    tunnel = onVpn()
                    downloads.network(network())
                }
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                // قبل أندرويد 7 تصل أخبار كل الشبكات لا الحالية وحدها.
                tunnel = if (Build.VERSION.SDK_INT >= 24) caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) else onVpn()
                downloads.network(if (Build.VERSION.SDK_INT >= 24) kind(caps) else network())
            }

            override fun onLost(network: Network) = downloads.network(if (Build.VERSION.SDK_INT >= 24) Net.NONE else network())
        }
        if (Build.VERSION.SDK_INT >= 24) manager.registerDefaultNetworkCallback(watch)
        else manager.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), watch)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components {
            add(OkHttpNetworkFetcherFactory(callFactory = { http }))
            add(VideoFrameDecoder.Factory())
        }
        .crossfade(true)
        .build()
}

/** بداية ساعات التنزيل أو نهايتها، وإعادة تشغيل الهاتف. */
class WakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // إنشاء التطبيق بعد إعادة التشغيل يعيد ضبط المنبه وحده.
        val downloads = context.dalw.downloads
        downloads.poke()
        if (downloads.live.value.isNotEmpty()) DownloadService.start(context)
    }
}
