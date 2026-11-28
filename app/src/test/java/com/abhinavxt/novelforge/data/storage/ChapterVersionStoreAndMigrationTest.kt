package com.abhinavxt.novelforge.data.storage

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.ChapterOriginalEntity
import com.abhinavxt.novelforge.data.database.NovelEntity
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
class ChapterVersionStoreAndMigrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var diskDir: File
    private lateinit var disk: DiskChapterStorage
    private lateinit var store: ChapterVersionStore
    private lateinit var migrator: ChapterStorageMigrator

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        diskDir = tempFolder.newFolder("chapter_store")
        disk = DiskChapterStorage(diskDir)
        store = ChapterVersionStore(db, disk)
        migrator = ChapterStorageMigrator(db, store, disk, batchSize = 2)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `stores multiple versions without overwriting original and indexes only active version in fts`() = runBlocking {
        val orig = store.saveOriginal(
            novelId = "n1",
            chapterId = "c1",
            title = "Raw Title",
            content = "AlphaOriginalToken unique prose"
        )
        val trans = store.saveTranslated(
            novelId = "n1",
            chapterId = "c1",
            title = "Translated Title",
            content = "BetaTranslatedToken fluent prose",
            engineMeta = "ai:claude"
        )

        // Active is TRANSLATED; ORIGINAL remains intact on disk
        val active = store.resolveActive("c1")
        assertNotNull(active)
        assertEquals(ChapterVersionKind.TRANSLATED, active!!.kind)
        assertEquals("BetaTranslatedToken fluent prose", active.content)
        assertFalse(active.fromLegacyFallback)

        val resolvedOrig = store.resolveVersion("c1", ChapterVersionKind.ORIGINAL)
        assertEquals("AlphaOriginalToken unique prose", resolvedOrig?.content)

        // Method A FTS: only active version (TRANSLATED) is indexed
        assertEquals(1, store.searchActiveFts("BetaTranslatedToken").size)
        assertEquals(0, store.searchActiveFts("AlphaOriginalToken").size)

        // Switching active back to ORIGINAL updates FTS atomically
        assertTrue(store.setActiveVersion("c1", orig.versionId))
        assertEquals(ChapterVersionKind.ORIGINAL, store.resolveActive("c1")?.kind)
        assertEquals(1, store.searchActiveFts("AlphaOriginalToken").size)
        assertEquals(0, store.searchActiveFts("BetaTranslatedToken").size)

        // saveEditedVersion must reject ORIGINAL
        var threw = false
        try {
            store.saveEditedVersion("n1", "c1", ChapterVersionKind.ORIGINAL, "x", "y")
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
        assertEquals(2, store.listVersions("c1").size)
        assertEquals(trans.versionId, store.resolveVersion("c1", ChapterVersionKind.TRANSLATED)?.versionId)
    }

    @Test
    fun `migrates all four legacy cases, preserves legacy tables, supports resume and idempotent rerun`() = runBlocking {
        db.novelDao().insertNovel(
            NovelEntity(
                id = "n1",
                title = "Novel 1",
                author = "Auth",
                coverUrl = "",
                description = "",
                source = "local",
                status = "Ongoing",
                totalChapters = 4
            )
        )

        // Case 1: Untranslated chapter (no chapter_originals row)
        db.chapterDao().insertChapter(
            ChapterEntity(
                id = "c1", novelId = "n1", number = 1, title = "Ch 1",
                url = "u1", isDownloaded = true, content = "Untranslated raw text"
            )
        )

        // Case 2: Translated chapter (hashCode matches translatedHash)
        val c2Translated = "Ban dich tieng Viet chuong 2"
        db.chapterDao().insertChapter(
            ChapterEntity(
                id = "c2", novelId = "n1", number = 2, title = "Chuong 2",
                url = "u2", isDownloaded = true, content = c2Translated
            )
        )
        db.translationDao().saveOriginal(
            ChapterOriginalEntity(
                chapterId = "c2", novelId = "n1",
                original = "第二章 原文内容",
                translatedHash = c2Translated.hashCode(),
                engine = "ai", translatedAt = 100L, originalTitle = "第二章"
            )
        )

        // Case 3: Hash mismatch (must NOT misclassify chapters.content as ORIGINAL)
        db.chapterDao().insertChapter(
            ChapterEntity(
                id = "c3", novelId = "n1", number = 3, title = "Ch 3 Modified",
                url = "u3", isDownloaded = true, content = "Locally altered content"
            )
        )
        db.translationDao().saveOriginal(
            ChapterOriginalEntity(
                chapterId = "c3", novelId = "n1",
                original = "第三章 真正原文",
                translatedHash = "some old translation".hashCode(),
                engine = "ai", translatedAt = 100L, originalTitle = "第三章"
            )
        )

        // Case 4: Not downloaded (content == null)
        db.chapterDao().insertChapter(
            ChapterEntity(
                id = "c4", novelId = "n1", number = 4, title = "Ch 4 Empty",
                url = "u4", isDownloaded = false, content = null
            )
        )

        // Run 1 batch (batchSize = 2 -> processes c1 and c2, then pauses)
        val firstRun = migrator.migrate(maxBatches = 1)
        assertEquals(MigrationStatus.RUNNING, firstRun.status)
        assertEquals(2, firstRun.processedCount)

        // Resume to completion (processes c3; c4 has null content so skipped)
        val finalRun = migrator.migrate()
        assertEquals(MigrationStatus.COMPLETED, finalRun.status)
        assertEquals(3, finalRun.processedCount)
        assertEquals(2, finalRun.migratedOriginals) // Only c2 & c3 have verified chapter_originals
        assertEquals(1, finalRun.migratedTranslated)
        assertEquals(1, finalRun.flaggedMismatchCount)

        // Verify Case 1: without chapter_originals, MUST be UNVERIFIED_ACTIVE (never misclassified as ORIGINAL)
        val r1 = store.resolveActive("c1")!!
        assertEquals(ChapterVersionKind.UNVERIFIED_ACTIVE, r1.kind)
        assertEquals("Untranslated raw text", r1.content)
        assertEquals(ChapterVersionProvenance.LEGACY_CHAPTER_CONTENT, store.listVersions("c1").single().provenance)
        assertTrue(store.listVersions("c1").none { it.kind == ChapterVersionKind.ORIGINAL })

        // Verify Case 2
        val r2Active = store.resolveActive("c2")!!
        assertEquals(ChapterVersionKind.TRANSLATED, r2Active.kind)
        assertEquals(c2Translated, r2Active.content)
        val r2Orig = store.resolveVersion("c2", ChapterVersionKind.ORIGINAL)!!
        assertEquals("第二章 原文内容", r2Orig.content)
        assertEquals("第二章", r2Orig.title)

        // Verify Case 3: ORIGINAL is preserved from chapter_originals; active is UNVERIFIED_ACTIVE
        val r3Active = store.resolveActive("c3")!!
        assertEquals(ChapterVersionKind.UNVERIFIED_ACTIVE, r3Active.kind)
        assertEquals("Locally altered content", r3Active.content)
        val r3Orig = store.resolveVersion("c3", ChapterVersionKind.ORIGINAL)!!
        assertEquals("第三章 真正原文", r3Orig.content)

        // Verify legacy tables are 100% untouched
        assertEquals(c2Translated, db.chapterDao().getChapterById("c2")?.content)
        assertEquals("第二章 原文内容", db.translationDao().getOriginal("c2")?.original)
        assertEquals("第三章 真正原文", db.translationDao().getOriginal("c3")?.original)

        // SHA-256 verification on disk passes 100%
        val verify = migrator.verifyAllOnDisk()
        assertTrue(verify.allPassed)
        assertEquals(5, verify.totalChecked)

        // Idempotent rerun creates 0 duplicates
        migrator.resetCheckpointForRerun()
        val rerun = migrator.migrate()
        assertEquals(MigrationStatus.COMPLETED, rerun.status)
        assertEquals(5, db.chapterVersionDao().getAllVersions().size)
    }

    @Test
    fun `missing disk file triggers dual-read fallback and repair marks MISSING_FILE`() = runBlocking {
        db.chapterDao().insertChapter(
            ChapterEntity(
                id = "c1", novelId = "n1", number = 1, title = "Ch 1",
                url = "u1", isDownloaded = true, content = "Legacy intact fallback"
            )
        )
        val orig = store.saveOriginal("n1", "c1", "Ch 1", "Disk version text")
        val row = db.chapterVersionDao().getByVersionId(orig.versionId)!!

        // Simulate missing disk file
        assertTrue(disk.deleteFile(row.relativePath))

        // Dual-read falls back cleanly to legacy chapters.content
        val resolved = store.resolveActive("c1")!!
        assertTrue(resolved.fromLegacyFallback)
        assertEquals("Legacy intact fallback", resolved.content)

        // Repair marks metadata MISSING_FILE
        assertEquals(ChapterFileState.MISSING_FILE.name, db.chapterVersionDao().getByVersionId(orig.versionId)?.fileState)
    }

    @Test
    fun `crash recovery repairs dirty fts and rollback preserves non-migration versions`() = runBlocking {
        db.chapterDao().insertChapter(
            ChapterEntity(
                id = "c1", novelId = "n1", number = 1, title = "Ch 1",
                url = "u1", isDownloaded = true, content = "RollbackSafeProse"
            )
        )
        migrator.migrate()
        val activeRow = db.chapterVersionDao().getActiveVersion("c1")!!

        // Also create a non-migration version (e.g. freshly ingested chapter c_new)
        val nonMigrated = store.saveOriginal(
            novelId = "n2",
            chapterId = "c_new",
            title = "New Ch",
            content = "FreshlyIngestedProse",
            provenance = ChapterVersionProvenance.FRESH_INGESTION
        )
        val nonMigratedRow = db.chapterVersionDao().getByVersionId(nonMigrated.versionId)!!

        // Simulate dirty FTS state after interrupted switch
        db.chapterVersionDao().deleteFtsForChapter("c1")
        db.chapterVersionDao().setFtsDirty(activeRow.versionId, true)
        assertEquals(0, store.searchActiveFts("RollbackSafeProse").size)

        val repair = store.verifyAndRepairStorage(gracePeriodMs = 0L)
        assertEquals(1, repair.repairedFtsCount)
        assertEquals(1, store.searchActiveFts("RollbackSafeProse").size)

        // Default rollback (purgeMigratedData = false): disables version store, keeps disk & metadata intact
        migrator.rollback()
        assertFalse(store.versionStoreEnabled)
        assertEquals(MigrationStatus.ROLLED_BACK.name, db.chapterVersionDao().getMigrationState()?.status)
        assertEquals(2, db.chapterVersionDao().getAllVersions().size)
        assertTrue(disk.exists(activeRow.relativePath))
        assertTrue(disk.exists(nonMigratedRow.relativePath))

        val afterRollback = store.resolveActive("c1")!!
        assertTrue(afterRollback.fromLegacyFallback)
        assertEquals("RollbackSafeProse", afterRollback.content)

        // Targeted purge rollback: removes ONLY migration records + files, preserving non-migration versions
        migrator.rollback(purgeMigratedData = true)
        assertEquals(1, db.chapterVersionDao().getAllVersions().size)
        assertFalse(disk.exists(activeRow.relativePath))
        assertTrue(disk.exists(nonMigratedRow.relativePath))
        assertEquals(nonMigrated.versionId, db.chapterVersionDao().getByVersionId(nonMigrated.versionId)?.versionId)
        assertEquals("FreshlyIngestedProse", disk.read(nonMigratedRow.relativePath))
    }
}
