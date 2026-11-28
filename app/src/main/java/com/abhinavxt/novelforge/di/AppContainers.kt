package com.abhinavxt.novelforge.di

import android.content.Context
import com.abhinavxt.novelforge.data.BackupManager
import com.abhinavxt.novelforge.data.ChapterPrefetcher
import com.abhinavxt.novelforge.data.DownloadManager
import com.abhinavxt.novelforge.data.LibraryStorage
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.PronunciationManager
import com.abhinavxt.novelforge.data.ReaderFontManager
import com.abhinavxt.novelforge.data.ReadingStatsTracker
import com.abhinavxt.novelforge.data.StarDictManager
import com.abhinavxt.novelforge.data.TTSManager
import com.abhinavxt.novelforge.data.TextReplacementManager
import com.abhinavxt.novelforge.data.ThemePreferences
import com.abhinavxt.novelforge.data.UpdateChecker
import com.abhinavxt.novelforge.data.ai.ReaderAssistant
import com.abhinavxt.novelforge.data.ai.memory.NovelMemoryStore
import com.abhinavxt.novelforge.data.ai.memory.NovelMemoryUpdater
import com.abhinavxt.novelforge.data.ai.siteanalyzer.AiSiteAnalyzer
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.DatabaseCompactor
import com.abhinavxt.novelforge.data.epub.BookFormattingStore
import com.abhinavxt.novelforge.data.epub.LocalBookArchive
import com.abhinavxt.novelforge.data.infra.llm.LlmGateway
import com.abhinavxt.novelforge.data.infra.llm.SettingsLlmGateway
import com.abhinavxt.novelforge.data.ingestion.DomExtractionEngine
import com.abhinavxt.novelforge.data.ingestion.IngestionCoordinator
import com.abhinavxt.novelforge.data.ingestion.JsPluginAdapter
import com.abhinavxt.novelforge.data.ingestion.SiteProfileStore
import com.abhinavxt.novelforge.data.ingestion.SiteProfileValidator
import com.abhinavxt.novelforge.data.security.SecretVault
import com.abhinavxt.novelforge.data.security.SecretVaultFactory
import com.abhinavxt.novelforge.data.source.health.SourceHealthStore
import com.abhinavxt.novelforge.data.source.net.WebViewSupport
import com.abhinavxt.novelforge.data.source.plugin.PluginManager
import com.abhinavxt.novelforge.data.storage.AudioCacheStore
import com.abhinavxt.novelforge.data.storage.ChapterContentResolver
import com.abhinavxt.novelforge.data.storage.ChapterStorageMigrator
import com.abhinavxt.novelforge.data.storage.ChapterVersionStore
import com.abhinavxt.novelforge.data.storage.DiskChapterStorage
import java.io.File
import com.abhinavxt.novelforge.data.translation.TranslationManager
import com.abhinavxt.novelforge.data.translation.TranslationSettings
import com.abhinavxt.novelforge.data.tts.AudioExporter
import com.abhinavxt.novelforge.data.tts.M4BAudiobookBuilder
import com.abhinavxt.novelforge.data.tts.VoiceCasting
import com.abhinavxt.novelforge.util.NetworkMonitor
import com.abhinavxt.novelforge.widget.WidgetStateRepository
import com.abhinavxt.novelforge.widget.WidgetUpdater
import com.abhinavxt.novelforge.worker.SourceHealthWorker
import com.abhinavxt.novelforge.worker.SyncScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Lightweight layer-scoped DI containers for NovelForge (M0a).
 * Replaces flat singleton wiring in NovelReaderApplication without introducing
 * Hilt/Koin or extra Gradle modules.
 */
class StorageContainer(
    private val appContext: Context,
    private val appScope: CoroutineScope
) {
    val database: AppDatabase by lazy { AppDatabase.getDatabase(appContext) }

    val diskChapterStorage: DiskChapterStorage by lazy {
        DiskChapterStorage(File(appContext.filesDir, DiskChapterStorage.DIR_NAME))
    }

    val audioCacheStore: AudioCacheStore by lazy {
        AudioCacheStore(File(appContext.cacheDir, AudioCacheStore.DIR_NAME))
    }

    val chapterVersionStore: ChapterVersionStore by lazy {
        ChapterVersionStore(database, diskChapterStorage, audioCacheStore)
    }

    val chapterContentResolver: ChapterContentResolver get() = chapterVersionStore

    val chapterStorageMigrator: ChapterStorageMigrator by lazy {
        ChapterStorageMigrator(database, chapterVersionStore, diskChapterStorage)
    }

    val widgetStateRepository: WidgetStateRepository by lazy { WidgetStateRepository(appContext) }

    val bookArchive: LocalBookArchive by lazy {
        LocalBookArchive(
            context = appContext,
            database = database,
            importer = com.abhinavxt.novelforge.data.epub.EpubImporter(appContext, database, chapterVersionStore),
            versionStore = chapterVersionStore
        )
    }

    val libraryStorage: LibraryStorage by lazy {
        LibraryStorage(
            archive = bookArchive,
            compactor = DatabaseCompactor(appContext, database),
            scope = appScope
        )
    }

    val bookFormatting: BookFormattingStore by lazy { BookFormattingStore(appContext, database) }

    val repository: NovelRepository by lazy {
        NovelRepository(
            database = database,
            formatting = bookFormatting,
            versionStore = chapterVersionStore,
            restoreArchived = { novelId ->
                bookArchive.restore(novelId) is LocalBookArchive.RestoreResult.Restored
            },
            onProgressSaved = { _ ->
                widgetStateRepository.rebuildFromRepository(repository)
                SyncScheduler.onProgressSaved(appContext)
            }
        )
    }

    val downloadManager: DownloadManager by lazy {
        DownloadManager(appContext, database, appScope, chapterVersionStore)
    }

    val themePreferences: ThemePreferences by lazy { ThemePreferences(appContext) }

    val textReplacements: TextReplacementManager by lazy {
        TextReplacementManager(database.textReplacementDao())
    }

    val offlineDictionaries: StarDictManager by lazy { StarDictManager(appContext) }

    val readerFonts: ReaderFontManager by lazy { ReaderFontManager(appContext) }

    val readingStatsTracker: ReadingStatsTracker by lazy {
        ReadingStatsTracker(database.readingStatDao()).also {
            it.onSessionRecorded = { WidgetUpdater.requestUpdate(appContext) }
            it.isPaused = { themePreferences.incognito.value }
        }
    }

    val chapterPrefetcher: ChapterPrefetcher by lazy { ChapterPrefetcher(repository) }

    val networkMonitor: NetworkMonitor by lazy { NetworkMonitor(appContext) }

    val backupManager: BackupManager by lazy {
        BackupManager(appContext, repository).also {
            it.textReplacements = textReplacements
            it.readingStatsTracker = readingStatsTracker
        }
    }
}

class IngestionContainer(
    private val appContext: Context,
    private val appScope: CoroutineScope,
    private val storage: StorageContainer
) {
    val updateChecker: UpdateChecker by lazy { UpdateChecker(appContext) }

    val siteProfileStore: SiteProfileStore by lazy {
        SiteProfileStore(storage.database.siteProfileDao())
    }

    val domExtractionEngine: DomExtractionEngine by lazy {
        DomExtractionEngine()
    }

    val siteProfileValidator: SiteProfileValidator by lazy {
        SiteProfileValidator(domExtractionEngine)
    }

    val jsPluginAdapter: JsPluginAdapter by lazy { JsPluginAdapter() }

    val ingestionCoordinator: IngestionCoordinator by lazy {
        IngestionCoordinator(
            profileStore = siteProfileStore,
            extractionEngine = domExtractionEngine,
            jsPluginAdapter = jsPluginAdapter,
            versionStore = storage.chapterVersionStore
        )
    }

    fun initializeSources() {
        WebViewSupport.init(appContext)
        PluginManager.init(appContext)
        appScope.launch(Dispatchers.IO) {
            SourceHealthStore.load(appContext)
            ingestionCoordinator.registerAllSiteProfiles()
        }
        SourceHealthWorker.schedule(appContext, true)
    }
}

class AiContainer(
    private val appContext: Context,
    private val storage: StorageContainer,
    private val secretVault: SecretVault = SecretVaultFactory.create(appContext)
) {
    val translationSettings: TranslationSettings by lazy {
        TranslationSettings(appContext, secretVault)
    }

    val llmGateway: LlmGateway by lazy {
        SettingsLlmGateway(translationSettings)
    }

    val aiSiteAnalyzer: AiSiteAnalyzer by lazy {
        AiSiteAnalyzer(llmGateway)
    }

    val novelMemoryStore: NovelMemoryStore by lazy {
        NovelMemoryStore(storage.database.novelMemoryDao())
    }

    val novelMemoryUpdater: NovelMemoryUpdater by lazy {
        NovelMemoryUpdater(
            llmGateway = llmGateway,
            memoryStore = novelMemoryStore,
            contentResolver = storage.chapterContentResolver,
            database = storage.database
        )
    }

    val translations: TranslationManager by lazy {
        TranslationManager(
            dao = storage.database.translationDao(),
            settings = translationSettings,
            versionStore = storage.chapterVersionStore,
            memoryStore = novelMemoryStore,
            chapterFetcher = storage.repository::getChapterContent
        )
    }

    val readerAssistant: ReaderAssistant by lazy {
        ReaderAssistant(
            settings = translationSettings,
            chapters = storage.database.chapterDao(),
            repository = storage.repository,
            versionStore = storage.chapterVersionStore
        )
    }
}

class SpeechContainer(
    private val appContext: Context,
    private val storage: StorageContainer
) {
    val pronunciationManager: PronunciationManager by lazy {
        PronunciationManager(storage.database.pronunciationDao())
    }

    val voiceCasting: VoiceCasting by lazy {
        VoiceCasting(
            appContext,
            storage.database.codexDao(),
            storage.database.translationDao()
        )
    }

    val ttsManager: TTSManager by lazy {
        TTSManager(appContext).also {
            it.pronunciationManager = pronunciationManager
            it.textReplacements = storage.textReplacements
            it.voiceCasting = voiceCasting
        }
    }

    val m4bBuilder: M4BAudiobookBuilder by lazy { M4BAudiobookBuilder(appContext) }

    val audioExporter: AudioExporter by lazy { AudioExporter(appContext, ttsManager) }
}
