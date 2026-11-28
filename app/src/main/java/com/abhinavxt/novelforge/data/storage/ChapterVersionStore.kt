package com.abhinavxt.novelforge.data.storage

import androidx.room.withTransaction
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterLengths
import com.abhinavxt.novelforge.data.database.ChapterSearchResult
import com.abhinavxt.novelforge.data.database.ChapterText
import com.abhinavxt.novelforge.data.database.CodexMention
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Central coordinator for multi-version chapter storage (Room metadata + `.txt.gz` Disk).
 *
 * Enforces:
 * - Unified read gate via [ChapterContentResolver] with dual-read legacy fallback.
 * - Purpose-specific write APIs ([saveOriginal], [saveTranslated], [saveEditedVersion]) —
 *   no generic `saveContent()` that could accidentally overwrite ORIGINAL.
 * - Method A standalone FTS (`chapter_version_fts`) indexing ONLY the active version.
 * - Per-chapter [Mutex] serialization to prevent concurrent write races.
 */
class ChapterVersionStore(
    private val database: AppDatabase,
    private val disk: DiskChapterStorage,
    private val audioCache: AudioCacheStore? = null,
    @Volatile var versionStoreEnabled: Boolean = true
) : ChapterContentResolver {

    private val versionDao: ChapterVersionDao = database.chapterVersionDao()
    private val chapterLocks = ConcurrentHashMap<String, Mutex>()

    private fun lockFor(chapterId: String): Mutex =
        chapterLocks.computeIfAbsent(chapterId) { Mutex() }

    // ── Unified Read Gate (ChapterContentResolver) ───────────────

    override suspend fun resolveActive(chapterId: String): ResolvedChapterContent? {
        if (versionStoreEnabled) {
            val active = versionDao.getActiveVersion(chapterId)
            if (active != null) {
                val content = runCatching { disk.read(active.relativePath) }.getOrNull()
                if (content != null) {
                    if (active.fileState != ChapterFileState.READY.name) {
                        versionDao.setFileState(active.versionId, ChapterFileState.READY.name)
                    }
                    return ResolvedChapterContent(
                        chapterId = active.chapterId,
                        novelId = active.novelId,
                        versionId = active.versionId,
                        kind = parseKind(active.kind),
                        title = active.title,
                        content = content,
                        sha256 = active.sha256,
                        fromLegacyFallback = false
                    )
                }
                // Disk file is missing or unreadable: mark metadata and fall back to legacy if available.
                Logger.w(TAG, "Missing disk file for active version ${active.versionId}: ${active.relativePath}")
                versionDao.setFileState(active.versionId, ChapterFileState.MISSING_FILE.name)
            }
        }
        return readLegacyFallbackActive(chapterId)
    }

    override suspend fun resolveVersion(
        chapterId: String,
        kind: ChapterVersionKind
    ): ResolvedChapterContent? {
        if (versionStoreEnabled) {
            val row = versionDao.getLatestByKind(chapterId, kind.name)
            if (row != null) {
                val content = runCatching { disk.read(row.relativePath) }.getOrNull()
                if (content != null) {
                    if (row.fileState != ChapterFileState.READY.name) {
                        versionDao.setFileState(row.versionId, ChapterFileState.READY.name)
                    }
                    return ResolvedChapterContent(
                        chapterId = row.chapterId,
                        novelId = row.novelId,
                        versionId = row.versionId,
                        kind = parseKind(row.kind),
                        title = row.title,
                        content = content,
                        sha256 = row.sha256,
                        fromLegacyFallback = false
                    )
                }
                versionDao.setFileState(row.versionId, ChapterFileState.MISSING_FILE.name)
            }
        }
        return readLegacyFallbackByKind(chapterId, kind)
    }

    override suspend fun listVersions(chapterId: String): List<ChapterVersionInfo> {
        if (!versionStoreEnabled) return emptyList()
        return versionDao.getVersionsForChapter(chapterId).map { it.toInfo() }
    }

    override suspend fun getActiveCharCount(chapterId: String): Int? {
        if (versionStoreEnabled) {
            val active = versionDao.getActiveVersion(chapterId)
            if (active != null && active.fileState == ChapterFileState.READY.name) {
                return active.charCount
            }
        }
        return database.chapterDao().getChapterById(chapterId)?.content?.length
    }

    // ── Purpose-Specific Write APIs ──────────────────────────────

    /**
     * Stores the canonical ORIGINAL version of a chapter.
     * Never modifies existing TRANSLATED or REWRITTEN versions.
     */
    suspend fun saveOriginal(
        novelId: String,
        chapterId: String,
        title: String?,
        content: String,
        provenance: ChapterVersionProvenance = ChapterVersionProvenance.FRESH_INGESTION,
        makeActiveIfNone: Boolean = true,
        forceActive: Boolean = false
    ): ChapterVersionInfo = lockFor(chapterId).withLock {
        val existing = versionDao.getLatestByKind(chapterId, ChapterVersionKind.ORIGINAL.name)
        val versionId = existing?.versionId ?: "${chapterId}__original"
        val hasActive = versionDao.getActiveVersion(chapterId) != null
        val shouldActivate = forceActive || (makeActiveIfNone && !hasActive)

        writeVersionLocked(
            novelId = novelId,
            chapterId = chapterId,
            versionId = versionId,
            kind = ChapterVersionKind.ORIGINAL,
            title = title,
            content = content,
            provenance = provenance,
            engineMeta = null,
            activate = shouldActivate
        )
    }

    /**
     * Stores a TRANSLATED version without ever modifying ORIGINAL.
     */
    suspend fun saveTranslated(
        novelId: String,
        chapterId: String,
        title: String?,
        content: String,
        engineMeta: String? = null,
        provenance: ChapterVersionProvenance = ChapterVersionProvenance.AI_TRANSLATION,
        makeActive: Boolean = true,
        versionId: String = "${chapterId}__translated_${UUID.randomUUID().toString().take(8)}"
    ): ChapterVersionInfo = lockFor(chapterId).withLock {
        writeVersionLocked(
            novelId = novelId,
            chapterId = chapterId,
            versionId = versionId,
            kind = ChapterVersionKind.TRANSLATED,
            title = title,
            content = content,
            provenance = provenance,
            engineMeta = engineMeta,
            activate = makeActive
        )
    }

    /**
     * Stores an edited/rewritten/script version. Explicitly rejects [ChapterVersionKind.ORIGINAL]
     * so callers cannot accidentally overwrite canonical source text.
     */
    suspend fun saveEditedVersion(
        novelId: String,
        chapterId: String,
        kind: ChapterVersionKind,
        title: String?,
        content: String,
        engineMeta: String? = null,
        provenance: ChapterVersionProvenance = ChapterVersionProvenance.USER_EDIT,
        makeActive: Boolean = true,
        versionId: String = "${chapterId}__${kind.name.lowercase()}_${UUID.randomUUID().toString().take(8)}"
    ): ChapterVersionInfo {
        require(kind != ChapterVersionKind.ORIGINAL) {
            "Use saveOriginal() to store ORIGINAL versions; saveEditedVersion() cannot overwrite ORIGINAL."
        }
        return lockFor(chapterId).withLock {
            writeVersionLocked(
                novelId = novelId,
                chapterId = chapterId,
                versionId = versionId,
                kind = kind,
                title = title,
                content = content,
                provenance = provenance,
                engineMeta = engineMeta,
                activate = makeActive
            )
        }
    }

    /**
     * Switches the active version of [chapterId] to [versionId] and updates the
     * standalone Method-A FTS index atomically.
     *
     * Sequence:
     * 1. Read and verify target content from Disk.
     * 2. In one Room transaction: clear old active, mark target active, replace FTS entry.
     * Returns false without changing active version if the target row or disk file is missing.
     */
    suspend fun setActiveVersion(chapterId: String, versionId: String): Boolean =
        lockFor(chapterId).withLock {
            val target = versionDao.getByVersionId(versionId) ?: return@withLock false
            if (target.chapterId != chapterId) return@withLock false

            val content = runCatching { disk.read(target.relativePath) }.getOrNull()
            if (content == null) {
                versionDao.setFileState(versionId, ChapterFileState.MISSING_FILE.name)
                return@withLock false
            }

            val now = System.currentTimeMillis()
            database.withTransaction {
                versionDao.clearActiveForChapter(chapterId, now)
                versionDao.markActive(versionId, ftsDirty = false, now = now)
                versionDao.deleteFtsForChapter(chapterId)
                versionDao.insertFts(
                    ChapterVersionFtsEntity(
                        chapterId = chapterId,
                        novelId = target.novelId,
                        versionId = versionId,
                        content = content
                    )
                )
            }
            true
        }

    /** Searches the standalone Method-A FTS table (active versions only). */
    suspend fun searchActiveFts(ftsQuery: String): List<VersionFtsMatch> =
        versionDao.searchFts(ftsQuery)

    /**
     * Full-text search across active versions via Method-A `chapter_version_fts`.
     * Returns null when version store is disabled or FTS has not been populated yet,
     * allowing callers to fall back to legacy `chapters_fts`.
     */
    suspend fun searchActiveContent(ftsQuery: String): List<ChapterSearchResult>? {
        if (!versionStoreEnabled || versionDao.countFtsRows() == 0) return null
        return versionDao.searchActiveContent(ftsQuery)
    }

    suspend fun getActiveMentions(
        novelId: String,
        ftsQuery: String,
        maxChapterNumber: Int
    ): List<CodexMention>? {
        if (!versionStoreEnabled || versionDao.countFtsRows() == 0) return null
        return versionDao.getActiveMentions(novelId, ftsQuery, maxChapterNumber)
    }

    suspend fun getActiveMentionChapterNumbers(
        novelId: String,
        ftsQuery: String,
        maxChapterNumber: Int
    ): List<Int>? {
        if (!versionStoreEnabled || versionDao.countFtsRows() == 0) return null
        return versionDao.getActiveMentionChapterNumbers(novelId, ftsQuery, maxChapterNumber)
    }

    suspend fun hasNonOriginalVersion(chapterId: String): Boolean {
        if (!versionStoreEnabled) return false
        return versionDao.hasNonOriginalVersion(chapterId)
    }

    suspend fun getActiveTitlesForNovel(novelId: String): Map<String, String> {
        if (!versionStoreEnabled) return emptyMap()
        return versionDao.getActiveVersionsForNovel(novelId)
            .mapNotNull { v -> v.title?.takeIf { it.isNotBlank() }?.let { v.chapterId to it } }
            .toMap()
    }

    suspend fun getActiveKindsForNovel(novelId: String): Map<String, ChapterVersionKind> {
        if (!versionStoreEnabled) return emptyMap()
        return versionDao.getActiveVersionsForNovel(novelId)
            .associate { it.chapterId to parseKind(it.kind) }
    }

    suspend fun getActiveLengthsAfter(novelId: String, afterNumber: Int): ChapterLengths? {
        if (!versionStoreEnabled) return null
        val summary = versionDao.getActiveLengthsAfter(novelId, afterNumber)
        return if (summary.chapters > 0) summary else null
    }

    /**
     * Resolves active chapter texts for chapters numbered [fromNumber]..[toNumber],
     * using [resolveActive] so both Disk versions and legacy fallback work seamlessly.
     */
    suspend fun getStoredTexts(novelId: String, fromNumber: Int, toNumber: Int): List<ChapterText> {
        val chapters = database.chapterDao().getChaptersForNovelOnce(novelId)
            .filter { it.number in fromNumber..toNumber }
            .sortedBy { it.number }
        return chapters.mapNotNull { ch ->
            resolveActive(ch.id)?.let { ChapterText(ch.number, it.content) }
        }
    }

    /**
     * Deletes ONLY the ORIGINAL version of [chapterId] (used by ReadChapterCleanup when no
     * non-original versions exist). Leaves TRANSLATED/REWRITTEN versions untouched.
     */
    suspend fun deleteOriginalVersion(chapterId: String) = lockFor(chapterId).withLock {
        val orig = versionDao.getLatestByKind(chapterId, ChapterVersionKind.ORIGINAL.name) ?: return@withLock
        database.withTransaction {
            if (orig.isActive) {
                versionDao.deleteFtsForChapter(chapterId)
            }
            versionDao.deleteByVersionIds(listOf(orig.versionId))
        }
        disk.deleteFile(orig.relativePath)
    }

    /**
     * Deletes ONLY ORIGINAL versions for [novelId] (used by LocalBookArchive.archive so
     * paid TRANSLATED/REWRITTEN versions survive archiving).
     */
    suspend fun deleteOriginalVersionsForNovel(novelId: String) {
        val originals = versionDao.getVersionsForNovelByKind(novelId, ChapterVersionKind.ORIGINAL.name)
        if (originals.isEmpty()) return
        val ids = originals.map { it.versionId }
        database.withTransaction {
            versionDao.deleteFtsByVersionIds(ids)
            versionDao.deleteByVersionIds(ids)
        }
        for (orig in originals) {
            disk.deleteFile(orig.relativePath)
        }
    }

    /** Removes all version metadata, FTS rows, disk files, and optional audio cache for [novelId]. */
    suspend fun deleteNovelVersions(novelId: String) {
        database.withTransaction {
            versionDao.deleteVersionsForNovel(novelId)
            versionDao.deleteFtsForNovel(novelId)
        }
        disk.deleteNovelDir(novelId)
        audioCache?.deleteNovelCache(novelId)
    }

    /**
     * Maintenance / crash-recovery pass:
     * 1. Sweeps stale `.tmp.*` files and orphan `.txt.gz` files not referenced in Room.
     * 2. Verifies disk presence for READY rows, marking missing ones as `MISSING_FILE`.
     * 3. Repairs any active rows flagged `ftsDirty = true`.
     */
    suspend fun verifyAndRepairStorage(
        nowMs: Long = System.currentTimeMillis(),
        gracePeriodMs: Long = DiskChapterStorage.DEFAULT_GRACE_PERIOD_MS
    ): StorageRepairReport {
        val allRows = versionDao.getAllVersions()
        val referencedPaths = allRows.map { it.relativePath }.toSet()
        val sweep = disk.sweepStaleAndOrphans(referencedPaths, nowMs, gracePeriodMs)

        var markedMissing = 0
        for (row in allRows) {
            val exists = disk.exists(row.relativePath)
            if (!exists && row.fileState != ChapterFileState.MISSING_FILE.name) {
                versionDao.setFileState(row.versionId, ChapterFileState.MISSING_FILE.name)
                markedMissing++
            } else if (exists && row.fileState == ChapterFileState.MISSING_FILE.name) {
                versionDao.setFileState(row.versionId, ChapterFileState.READY.name)
            }
        }

        var repairedFts = 0
        val dirtyActive = versionDao.getDirtyFtsActiveVersions()
        for (row in dirtyActive) {
            val content = runCatching { disk.read(row.relativePath) }.getOrNull() ?: continue
            database.withTransaction {
                versionDao.deleteFtsForChapter(row.chapterId)
                versionDao.insertFts(
                    ChapterVersionFtsEntity(
                        chapterId = row.chapterId,
                        novelId = row.novelId,
                        versionId = row.versionId,
                        content = content
                    )
                )
                versionDao.setFtsDirty(row.versionId, false)
            }
            repairedFts++
        }

        return StorageRepairReport(
            deletedTempFiles = sweep.deletedTempFiles,
            deletedOrphanFiles = sweep.deletedOrphanFiles,
            markedMissingCount = markedMissing,
            repairedFtsCount = repairedFts
        )
    }

    // ── Internals ────────────────────────────────────────────────

    private suspend fun writeVersionLocked(
        novelId: String,
        chapterId: String,
        versionId: String,
        kind: ChapterVersionKind,
        title: String?,
        content: String,
        provenance: ChapterVersionProvenance,
        engineMeta: String?,
        activate: Boolean
    ): ChapterVersionInfo {
        val writeResult = disk.writeAtomic(novelId, chapterId, versionId, content)
        val now = System.currentTimeMillis()
        val entity = ChapterVersionEntity(
            versionId = versionId,
            chapterId = chapterId,
            novelId = novelId,
            kind = kind.name,
            title = title,
            relativePath = writeResult.relativePath,
            sha256 = writeResult.sha256,
            charCount = writeResult.charCount,
            isActive = activate,
            provenance = provenance.name,
            fileState = ChapterFileState.READY.name,
            ftsDirty = false,
            engineMeta = engineMeta,
            createdAt = now,
            updatedAt = now
        )

        try {
            database.withTransaction {
                if (activate) {
                    versionDao.clearActiveForChapter(chapterId, now)
                }
                versionDao.upsertVersion(entity)
                if (activate) {
                    versionDao.deleteFtsForChapter(chapterId)
                    versionDao.insertFts(
                        ChapterVersionFtsEntity(
                            chapterId = chapterId,
                            novelId = novelId,
                            versionId = versionId,
                            content = content
                        )
                    )
                }
            }
        } catch (e: Exception) {
            // Roll back disk file if Room transaction fails so no orphan stays behind.
            disk.deleteFile(writeResult.relativePath)
            throw e
        }

        return entity.toInfo()
    }

    private suspend fun readLegacyFallbackActive(chapterId: String): ResolvedChapterContent? {
        val chapter = database.chapterDao().getChapterById(chapterId) ?: return null
        val content = chapter.content ?: return null
        val original = database.translationDao().getOriginal(chapterId)
        val kind = when {
            original == null -> ChapterVersionKind.UNVERIFIED_ACTIVE
            content.hashCode() == original.translatedHash -> ChapterVersionKind.TRANSLATED
            else -> ChapterVersionKind.UNVERIFIED_ACTIVE
        }
        return ResolvedChapterContent(
            chapterId = chapter.id,
            novelId = chapter.novelId,
            versionId = null,
            kind = kind,
            title = chapter.title,
            content = content,
            sha256 = null,
            fromLegacyFallback = true
        )
    }

    private suspend fun readLegacyFallbackByKind(
        chapterId: String,
        kind: ChapterVersionKind
    ): ResolvedChapterContent? {
        val chapter = database.chapterDao().getChapterById(chapterId) ?: return null
        val original = database.translationDao().getOriginal(chapterId)
        return when (kind) {
            ChapterVersionKind.ORIGINAL -> {
                if (original != null) {
                    ResolvedChapterContent(
                        chapterId = chapter.id,
                        novelId = chapter.novelId,
                        versionId = null,
                        kind = ChapterVersionKind.ORIGINAL,
                        title = original.originalTitle ?: chapter.title,
                        content = original.original,
                        sha256 = null,
                        fromLegacyFallback = true
                    )
                } else {
                    val content = chapter.content ?: return null
                    ResolvedChapterContent(
                        chapterId = chapter.id,
                        novelId = chapter.novelId,
                        versionId = null,
                        kind = ChapterVersionKind.ORIGINAL,
                        title = chapter.title,
                        content = content,
                        sha256 = null,
                        fromLegacyFallback = true
                    )
                }
            }
            ChapterVersionKind.TRANSLATED -> {
                val content = chapter.content ?: return null
                if (original != null && content.hashCode() == original.translatedHash) {
                    ResolvedChapterContent(
                        chapterId = chapter.id,
                        novelId = chapter.novelId,
                        versionId = null,
                        kind = ChapterVersionKind.TRANSLATED,
                        title = chapter.title,
                        content = content,
                        sha256 = null,
                        fromLegacyFallback = true
                    )
                } else null
            }
            else -> null
        }
    }

    private fun ChapterVersionEntity.toInfo(): ChapterVersionInfo = ChapterVersionInfo(
        versionId = versionId,
        chapterId = chapterId,
        novelId = novelId,
        kind = parseKind(kind),
        title = title,
        charCount = charCount,
        sha256 = sha256,
        isActive = isActive,
        provenance = parseProvenance(provenance),
        fileState = parseFileState(fileState),
        engineMeta = engineMeta,
        createdAt = createdAt,
        updatedAt = updatedAt
    )

    private fun parseKind(raw: String): ChapterVersionKind =
        runCatching { ChapterVersionKind.valueOf(raw) }.getOrDefault(ChapterVersionKind.UNVERIFIED_ACTIVE)

    private fun parseProvenance(raw: String): ChapterVersionProvenance =
        runCatching { ChapterVersionProvenance.valueOf(raw) }.getOrDefault(ChapterVersionProvenance.LEGACY_CHAPTER_CONTENT)

    private fun parseFileState(raw: String): ChapterFileState =
        runCatching { ChapterFileState.valueOf(raw) }.getOrDefault(ChapterFileState.READY)

    companion object {
        private const val TAG = "ChapterVersionStore"
    }
}
