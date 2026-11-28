package com.abhinavxt.novelforge.data.storage

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.DownloadQueue
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.ReadChapterCleanup
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.DownloadQueueEntity
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.translation.ChapterTranslator
import com.abhinavxt.novelforge.data.translation.TranslationManager
import com.abhinavxt.novelforge.data.translation.TranslationText
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class M2ConsumerMigrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var disk: DiskChapterStorage
    private lateinit var store: ChapterVersionStore
    private lateinit var repository: NovelRepository
    private lateinit var migrator: ChapterStorageMigrator

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        disk = DiskChapterStorage(tempFolder.newFolder("m2_chapter_store"))
        store = ChapterVersionStore(db, disk)
        repository = NovelRepository(database = db, versionStore = store)
        migrator = ChapterStorageMigrator(db, store, disk, batchSize = 1)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun seedNovelAndChapter(
        novelId: String = "n1",
        chapterId: String = "c1",
        number: Int = 1,
        title: String = "Chapter 1",
        legacyContent: String? = null
    ) {
        db.novelDao().insertNovel(
            NovelEntity(
                id = novelId, title = "Test Novel", author = "Author",
                coverUrl = "", description = "", source = "online",
                status = "Ongoing", totalChapters = 1
            )
        )
        db.chapterDao().insertChapter(
            ChapterEntity(
                id = chapterId, novelId = novelId, number = number,
                title = title, url = "https://example.com/$chapterId",
                isDownloaded = legacyContent != null, content = legacyContent
            )
        )
    }

    @Test
    fun `download queue saves ORIGINAL to version store without mutating chapters content`() = runBlocking {
        seedNovelAndChapter(legacyContent = null)
        val queue = DownloadQueue(db.downloadQueueDao(), db.chapterDao(), store)
        val row = DownloadQueueEntity(
            chapterId = "c1", novelId = "n1", novelTitle = "Test Novel",
            chapterNumber = 1, chapterTitle = "Chapter 1", chapterUrl = "https://example.com/c1"
        )
        db.downloadQueueDao().insertAll(listOf(row))

        val outcome = queue.attempt(row) { "DownloadedFreshOriginalProse" }
        assertEquals(DownloadQueue.Outcome.Done, outcome)

        // Legacy chapters.content stays null; isDownloaded metadata is true
        val entity = db.chapterDao().getChapterById("c1")!!
        assertTrue(entity.isDownloaded)
        assertNull(entity.content)

        // Repository & ContentResolver read the active Disk version seamlessly
        assertEquals("DownloadedFreshOriginalProse", repository.getDownloadedChapterContent("c1"))
        val resolved = repository.resolveActiveChapterContent("c1")!!
        assertEquals(ChapterVersionKind.ORIGINAL, resolved.kind)
        assertFalse(resolved.fromLegacyFallback)
    }

    @Test
    fun `translation creates separate TRANSLATED version, keeps ORIGINAL intact, and syncs Method-A FTS`() = runBlocking {
        seedNovelAndChapter(title = "Raw Title", legacyContent = null)
        store.saveOriginal("n1", "c1", "Raw Title", "UniqueRawKeyword original text")

        val fakeTranslator = ChapterTranslator { paragraphs, _ ->
            TranslationText.Reply(
                paragraphs = paragraphs.map {
                    if (it == "Raw Title") "Tieu De Dich" else "UniqueTranslatedKeyword ban dich tieng Viet"
                },
                newTerms = emptyList()
            )
        }
        val translations = TranslationManager(
            dao = db.translationDao(),
            settings = null,
            translatorFor = { _, _ -> fakeTranslator to TranslationManager.ENGINE_AI },
            versionStore = store
        )

        val translated = translations.translateChapter("n1", "c1", "UniqueRawKeyword original text")
        assertEquals("UniqueTranslatedKeyword ban dich tieng Viet", translated)

        // Active version is TRANSLATED with translated title; ORIGINAL is untouched
        val active = repository.resolveActiveChapterContent("c1")!!
        assertEquals(ChapterVersionKind.TRANSLATED, active.kind)
        assertEquals("Tieu De Dich", active.title)
        assertEquals("UniqueTranslatedKeyword ban dich tieng Viet", active.content)

        val original = store.resolveVersion("c1", ChapterVersionKind.ORIGINAL)!!
        assertEquals("Raw Title", original.title)
        assertEquals("UniqueRawKeyword original text", original.content)

        // Method-A FTS indexes ONLY active version (TRANSLATED)
        assertEquals(1, repository.searchDownloadedContent("UniqueTranslatedKeyword").size)
        assertEquals(0, repository.searchDownloadedContent("UniqueRawKeyword").size)

        // ReadChapterCleanup protects chapters that have a non-original (TRANSLATED) version
        db.chapterDao().markChapterDownloadedMetadataOnly("c1")
        val cleanup = ReadChapterCleanup(db, store)
        assertFalse(cleanup.clean("n1", "c1", readingChapterId = "c2", enabled = true))

        // Restore book switches active back to ORIGINAL and updates FTS immediately
        assertEquals(1, translations.restoreBook("n1"))
        val afterRestore = repository.resolveActiveChapterContent("c1")!!
        assertEquals(ChapterVersionKind.ORIGINAL, afterRestore.kind)
        assertEquals("UniqueRawKeyword original text", afterRestore.content)
        assertEquals(1, repository.searchDownloadedContent("UniqueRawKeyword").size)
        assertEquals(0, repository.searchDownloadedContent("UniqueTranslatedKeyword").size)
    }

    @Test
    fun `highlights store versionId while legacy highlights remain intact`() = runBlocking {
        seedNovelAndChapter(legacyContent = null)
        val orig = store.saveOriginal("n1", "c1", "Ch 1", "Hello world paragraph")

        // Legacy highlight (versionId = null)
        val legacyId = repository.addHighlight(
            novelId = "n1", chapterId = "c1", chapterNumber = 1, chapterTitle = "Ch 1",
            paragraphIndex = 0, startOffset = 0, endOffset = 5, selectedText = "Hello"
        )
        // New version-bound highlight
        val versionedId = repository.addHighlight(
            novelId = "n1", chapterId = "c1", chapterNumber = 1, chapterTitle = "Ch 1",
            paragraphIndex = 0, startOffset = 6, endOffset = 11, selectedText = "world",
            versionId = orig.versionId
        )

        val all = db.highlightDao().getHighlightsForNovelOnce("n1")
        assertEquals(2, all.size)
        assertNull(all.first { it.id == legacyId }.versionId)
        assertEquals(orig.versionId, all.first { it.id == versionedId }.versionId)
    }

    @Test
    fun `dual read falls back to legacy content when unmigrated or rolled back`() = runBlocking {
        seedNovelAndChapter(legacyContent = "LegacyUnmigratedContent")

        // Before migration -> dual-read serves legacy content
        val before = repository.resolveActiveChapterContent("c1")!!
        assertTrue(before.fromLegacyFallback)
        assertEquals("LegacyUnmigratedContent", before.content)

        // After migration -> serves from Disk (.txt.gz)
        assertEquals(MigrationStatus.COMPLETED, migrator.migrate().status)
        val after = repository.resolveActiveChapterContent("c1")!!
        assertFalse(after.fromLegacyFallback)
        assertEquals("LegacyUnmigratedContent", after.content)

        // After rollback -> dual-read seamlessly serves intact legacy chapters.content
        migrator.rollback()
        val afterRollback = repository.resolveActiveChapterContent("c1")!!
        assertTrue(afterRollback.fromLegacyFallback)
        assertEquals("LegacyUnmigratedContent", afterRollback.content)
    }
}
