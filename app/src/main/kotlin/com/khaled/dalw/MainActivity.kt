// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw

import com.khaled.dalw.data.TORRENT_FILE
import androidx.lifecycle.lifecycleScope
import android.Manifest
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.textclassifier.TextClassifier
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.content.getSystemService
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.khaled.dalw.core.Item
import com.khaled.dalw.core.Kind
import com.khaled.dalw.core.Plan
import com.khaled.dalw.core.Site
import com.khaled.dalw.core.State
import com.khaled.dalw.core.hostOf
import com.khaled.dalw.core.linksIn
import com.khaled.dalw.data.Look
import com.khaled.dalw.data.Settings
import com.khaled.dalw.ui.AboutScreen
import com.khaled.dalw.ui.CountsNotice
import com.khaled.dalw.ui.GuideOffer
import com.khaled.dalw.ui.GuideScreen
import com.khaled.dalw.ui.CrashPrompt
import com.khaled.dalw.BuildConfig
import com.khaled.dalw.ui.FeedbackScreen
import com.khaled.dalw.ui.SuggestPrompt
import com.khaled.dalw.ui.UpdatePrompt
import com.khaled.dalw.data.scrub
import com.khaled.dalw.ui.PrivacyScreen
import com.khaled.dalw.ui.SwipeAway
import com.khaled.dalw.ui.StatusScreen
import com.khaled.dalw.ui.SupportPrompt
import com.khaled.dalw.ui.SupportScreen
import com.khaled.dalw.ui.AddFlow
import com.khaled.dalw.ui.AddSheet
import com.khaled.dalw.ui.AddState
import com.khaled.dalw.ui.AppTheme
import com.khaled.dalw.ui.BrowserScreen
import com.khaled.dalw.ui.EngineStatus
import com.khaled.dalw.ui.HomeActions
import com.khaled.dalw.ui.HomeScreen
import com.khaled.dalw.ui.NotOfficial
import com.khaled.dalw.data.Tongue
import com.khaled.dalw.data.isOfficial
import com.khaled.dalw.ui.SettingsScreen
import com.khaled.dalw.ui.open
import com.khaled.dalw.ui.share
import com.khaled.dalw.ui.say
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class AppModel(app: android.app.Application) : AndroidViewModel(app) {
    private val host = app.dalw
    val add = AddFlow(host.analyzer, host.downloads, viewModelScope) { host.prefs.now.smallFiles }
    val engineVersion = MutableStateFlow("")
    val engineStatus = MutableStateFlow(EngineStatus.IDLE)

    init {
        viewModelScope.launch { runCatching { engineVersion.value = host.engine.version() } }
    }

    fun updateEngine() {
        if (engineStatus.value == EngineStatus.BUSY) return
        engineStatus.value = EngineStatus.BUSY
        host.scope.launch {
            engineStatus.value = runCatching { host.engine.update() }.fold({ if (it) EngineStatus.UPDATED else EngineStatus.FRESH }, { EngineStatus.FAILED })
            if (engineStatus.value != EngineStatus.FAILED) host.prefs.update { it.copy(engineCheck = System.currentTimeMillis()) }
            runCatching { engineVersion.value = host.engine.version() }
        }
    }
}

@Composable
fun ComponentActivity.Themed(settings: Settings, content: @Composable () -> Unit) {
    val dark = when (settings.look) {
        Look.SYSTEM -> isSystemInDarkTheme()
        Look.LIGHT -> false
        Look.DARK -> true
    }
    LaunchedEffect(dark) {
        val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
    }
    AppTheme(dark, content)
}

/** إذن الإشعار عند أول تنزيل، وإذن الكتابة للهواتف القديمة قبله. الرفض لا يوقف شيئًا هنا. */
@Composable
fun rememberPermissions(then: () -> Unit = {}): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        context.dalw.downloads.poke()
        then()
    }
    return {
        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT <= 29) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) launcher.launch(wanted.toTypedArray()) else then()
    }
}

private enum class Screen { HOME, SETTINGS, BROWSER, STATUSES, SUPPORT, ABOUT, PRIVACY, GUIDE, FEEDBACK }

class MainActivity : ComponentActivity() {
    private val model: AppModel by viewModels()
    private val browse = mutableStateOf<String?>(null)
    private val copied = MutableStateFlow<String?>(null)
    private val toStatuses = mutableStateOf(false)

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Tongue.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            browse.value = intent.getStringExtra(EXTRA_BROWSE)
            toStatuses.value = intent.getBooleanExtra(EXTRA_STATUSES, false)
        }
        setContent {
            val settings by dalw.prefs.flow.collectAsStateWithLifecycle()
            Themed(settings) { Main(settings) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        browse.value = intent.getStringExtra(EXTRA_BROWSE)
        toStatuses.value = intent.getBooleanExtra(EXTRA_STATUSES, false)
    }

    override fun onResume() {
        super.onResume()
        // بعد رسم الشاشة. يبدأ هنا أيضًا ما انتظر لأن أندرويد منع بدء الخدمة من الخلفية.
        window.decorView.post { window.decorView.post { dalw.onShown() } }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) newLink()?.takeIf { link -> dalw.downloads.items.value.none { it.url == link } }?.let { copied.value = it }
    }

    /** رابط نُسخ منذ آخر مرة. لا نقرأ المحتوى إلا حين يكون جديدًا ويشبه رابطًا، فلا يزعج إشعار «تم اللصق». */
    private fun newLink(): String? {
        val manager = getSystemService<ClipboardManager>() ?: return null
        val about = manager.primaryClipDescription ?: return null
        // نتيجة الفحص التي نسخها دلو نفسه.
        if (!about.hasMimeType("text/*") || about.label == "dalw") return null
        val seen = getSharedPreferences("clip", Context.MODE_PRIVATE)
        // قبل أندرويد 8 لا وقت للحافظة، فنميّز المنسوخ بمحتواه.
        val stamp = if (Build.VERSION.SDK_INT >= 26) about.timestamp else clipboard().hashCode().toLong()
        if (stamp == seen.getLong("at", -1)) return null
        if (Build.VERSION.SDK_INT >= 31 && about.classificationStatus == ClipDescription.CLASSIFICATION_COMPLETE &&
            about.getConfidenceScore(TextClassifier.TYPE_URL) < 0.5f
        ) {
            return null
        }
        seen.edit { putLong("at", stamp) }
        return linksIn(clipboard()).singleOrNull()
    }

    private fun clipboard(): String =
        getSystemService<ClipboardManager>()?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() ?: ""

    @Composable
    private fun Main(settings: Settings) {
        val downloads = dalw.downloads
        val items by downloads.items.collectAsStateWithLifecycle()
        val live by downloads.live.collectAsStateWithLifecycle()
        val hold by downloads.hold.collectAsStateWithLifecycle()
        val adding by model.add.state.collectAsStateWithLifecycle()
        var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
        var address by rememberSaveable { mutableStateOf<String?>(null) }
        LaunchedEffect(toStatuses.value) {
            if (toStatuses.value) screen = Screen.STATUSES
            toStatuses.value = false
        }
        val snack = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()
        val permissions = rememberPermissions()
        val undo = getString(R.string.undo)
        val deleted = getString(R.string.deleted)

        fun remove(all: List<Item>, files: Boolean) {
            val removals = all.mapNotNull { downloads.remove(it.id, files) }
            if (removals.isEmpty()) return
            val text = if (!files) getString(R.string.removed) else if (removals.size == 1) deleted else getString(R.string.deleted_many, "${removals.size}")
            // خارج عمر الشاشة: إغلاق التطبيق أثناء المهلة يثبّت الحذف ولا يضيّعه.
            var settled = false
            scope.launch {
                snack.currentSnackbarData?.dismiss()
                try {
                    if (snack.showSnackbar(text, undo, duration = if (files || removals.size > 1) SnackbarDuration.Long else SnackbarDuration.Short) == SnackbarResult.ActionPerformed) {
                        settled = true
                        removals.forEach { it.undo() }
                    }
                } finally {
                    if (!settled) removals.forEach { it.commit() }
                }
            }
        }

        // التذكير والإشعار يظهران على الشاشة الرئيسية الهادئة فقط.
        var told by remember { mutableStateOf(dalw.tally.told) }
        var remind by rememberSaveable { mutableStateOf(false) }
        var suggest by rememberSaveable { mutableStateOf(false) }
        var crash by remember { mutableStateOf(dalw.feedback.lastCrash()) }
        val release by dalw.updates.found.collectAsStateWithLifecycle()
        val idle = items.none { it.state == State.RUNNING || it.state == State.QUEUED }
        LaunchedEffect(screen, idle, adding, items.size) {
            if (screen == Screen.HOME && idle && adding == AddState.Closed && told) {
                if (dalw.tally.dueSupport()) {
                    delay(1500)
                    dalw.tally.askedSupport()
                    remind = true
                } else if (dalw.tally.dueSuggest()) {
                    delay(1500)
                    dalw.tally.askedSuggest()
                    suggest = true
                }
            }
        }
        if (remind && crash == null && release == null) {
            SupportPrompt(
                onSupport = { remind = false; screen = Screen.SUPPORT },
                onLater = { remind = false },
                onNever = { remind = false; dalw.tally.neverAsk() },
            )
        }
        var offer by remember { mutableStateOf(!dalw.tally.guideSeen) }
        fun guide(open: Boolean) {
            dalw.tally.guideSeen = true
            offer = false
            if (open) screen = Screen.GUIDE
        }
        var report by rememberSaveable { mutableStateOf("") }
        var origin by rememberSaveable { mutableStateOf(Screen.HOME) }
        fun write(attached: String) {
            report = attached
            origin = screen
            screen = Screen.FEEDBACK
        }
        LaunchedEffect(Unit) {
            if (dalw.updates.justUpdated()) snack.showSnackbar(getString(R.string.updated, BuildConfig.VERSION_NAME), duration = SnackbarDuration.Long)
        }
        // نافذة واحدة في كل مرة: العطل، ثم التحديث، ثم تذكير الدعم، ثم دعوة الاقتراحات.
        if (screen == Screen.HOME && told) {
            val latest = release
            when {
                crash != null -> CrashPrompt(
                    onSend = { write(crash.orEmpty()); crash = null; dalw.feedback.forgetCrash() },
                    onNo = { crash = null; dalw.feedback.forgetCrash() },
                )
                latest != null && adding == AddState.Closed -> UpdatePrompt(latest, onLater = dalw.updates::later)
                suggest && !remind -> SuggestPrompt(onWrite = { suggest = false; write("") }, onLater = { suggest = false })
            }
        }
        fun uninstall() {
            runCatching { startActivity(Intent(Intent.ACTION_DELETE, Uri.fromParts("package", packageName, null))) }
        }
        fun tellDone() {
            dalw.tally.told = true
            told = true
            dalw.agreed()
        }

        fun browseTo(url: String?) {
            address = url
            screen = Screen.BROWSER
        }
        // المتصفح مفتوح على صفحة أخرى: الخروج منه أولًا يعيد إنشاءه بالعنوان الجديد.
        LaunchedEffect(browse.value) {
            browse.value?.let {
                screen = Screen.HOME
                withFrameNanos { }
                browseTo(it)
                browse.value = null
            }
        }

        val link by copied.collectAsStateWithLifecycle()
        val download = getString(R.string.download)
        LaunchedEffect(link) {
            val url = link ?: return@LaunchedEffect
            if (snack.showSnackbar(getString(R.string.copied_link, hostOf(url)), download, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                if (Build.VERSION.SDK_INT <= 29) permissions()
                model.add.submit(url)
            }
            copied.value = null
        }

        val genuine = remember { isOfficial(this) }
        when (screen) {
            Screen.HOME -> HomeScreen(
                items, live, hold, snack,
                notice = {
                    if (!genuine) NotOfficial()
                    if (!told) CountsNotice(onOk = ::tellDone, onUninstall = ::uninstall)
                    else if (offer) SwipeAway(offer, { guide(false) }) { GuideOffer(onStart = { guide(true) }, onLater = { guide(false) }) }
                },
                on = HomeActions(
                    paste = {
                        // اللصق اليدوي يغني عن الاقتراح.
                        snack.currentSnackbarData?.takeIf { it.visuals.actionLabel == download }?.dismiss()
                        if (Build.VERSION.SDK_INT <= 29) permissions()
                        model.add.submit(clipboard())
                    },
                    browser = ::browseTo,
                    settings = { screen = Screen.SETTINGS },
                    statuses = { screen = Screen.STATUSES },
                    pause = downloads::pause, resume = downloads::resume, first = downloads::first,
                    pauseAll = { downloads.pauseAll() }, resumeAll = { downloads.resumeAll() },
                    remove = ::remove,
                    report = { item -> write(scrub("${hostOf(item.url)}\n${item.detail.orEmpty()}")) },
                    split = { item, size -> downloads.add { id -> Item(id, item.url, item.title, item.kind, Plan.Split(item.files[0], size), item.site, item.thumb) } },
                    toAudio = { item -> downloads.add { id -> Item(id, item.url, item.title.substringBeforeLast(".mp4"), Kind.AUDIO, Plan.ToAudio(item.files[0]), item.site, item.thumb, duration = item.duration) } },
                    compress = { item, res -> downloads.add { id -> Item(id, item.url, "${item.title.substringBeforeLast(".mp4")} · ${res}p", Kind.VIDEO, Plan.Compress(item.files[0], res), item.site, item.thumb, duration = item.duration) } },
                    trim = { item, from, to -> downloads.add { id -> Item(id, item.url, item.title, item.kind, Plan.Trim(item.files[0], from, to), item.site, item.thumb, duration = ((to - from) / 1000).toInt()) } },
                    open = { open(this, it) }, share = { share(this, it) },
                ),
            )
            Screen.SETTINGS -> {
                BackHandler { screen = Screen.HOME }
                val version by model.engineVersion.collectAsStateWithLifecycle()
                val status by model.engineStatus.collectAsStateWithLifecycle()
                SettingsScreen(
                    settings, version, status, onChange = dalw.prefs::update, onEngine = model::updateEngine, onBack = { screen = Screen.HOME },
                    onGuide = { guide(true) }, onFeedback = { write("") }, onSupport = { screen = Screen.SUPPORT }, onAbout = { screen = Screen.ABOUT }, onPrivacy = { screen = Screen.PRIVACY },
                )
            }
            Screen.GUIDE -> {
                BackHandler { screen = Screen.HOME }
                GuideScreen(onBack = { screen = Screen.HOME }, onSupport = { screen = Screen.SUPPORT })
            }
            Screen.FEEDBACK -> {
                BackHandler { screen = origin }
                FeedbackScreen(report) { screen = origin }
            }
            Screen.STATUSES -> {
                BackHandler { screen = Screen.HOME }
                StatusScreen { screen = Screen.HOME }
            }
            Screen.SUPPORT -> {
                BackHandler { screen = Screen.SETTINGS }
                SupportScreen { screen = Screen.SETTINGS }
            }
            Screen.ABOUT -> {
                BackHandler { screen = Screen.SETTINGS }
                AboutScreen { screen = Screen.SETTINGS }
            }
            Screen.PRIVACY -> {
                BackHandler { screen = Screen.SETTINGS }
                PrivacyScreen { screen = Screen.SETTINGS }
            }
            Screen.BROWSER -> BrowserScreen(address, onClose = { screen = Screen.HOME }) { url, found, referer -> model.add.submit(url, found, referer) }
        }

        if (adding != AddState.Closed) {
            AddSheet(
                model.add, adding, settings.quality, settings.smallFiles, { v -> dalw.prefs.update { it.copy(smallFiles = v) } }, onClose = model.add::close,
                onBrowse = { model.add.close(); browseTo(it) },
                onAdded = {
                    model.add.close()
                    permissions()
                    if (screen == Screen.BROWSER) this.say(R.string.started)
                },
            )
        }
    }

    companion object {
        const val EXTRA_BROWSE = "browse"
        private const val EXTRA_STATUSES = "statuses"

        fun statuses(context: Context): Intent =
            Intent(context, MainActivity::class.java).putExtra(EXTRA_STATUSES, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

        fun browse(context: Context, url: String): Intent =
            Intent(context, MainActivity::class.java).putExtra(EXTRA_BROWSE, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
}

/** نافذة الاختيار وحدها فوق إنستغرام أو يوتيوب، ثم يعود المستخدم إلى حيث كان. */
class ShareActivity : ComponentActivity() {
    private val model: AppModel by viewModels()

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(com.khaled.dalw.data.Tongue.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null || model.add.state.value == AddState.Closed) take(intent)
        setContent {
            val settings by dalw.prefs.flow.collectAsStateWithLifecycle()
            val adding by model.add.state.collectAsStateWithLifecycle()
            val permissions = rememberPermissions()
            Themed(settings) {
                val leave = rememberPermissions(::finish)
                LaunchedEffect(Unit) { if (Build.VERSION.SDK_INT <= 29) permissions() }
                // النافذة السفلية تأخذ التركيز ولو كانت فارغة، والحافظة لا تُقرأ بدونه.
                if (adding != AddState.Closed) AddSheet(
                    model.add, adding, settings.quality, settings.smallFiles, { v -> dalw.prefs.update { it.copy(smallFiles = v) } }, onClose = ::finish,
                    onBrowse = { startActivity(MainActivity.browse(this, it)); finish() },
                    onAdded = {
                        this.say(R.string.started)
                        // من يستعمل المشاركة وحدها يحتاج إذن الإشعار ليرى اكتمال التنزيل.
                        leave()
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        window.decorView.post { window.decorView.post { dalw.onShown() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private var pasting = false

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) paste()
    }

    private fun paste() {
        if (!pasting) return
        pasting = false
        val clip = getSystemService<ClipboardManager>()?.primaryClip?.takeIf { it.itemCount > 0 }
        model.add.submit(clip?.getItemAt(0)?.coerceToText(this)?.toString() ?: "")
    }

    private fun take(intent: Intent) {
        if (intent.action == ACTION_PASTE) {
            // الحافظة لا تُقرأ قبل أن تأخذ النافذة التركيز.
            pasting = true
            model.add.close()
            if (hasWindowFocus()) window.decorView.post { paste() }
            return
        }
        // ملف تورنت من مدير الملفات أو من تطبيق آخر. التطبيق لا يقبل مسارًا جاهزًا من خارجه.
        val data = intent.data
        if (intent.action == Intent.ACTION_VIEW && data != null && (data.scheme == "content" || data.scheme == "file")) {
            lifecycleScope.launch { copyTorrent(this@ShareActivity, data)?.let(model.add::submit) ?: run {
                this@ShareActivity.say(R.string.trouble_unsupported, long = true)
                finish()
            } }
            return
        }
        val text = when (intent.action) {
            // رابط الموقع /open/#u=… يحمل رابط الفيديو بعد علامة #، فلا يصل إلى سجل الموقع.
            Intent.ACTION_VIEW -> if (data?.host == "dalw.khaledidrees.com" && data.path == "/open/") {
                Uri.decode(data.encodedFragment.orEmpty().removePrefix("u="))
            } else {
                intent.dataString
            }
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            else -> (intent.getCharSequenceExtra(Intent.EXTRA_TEXT) ?: intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT))?.toString()
        }
        // مسار ملف تورنت لا يأتي من تطبيق آخر.
        model.add.submit(text?.takeUnless { it.trimStart().startsWith(TORRENT_FILE) } ?: "")
    }
}
