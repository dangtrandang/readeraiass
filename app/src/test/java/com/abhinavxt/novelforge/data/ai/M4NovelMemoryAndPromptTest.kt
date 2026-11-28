package com.abhinavxt.novelforge.data.ai

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.ai.memory.NovelMemoryEntity
import com.abhinavxt.novelforge.data.ai.memory.NovelMemoryPromptBuilder
import com.abhinavxt.novelforge.data.ai.memory.NovelMemoryStore
import com.abhinavxt.novelforge.data.ai.memory.NovelMemoryUpdater
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.infra.llm.LlmGateway
import com.abhinavxt.novelforge.data.infra.llm.SettingsLlmGateway
import com.abhinavxt.novelforge.data.ingestion.DomExtractionEngine
import com.abhinavxt.novelforge.data.ingestion.IngestionCoordinator
import com.abhinavxt.novelforge.data.ingestion.SiteProfile
import com.abhinavxt.novelforge.data.ingestion.SiteProfileStatus
import com.abhinavxt.novelforge.data.ingestion.SiteProfileStore
import com.abhinavxt.novelforge.data.storage.AudioCacheStore
import com.abhinavxt.novelforge.data.storage.ChapterVersionKind
import com.abhinavxt.novelforge.data.storage.ChapterVersionProvenance
import com.abhinavxt.novelforge.data.storage.ChapterVersionStore
import com.abhinavxt.novelforge.data.storage.DiskChapterStorage
import com.abhinavxt.novelforge.data.translation.AiTranslator
import com.abhinavxt.novelforge.data.translation.ChapterTranslator
import com.abhinavxt.novelforge.data.translation.Term
import com.abhinavxt.novelforge.data.translation.TranslationManager
import com.abhinavxt.novelforge.data.translation.TranslationSettings
import com.abhinavxt.novelforge.data.translation.TranslationText
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class M4NovelMemoryAndPromptTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var versionStore: ChapterVersionStore
    private lateinit var memoryStore: NovelMemoryStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val disk = DiskChapterStorage(File(tempFolder.root, "chapter_store"))
        val audio = AudioCacheStore(File(tempFolder.root, "audio_cache"))
        versionStore = ChapterVersionStore(db, disk, audio)
        memoryStore = NovelMemoryStore(db.novelMemoryDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun novelMemoryStore_andPromptBuilder_injectsGlobalAndBookMemoryIntoAiTranslator() = runBlocking {
        val mem = NovelMemoryEntity(
            novelId = "n1",
            genre = "Mạt thế, Trọng sinh",
            styleGuide = "Dịch mượt, xưng cô/hắn",
            storySummary = "Hạ Kiều trọng sinh trước ngày tận thế và mở khóa không gian tích trữ.",
            characterNotes = "Hạ Kiều: nữ chính, xưng cô",
            customSystemPrompt = "Giữ nguyên tên riêng Hán Việt."
        )
        memoryStore.save(mem)
        val loaded = memoryStore.get("n1")
        assertNotNull(loaded)
        assertEquals("Mạt thế, Trọng sinh", loaded!!.genre)

        val extra = NovelMemoryPromptBuilder.build("Global rule: tự nhiên.", loaded)
        var capturedSystemPrompt = ""
        val translator = AiTranslator(
            targetLanguage = "Vietnamese",
            extraSystemPrompt = extra
        ) { system, _ ->
            capturedSystemPrompt = system
            """{"paragraphs": ["Đau quá!"], "new_terms": []}"""
        }

        val reply = translator.translate(listOf("好痛！"), emptyList())
        assertEquals(listOf("Đau quá!"), reply.paragraphs)
        assertTrue(capturedSystemPrompt.contains("Global rule: tự nhiên."))
        assertTrue(capturedSystemPrompt.contains("Mạt thế, Trọng sinh"))
        assertTrue(capturedSystemPrompt.contains("Hạ Kiều trọng sinh"))
        assertTrue(capturedSystemPrompt.contains("Giữ nguyên tên riêng Hán Việt."))
    }

    @Test
    fun novelMemoryUpdater_generatesMemoryAndPreservesCustomPrompt() = runBlocking {
        db.novelDao().insertNovel(
            NovelEntity(
                id = "n2",
                title = "末世囤货",
                author = "张穆九",
                coverUrl = null,
                description = "重生到末世当天开启空间囤货。",
                source = "biquge.tw",
                status = "Completed",
                totalChapters = 1
            )
        )
        db.chapterDao().insertChapters(
            listOf(ChapterEntity("c1", "n2", 1, "第1章 重生", "https://biquge.tw/1.html"))
        )
        versionStore.saveOriginal(
            novelId = "n2",
            chapterId = "c1",
            title = "第1章 重生",
            content = "贺乔重生回到末世前夕。",
            provenance = ChapterVersionProvenance.FRESH_INGESTION,
            makeActiveIfNone = true
        )
        memoryStore.save(NovelMemoryEntity(novelId = "n2", customSystemPrompt = "Keep my custom rule"))

        val fakeGateway = object : LlmGateway {
            override fun isConfigured(): Boolean = true
            override suspend fun complete(systemPrompt: String, userPrompt: String): String =
                """{"genre":"Mạt thế","styleGuide":"Nhịp nhanh","storySummary":"Hạ Kiều trọng sinh.","characterNotes":"Hạ Kiều: nữ chính"}"""
        }

        val updater = NovelMemoryUpdater(fakeGateway, memoryStore, versionStore, db)
        val res = updater.generateOrUpdate("n2", "Vietnamese")
        assertTrue(res is NovelMemoryUpdater.UpdateResult.Success)
        val saved = memoryStore.get("n2")!!
        assertEquals("Mạt thế", saved.genre)
        assertEquals("Keep my custom rule", saved.customSystemPrompt)
    }

    @Test
    fun settingsLlmGateway_retriesOn429RateLimit() = runBlocking {
        var attempts = 0
        val settings = TranslationSettings(context)
        val gateway = SettingsLlmGateway(
            settings = settings,
            maxRetries = 2,
            initialBackoffMs = 1L,
            delayFn = { /* no-op in test */ },
            invoker = { _, _ ->
                attempts++
                if (attempts < 3) throw RuntimeException("HTTP 429 rate-limit exceeded")
                "OK"
            }
        )

        val result = gateway.complete("sys", "usr")
        assertEquals("OK", result)
        assertEquals(3, attempts)
    }

    @Test
    fun ingestionCoordinator_invalidatesSiteProfileAfterConsecutiveFailures() = runBlocking {
        val profileStore = SiteProfileStore(db.siteProfileDao())
        val coordinator = IngestionCoordinator(
            profileStore = profileStore,
            extractionEngine = DomExtractionEngine(),
            invalidationThreshold = 3
        )
        val saved = coordinator.saveAndRegisterProfile(
            SiteProfile(domain = "broken.test", verificationStatus = SiteProfileStatus.VERIFIED)
        )

        assertFalse(coordinator.recordExtractionFailure(saved))
        assertFalse(coordinator.recordExtractionFailure(saved))
        assertTrue(coordinator.recordExtractionFailure(saved))

        val reloaded = profileStore.getForDomain("broken.test")
        assertEquals(SiteProfileStatus.INVALIDATED, reloaded?.verificationStatus)
    }

    @Test
    fun characterNameEnforcement_extractsMemoryMappingsAndFixesMistranslatedOutput() = runBlocking {
        val mem = NovelMemoryEntity(
            novelId = "n3",
            characterNotes = """
                - 贺乔 = Hạ Kiều (nữ chính, cô)
                - Hà Kiều -> Hạ Kiều
                - Hạ Kiều: tính cách quyết đoán, lạnh lùng
            """.trimIndent()
        )
        val extracted = NovelMemoryPromptBuilder.extractCharacterTerms(mem)
        // Colon prose line is ignored; explicit '=' CJK and '->' override are extracted cleanly.
        assertEquals(
            listOf(
                Term("贺乔", "Hạ Kiều", "nữ chính, cô"),
                Term("Hà Kiều", "Hạ Kiều", "")
            ),
            extracted
        )

        // Even if the LLM drifts ("Hà Kiều") or leaves raw CJK ("贺乔"), post-enforcement fixes both,
        // and conflicting new_terms attempting to redefine known names are rejected.
        val translator = AiTranslator(
            targetLanguage = "Vietnamese",
            extraSystemPrompt = NovelMemoryPromptBuilder.build("", mem)
        ) { _, _ ->
            """
            {
              "paragraphs": ["Hà Kiều mỉm cười, ánh mắt của 贺乔 rất bình tĩnh."],
              "new_terms": [
                {"source": "贺乔", "target": "Hà Kiều", "note": "already defined by user"},
                {"source": "Hạ Kiều", "target": "Kiều Nhi", "note": "must not remap canonical target"}
              ]
            }
            """.trimIndent()
        }

        val reply = translator.translate(listOf("贺乔笑了，贺乔的眼神很平静。"), extracted)
        assertEquals(
            listOf("Hạ Kiều mỉm cười, ánh mắt của Hạ Kiều rất bình tĩnh."),
            reply.paragraphs
        )
        assertTrue(reply.newTerms.isEmpty())
    }

    @Test
    fun versionedTranslation_restoreBookAndRetranslateChapter_usesUpdatedGlossary() = runBlocking {
        db.novelDao().insertNovel(
            NovelEntity("n4", "Book", "", null, "", "src", "", 1, translate = true)
        )
        db.chapterDao().insertChapter(
            ChapterEntity("c1", "n4", 1, "第1章", "url", isDownloaded = true, content = null)
        )
        versionStore.saveOriginal(
            novelId = "n4",
            chapterId = "c1",
            title = "第1章",
            content = "贺乔笑了。",
            provenance = ChapterVersionProvenance.FRESH_INGESTION,
            makeActiveIfNone = true
        )

        var aiCalls = 0
        val manager = TranslationManager(
            dao = db.translationDao(),
            settings = null,
            versionStore = versionStore,
            memoryStore = memoryStore
        ) { _, _ ->
            ChapterTranslator { paragraphs, glossary ->
                aiCalls++
                val name = glossary.firstOrNull { it.source == "贺乔" }?.target ?: "Hà Kiều"
                TranslationText.Reply(
                    paragraphs = paragraphs.mapIndexed { idx, _ ->
                        if (idx == 0) "Chương 1" else "$name mỉm cười."
                    },
                    newTerms = listOf(Term("贺乔", name, "female"))
                )
            } to TranslationManager.ENGINE_AI
        }

        // First translation produces "Hà Kiều" and caches it.
        assertEquals("Hà Kiều mỉm cười.", manager.translateChapter("n4", "c1", "贺乔笑了。"))
        assertEquals(1, aiCalls)
        assertEquals(emptyList<String>(), manager.untranslatedChapters("n4"))
        assertEquals(1, manager.translatedChaptersCount("n4"))

        // User fixes Glossary -> "Hạ Kiều" and forces retranslate on c1 without restoring whole book.
        val term = db.translationDao().getGlossary("n4").single()
        manager.saveTerm(term.copy(target = "Hạ Kiều"))
        val retranslated = manager.retranslateChapter("n4", "c1")
        assertEquals("Hạ Kiều mỉm cười.", retranslated)
        assertEquals(2, aiCalls)
        assertEquals("Hạ Kiều mỉm cười.", versionStore.resolveActive("c1")!!.content)

        // Restoring book puts c1 back into untranslatedChapters(), and translating again calls AI fresh.
        assertEquals(1, manager.restoreBook("n4"))
        assertEquals(ChapterVersionKind.ORIGINAL, versionStore.resolveActive("c1")!!.kind)
        assertEquals(listOf("c1"), manager.untranslatedChapters("n4"))
        assertEquals(0, manager.translatedChaptersCount("n4"))

        manager.saveTerm(db.translationDao().getGlossary("n4").single().copy(target = "Hạ Kiều Nữ Vương"))
        assertEquals("Hạ Kiều Nữ Vương mỉm cười.", manager.translateChapter("n4", "c1", "贺乔笑了。"))
        assertEquals(3, aiCalls)
    }

    @Test
    fun translateChapterRange_fetchesUndownloadedInRangeOnly_andSkipsOutsideRange() = runBlocking {
        db.novelDao().insertNovel(
            NovelEntity("n5", "Book 5", "", null, "", "src", "", 3, translate = true)
        )
        db.chapterDao().insertChapters(
            listOf(
                ChapterEntity("n5_c1", "n5", 1, "Ch 1", "https://ex/1"),
                ChapterEntity("n5_c2", "n5", 2, "Ch 2", "https://ex/2"),
                ChapterEntity("n5_c3", "n5", 3, "Ch 3", "https://ex/3")
            )
        )

        val fetchedIds = mutableListOf<String>()
        val manager = TranslationManager(
            dao = db.translationDao(),
            settings = null,
            versionStore = versionStore,
            memoryStore = memoryStore,
            chapterFetcher = { _, chId, _ ->
                fetchedIds += chId
                "Raw content for $chId"
            }
        ) { _, _ ->
            ChapterTranslator { paragraphs, _ ->
                TranslationText.Reply(paragraphs.map { "VN: $it" }, emptyList())
            } to TranslationManager.ENGINE_AI
        }

        manager.translateChapterRange("n5", fromChapter = 1, toChapter = 2, forceRetranslate = false)
        // Wait briefly for IO coroutine to finish the 2 in-memory translations
        val deadline = System.currentTimeMillis() + 5_000L
        while (manager.bulk.value?.running != false && System.currentTimeMillis() < deadline) {
            kotlinx.coroutines.delay(20)
        }

        assertEquals(listOf("n5_c1", "n5_c2"), fetchedIds)
        assertEquals(2, manager.translatedChaptersCount("n5"))
        assertEquals("VN: Raw content for n5_c2", versionStore.resolveActive("n5_c2")!!.content)
    }
}
