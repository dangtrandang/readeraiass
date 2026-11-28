package com.abhinavxt.novelforge.data.storage

import androidx.room.withTransaction
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException

/**
 * Resumable, batched background migration runner from legacy Room storage
 * (`chapters.content` + `chapter_originals`) into [ChapterVersionStore] (`.txt.gz` on Disk).
 *
 * Safety invariants:
 * - NEVER modifies or deletes `chapters.content` or `chapter_originals`.
 * - Treats `translatedHash` (32-bit `String.hashCode()`) strictly as legacy evidence,
 *   recording provenance on every migrated version.
 * - Never classifies a hash-mismatched `chapters.content` as ORIGINAL (stores it as
 *   [ChapterVersionKind.UNVERIFIED_ACTIVE] while preserving `chapter_originals.original`
 *   as [ChapterVersionKind.ORIGINAL]).
 * - Fully idempotent and resumable via [ChapterMigrationStateEntity] checkpoints.
 * - Supports clean [rollback] back to legacy storage.
 */
class ChapterStorageMigrator(
    private val database: AppDatabase,
    private val store: ChapterVersionStore,
    private val disk: DiskChapterStorage,
    private val batchSize: Int = DEFAULT_BATCH_SIZE
) {
    data class RunSummary(
        val status: MigrationStatus,
        val processedCount: Int,
        val migratedOriginals: Int,
        val migratedTranslated: Int,
        val flaggedMismatchCount: Int,
        val lastError: String? = null
    )

    data class VerificationReport(
        val totalChecked: Int,
        val matchedSha256: Int,
        val failedVersionIds: List<String>
    ) {
        val allPassed: Boolean get() = failedVersionIds.isEmpty() && totalChecked == matchedSha256
    }

    private val versionDao: ChapterVersionDao = database.chapterVersionDao()

    /**
     * Runs or resumes migration in batches of [batchSize] chapters.
     * Pass [maxBatches] (e.g. in tests) to pause mid-run and test resume behavior.
     */
    suspend fun migrate(
        maxBatches: Int = Int.MAX_VALUE,
        onBatchComplete: (suspend (ChapterMigrationStateEntity) -> Unit)? = null
    ): RunSummary {
        var state = versionDao.getMigrationState() ?: ChapterMigrationStateEntity()
        if (state.status == MigrationStatus.COMPLETED.name) {
            return state.toSummary()
        }
        if (state.status == MigrationStatus.ROLLED_BACK.name) {
            state = ChapterMigrationStateEntity(status = MigrationStatus.RUNNING.name)
        } else {
            state = state.copy(
                status = MigrationStatus.RUNNING.name,
                lastError = null,
                updatedAt = System.currentTimeMillis()
            )
        }
        versionDao.saveMigrationState(state)

        var batchesRun = 0
        try {
            while (batchesRun < maxBatches) {
                val batch = versionDao.getLegacyChaptersBatch(state.lastProcessedChapterId, batchSize)
                if (batch.isEmpty()) {
                    state = state.copy(
                        status = MigrationStatus.COMPLETED.name,
                        lastError = null,
                        updatedAt = System.currentTimeMillis()
                    )
                    versionDao.saveMigrationState(state)
                    return state.toSummary()
                }

                for (row in batch) {
                    val outcome = migrateOneChapter(row)
                    state = state.copy(
                        lastProcessedChapterId = row.id,
                        processedCount = state.processedCount + 1,
                        migratedOriginals = state.migratedOriginals + outcome.originalsAdded,
                        migratedTranslated = state.migratedTranslated + outcome.translatedAdded,
                        flaggedMismatchCount = state.flaggedMismatchCount + outcome.mismatchesFlagged,
                        updatedAt = System.currentTimeMillis()
                    )
                }

                versionDao.saveMigrationState(state)
                onBatchComplete?.invoke(state)
                batchesRun++
            }
            return state.toSummary()
        } catch (e: CancellationException) {
            // Preserve last committed checkpoint so next run resumes cleanly.
            versionDao.saveMigrationState(
                state.copy(
                    status = MigrationStatus.IDLE.name,
                    updatedAt = System.currentTimeMillis()
                )
            )
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Migration batch failed at ${state.lastProcessedChapterId}", e)
            state = state.copy(
                status = MigrationStatus.FAILED.name,
                lastError = e.message ?: e::class.java.simpleName,
                updatedAt = System.currentTimeMillis()
            )
            versionDao.saveMigrationState(state)
            return state.toSummary()
        }
    }

    /**
     * Resets the checkpoint to re-scan from the beginning without deleting migrated versions.
     * Existing versions with matching SHA-256 and disk file are skipped idempotently.
     */
    suspend fun resetCheckpointForRerun() {
        val current = versionDao.getMigrationState() ?: ChapterMigrationStateEntity()
        versionDao.saveMigrationState(
            current.copy(
                status = MigrationStatus.IDLE.name,
                lastProcessedChapterId = "",
                lastError = null,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    /**
     * Verifies SHA-256 of every migrated version on disk against its stored metadata hash.
     */
    suspend fun verifyAllOnDisk(): VerificationReport {
        val all = versionDao.getAllVersions()
        var matched = 0
        val failed = mutableListOf<String>()
        for (row in all) {
            if (disk.verifySha256(row.relativePath, row.sha256)) {
                matched++
            } else {
                failed.add(row.versionId)
            }
        }
        return VerificationReport(
            totalChecked = all.size,
            matchedSha256 = matched,
            failedVersionIds = failed
        )
    }

    /**
     * Safe rollback: disables version store so dual-read falls back immediately to
     * intact legacy `chapters.content` + `chapter_originals`.
     *
     * By default ([purgeMigratedData] = false), all Disk files and Room metadata are
     * preserved untouched. When [purgeMigratedData] = true, ONLY records created by
     * migration (matching [MIGRATION_PROVENANCES]) and their corresponding Disk files
     * are deleted — any non-migration versions (e.g. FRESH_INGESTION, AI_TRANSLATION,
     * USER_EDIT) remain completely intact.
     */
    suspend fun rollback(purgeMigratedData: Boolean = false) {
        store.versionStoreEnabled = false
        val filesToDelete = mutableListOf<String>()
        database.withTransaction {
            if (purgeMigratedData) {
                val migratedRows = versionDao.getByProvenances(MIGRATION_PROVENANCES)
                if (migratedRows.isNotEmpty()) {
                    val ids = migratedRows.map { it.versionId }
                    versionDao.deleteFtsByVersionIds(ids)
                    versionDao.deleteByVersionIds(ids)
                    filesToDelete.addAll(migratedRows.map { it.relativePath })
                }
            }
            versionDao.saveMigrationState(
                ChapterMigrationStateEntity(
                    status = MigrationStatus.ROLLED_BACK.name,
                    lastProcessedChapterId = "",
                    processedCount = 0,
                    migratedOriginals = 0,
                    migratedTranslated = 0,
                    flaggedMismatchCount = 0,
                    lastError = null,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
        for (path in filesToDelete) {
            disk.deleteFile(path)
        }
    }

    private data class ChapterOutcome(
        val originalsAdded: Int = 0,
        val translatedAdded: Int = 0,
        val mismatchesFlagged: Int = 0
    )

    private suspend fun migrateOneChapter(row: LegacyChapterRow): ChapterOutcome {
        val legacyOriginal = database.translationDao().getOriginal(row.id)

        // Case 1: No chapter_originals row -> do NOT auto-classify as ORIGINAL without proof;
        // store as UNVERIFIED_ACTIVE with LEGACY_CHAPTER_CONTENT provenance.
        if (legacyOriginal == null) {
            if (isAlreadyMigrated(row.id, ChapterVersionKind.UNVERIFIED_ACTIVE, row.content)) {
                return ChapterOutcome()
            }
            store.saveEditedVersion(
                novelId = row.novelId,
                chapterId = row.id,
                kind = ChapterVersionKind.UNVERIFIED_ACTIVE,
                title = row.title,
                content = row.content,
                engineMeta = null,
                provenance = ChapterVersionProvenance.LEGACY_CHAPTER_CONTENT,
                makeActive = true,
                versionId = "${row.id}__legacy_content"
            )
            return ChapterOutcome()
        }

        // Case 2 & Case 3: chapter_originals row exists -> preserve original text as ORIGINAL first.
        var originalsAdded = 0
        val originalTitle = legacyOriginal.originalTitle ?: row.title
        if (!isAlreadyMigrated(row.id, ChapterVersionKind.ORIGINAL, legacyOriginal.original)) {
            store.saveOriginal(
                novelId = row.novelId,
                chapterId = row.id,
                title = originalTitle,
                content = legacyOriginal.original,
                provenance = ChapterVersionProvenance.LEGACY_CHAPTER_ORIGINALS,
                makeActiveIfNone = false
            )
            originalsAdded = 1
        }

        val hashMatches = row.content.hashCode() == legacyOriginal.translatedHash
        if (hashMatches) {
            // Case 2: Hash matches legacy translatedHash -> store active TRANSLATED version.
            if (isAlreadyMigrated(row.id, ChapterVersionKind.TRANSLATED, row.content)) {
                return ChapterOutcome(originalsAdded = originalsAdded)
            }
            store.saveTranslated(
                novelId = row.novelId,
                chapterId = row.id,
                title = row.title,
                content = row.content,
                engineMeta = legacyOriginal.engine,
                provenance = ChapterVersionProvenance.LEGACY_HASH_MATCHED,
                makeActive = true,
                versionId = "${row.id}__translated_legacy"
            )
            return ChapterOutcome(originalsAdded = originalsAdded, translatedAdded = 1)
        } else {
            // Case 3: Hash mismatch -> NEVER overwrite ORIGINAL; preserve active text separately.
            Logger.w(
                TAG,
                "Legacy translatedHash mismatch for chapter ${row.id}; preserving as UNVERIFIED_ACTIVE"
            )
            if (isAlreadyMigrated(row.id, ChapterVersionKind.UNVERIFIED_ACTIVE, row.content)) {
                return ChapterOutcome(originalsAdded = originalsAdded)
            }
            store.saveEditedVersion(
                novelId = row.novelId,
                chapterId = row.id,
                kind = ChapterVersionKind.UNVERIFIED_ACTIVE,
                title = row.title,
                content = row.content,
                engineMeta = legacyOriginal.engine,
                provenance = ChapterVersionProvenance.LEGACY_HASH_MISMATCH,
                makeActive = true,
                versionId = "${row.id}__unverified_legacy"
            )
            return ChapterOutcome(originalsAdded = originalsAdded, mismatchesFlagged = 1)
        }
    }

    private suspend fun isAlreadyMigrated(
        chapterId: String,
        kind: ChapterVersionKind,
        expectedContent: String
    ): Boolean {
        val existing = versionDao.getLatestByKind(chapterId, kind.name) ?: return false
        val expectedHash = DiskChapterStorage.sha256Hex(expectedContent)
        return existing.sha256.equals(expectedHash, ignoreCase = true) && disk.exists(existing.relativePath)
    }

    private fun ChapterMigrationStateEntity.toSummary(): RunSummary = RunSummary(
        status = runCatching { MigrationStatus.valueOf(status) }.getOrDefault(MigrationStatus.IDLE),
        processedCount = processedCount,
        migratedOriginals = migratedOriginals,
        migratedTranslated = migratedTranslated,
        flaggedMismatchCount = flaggedMismatchCount,
        lastError = lastError
    )

    companion object {
        private const val TAG = "ChapterStorageMigrator"
        const val DEFAULT_BATCH_SIZE = 25

        private val MIGRATION_PROVENANCES = listOf(
            ChapterVersionProvenance.LEGACY_CHAPTER_CONTENT.name,
            ChapterVersionProvenance.LEGACY_CHAPTER_ORIGINALS.name,
            ChapterVersionProvenance.LEGACY_HASH_MATCHED.name,
            ChapterVersionProvenance.LEGACY_HASH_MISMATCH.name
        )
    }
}
