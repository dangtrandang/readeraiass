package com.abhinavxt.novelforge

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.abhinavxt.novelforge.data.BackupManager
import com.abhinavxt.novelforge.data.ChapterPrefetcher
import com.abhinavxt.novelforge.data.DownloadManager
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.PronunciationManager
import com.abhinavxt.novelforge.data.TextReplacementManager
import com.abhinavxt.novelforge.data.ReadingStatsTracker
import com.abhinavxt.novelforge.data.TTSManager
import com.abhinavxt.novelforge.data.ThemePreferences
import com.abhinavxt.novelforge.data.UpdateChecker
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.tts.AudioExporter
import com.abhinavxt.novelforge.data.tts.M4BAudiobookBuilder
import com.abhinavxt.novelforge.di.AiContainer
import com.abhinavxt.novelforge.di.IngestionContainer
import com.abhinavxt.novelforge.di.SpeechContainer
import com.abhinavxt.novelforge.di.StorageContainer
import com.abhinavxt.novelforge.util.Logger
import com.abhinavxt.novelforge.util.NetworkMonitor
import com.abhinavxt.novelforge.widget.WidgetStateRepository
import com.abhinavxt.novelforge.worker.AutoBackupWorker
import com.abhinavxt.novelforge.worker.UpdateCheckerWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient


/**
 * Volume key events emitted by MainActivity.onKeyDown().
 * The ReaderScreen collects this flow and scrolls/pages accordingly
 * when volumeKeyNavigation is enabled in reader settings.
 */
enum class VolumeKeyEvent {
    UP,   // Volume up pressed — scroll up / previous page
    DOWN  // Volume down pressed — scroll down / next page
}

class NovelReaderApplication : Application(), ImageLoaderFactory {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // ── Layer-scoped DI containers (M0a) ─────────────────────────
    val storageContainer: StorageContainer by lazy { StorageContainer(this, appScope) }
    val ingestionContainer: IngestionContainer by lazy { IngestionContainer(this, appScope, storageContainer) }
    val aiContainer: AiContainer by lazy { AiContainer(this, storageContainer) }
    val speechContainer: SpeechContainer by lazy { SpeechContainer(this, storageContainer) }

    // Backward-compatible accessors delegating to containers so existing
    // Screens, ViewModels, and Workers continue working unchanged.
    val widgetStateRepository get() = storageContainer.widgetStateRepository
    val bookArchive get() = storageContainer.bookArchive
    val libraryStorage get() = storageContainer.libraryStorage
    val bookFormatting get() = storageContainer.bookFormatting
    val repository: NovelRepository get() = storageContainer.repository
    val downloadManager get() = storageContainer.downloadManager
    val ttsManager get() = speechContainer.ttsManager
    val backupManager get() = storageContainer.backupManager
    val themePreferences get() = storageContainer.themePreferences
    val pronunciationManager get() = speechContainer.pronunciationManager
    val textReplacements get() = storageContainer.textReplacements
    val offlineDictionaries get() = storageContainer.offlineDictionaries
    val readerFonts get() = storageContainer.readerFonts
    val voiceCasting get() = speechContainer.voiceCasting
    val translationSettings get() = aiContainer.translationSettings
    val translations get() = aiContainer.translations
    val readerAssistant get() = aiContainer.readerAssistant
    val readingStatsTracker get() = storageContainer.readingStatsTracker
    val chapterPrefetcher get() = storageContainer.chapterPrefetcher
    val m4bBuilder get() = speechContainer.m4bBuilder
    val audioExporter get() = speechContainer.audioExporter

    // ── Volume key event bus ────────────────────────────────────
    // MainActivity posts here on volume key press; ReaderScreen collects.
    // SharedFlow with replay=0 means events are only received by active collectors.
    private val _volumeKeyEvents = MutableSharedFlow<VolumeKeyEvent>(extraBufferCapacity = 1)
    val volumeKeyEvents: SharedFlow<VolumeKeyEvent> = _volumeKeyEvents.asSharedFlow()

    val updateChecker get() = ingestionContainer.updateChecker
    val ingestionCoordinator get() = ingestionContainer.ingestionCoordinator
    val siteProfileValidator get() = ingestionContainer.siteProfileValidator
    val aiSiteAnalyzer get() = aiContainer.aiSiteAnalyzer
    val novelMemoryStore get() = aiContainer.novelMemoryStore
    val novelMemoryUpdater get() = aiContainer.novelMemoryUpdater

    val networkMonitor get() = storageContainer.networkMonitor

    /** Called by MainActivity.onKeyDown when on the reader screen. */
    fun emitVolumeKey(event: VolumeKeyEvent) {
        _volumeKeyEvents.tryEmit(event)
    }

    override fun onCreate() {
        super.onCreate()

        // First, so everything below can log. Without it Logger stays silent
        // even in debug builds.
        Logger.init(this)

        // Initialize WebView support, JS source plugins, and source health probes.
        ingestionContainer.initializeSources()
        com.abhinavxt.novelforge.data.Onboarding.init(this)

        // Load pronunciation cache so substitutions work immediately
        appScope.launch {
            pronunciationManager.loadCache()
            textReplacements.loadCache()
            offlineDictionaries.loadCache()
            readerFonts.loadCache()
        }

        // Cross-container hook for backup of pronunciation entries.
        // (ttsManager and backupManager intra-container hooks live in AppContainers.)
        backupManager.pronunciationManager = pronunciationManager

        appScope.launch {
            updateChecker.check(force = false)
        }

        // Restore update checker schedule if it was enabled
        val prefs = getSharedPreferences(UpdateCheckerWorker.PREFS_NAME, MODE_PRIVATE)
        val enabled = prefs.getBoolean(UpdateCheckerWorker.PREF_ENABLED, false)
        if (enabled) {
            val interval = prefs.getLong(UpdateCheckerWorker.PREF_INTERVAL_HOURS, 12)
            UpdateCheckerWorker.schedule(this, true, interval)
        }

        // Restore auto-backup schedule if it was enabled (Phase 7)
        AutoBackupWorker.schedule(this, AutoBackupWorker.isEnabled(this))

        networkMonitor.start()

        // Sync at app start: once per process, when the first activity starts (not on
        // rotation or return from another screen). Re-arms the periodic work too.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private val first = java.util.concurrent.atomic.AtomicBoolean(true)
            private val tracker = ForegroundTracker()
            override fun onActivityStarted(activity: android.app.Activity) {
                // The started-activity count going 0 -> 1 is the app coming to the foreground.
                val foreground = tracker.onStarted()
                if (first.compareAndSet(true, false)) {
                    com.abhinavxt.novelforge.worker.SyncScheduler.onAppStart(this@NovelReaderApplication)
                } else if (foreground) {
                    com.abhinavxt.novelforge.worker.SyncScheduler.onForeground(this@NovelReaderApplication)
                }
            }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityResumed(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivityStopped(a: android.app.Activity) = tracker.onStopped(a.isChangingConfigurations)
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })

        // A queue left over from before the app was killed carries on unless it was paused.
        downloadManager.resumeIfPending()

        // M2: Background storage repair and resumable migration (never inside Room Migration).
        appScope.launch {
            try {
                storageContainer.chapterVersionStore.verifyAndRepairStorage()
                storageContainer.chapterStorageMigrator.migrate()
            } catch (e: Exception) {
                Logger.e("NovelReaderApplication", "Chapter version migration/repair failed", e)
            }
        }

        // ── Widget cache refresh on process start ───────────────
        // Handles the case where the app was killed, the user hadn't
        // opened the reader since, and a new chapter was pulled by the
        // background UpdateCheckerWorker. Without this, the widget
        // could be stale for days until the user next reads something.
        // Cheap: reads one row from Room + one pref write if state
        // actually changed.
        appScope.launch {
            try {
                widgetStateRepository.rebuildFromRepository(repository)
            } catch (e: Exception) {
                Logger.e("NovelReaderApplication", "widget warmup failed", e)
            }
        }
    }

    override fun onTerminate() {
        super.onTerminate()
        ttsManager.shutdown()
        chapterPrefetcher.clear()
    }

    /**
     * Global Coil ImageLoader with Referer, WebView User-Agent, and CookieManager cookies.
     * Fixes cover loading for sources behind Cloudflare or hotlink Referer checks.
     */
    override fun newImageLoader(): ImageLoader {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val url = request.url
                val builder = request.newBuilder()
                if (request.header("Referer") == null) {
                    val host = url.host
                    val rootHost = host.removePrefix("img.").removePrefix("cdn.").removePrefix("static.")
                    val referer = if (rootHost != host) "${url.scheme}://www.$rootHost/" else "${url.scheme}://$host/"
                    builder.header("Referer", referer)
                }
                if (request.header("User-Agent") == null) {
                    val ua = com.abhinavxt.novelforge.data.source.net.WebViewSupport.userAgent
                        ?: com.abhinavxt.novelforge.data.source.net.USER_AGENT
                    builder.header("User-Agent", ua)
                }
                if (request.header("Cookie") == null) {
                    val cm = runCatching { android.webkit.CookieManager.getInstance() }.getOrNull()
                    val cookie = cm?.getCookie(url.toString())?.takeIf { it.isNotBlank() }
                        ?: run {
                            val rootHost = url.host.removePrefix("img.").removePrefix("cdn.").removePrefix("static.")
                            cm?.getCookie("${url.scheme}://www.$rootHost/")?.takeIf { it.isNotBlank() }
                        }
                    if (!cookie.isNullOrBlank()) {
                        builder.header("Cookie", cookie)
                    }
                }
                chain.proceed(builder.build())
            }
            .build()

        return ImageLoader.Builder(this)
            .okHttpClient(client)
            .crossfade(true)
            .build()
    }
}
/**
 * Counts started activities and says when the app returns to the foreground. A stop caused by a
 * configuration change (rotation) takes the count to 0 for a moment, but the next start is the same
 * activity coming back, not a return from the background.
 */
internal class ForegroundTracker {
    private var started = 0
    private var rotating = false

    /** True when this start is the app coming to the foreground. */
    fun onStarted(): Boolean {
        started++
        val foreground = started == 1 && !rotating
        rotating = false
        return foreground
    }

    fun onStopped(changingConfigurations: Boolean) {
        if (started > 0) started--
        if (changingConfigurations) rotating = true
    }
}
