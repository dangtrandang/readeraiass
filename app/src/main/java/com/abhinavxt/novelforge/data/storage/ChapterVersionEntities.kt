package com.abhinavxt.novelforge.data.storage

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

enum class ChapterVersionKind {
    ORIGINAL,
    TRANSLATED,
    REWRITTEN,
    TTS_SCRIPT,
    /**
     * Preserved when legacy `chapters.content` did not match `chapter_originals.translatedHash`.
     * Never misclassified as ORIGINAL.
     */
    UNVERIFIED_ACTIVE
}

enum class ChapterVersionProvenance {
    FRESH_INGESTION,
    AI_TRANSLATION,
    USER_EDIT,
    LEGACY_CHAPTER_CONTENT,
    LEGACY_CHAPTER_ORIGINALS,
    LEGACY_HASH_MATCHED,
    LEGACY_HASH_MISMATCH
}

enum class ChapterFileState {
    READY,
    MISSING_FILE
}

enum class MigrationStatus {
    IDLE,
    RUNNING,
    COMPLETED,
    FAILED,
    ROLLED_BACK
}

/**
 * Room metadata for one stored version of a chapter.
 * Actual prose lives on disk in `.txt.gz` managed by [DiskChapterStorage].
 */
@Entity(
    tableName = "chapter_versions",
    indices = [
        Index(value = ["chapterId"]),
        Index(value = ["novelId"]),
        Index(value = ["chapterId", "isActive"])
    ]
)
data class ChapterVersionEntity(
    @PrimaryKey val versionId: String,
    val chapterId: String,
    val novelId: String,
    val kind: String,
    val title: String?,
    val relativePath: String,
    val sha256: String,
    val charCount: Int,
    val isActive: Boolean,
    val provenance: String,
    val fileState: String = ChapterFileState.READY.name,
    val ftsDirty: Boolean = false,
    val engineMeta: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * Standalone FTS4 index (Method A) decoupled from `chapters.content`.
 * Indexes ONLY the active version of each chapter.
 */
@Entity(tableName = "chapter_version_fts")
@Fts4
data class ChapterVersionFtsEntity(
    val chapterId: String,
    val novelId: String,
    val versionId: String,
    val content: String
)

/**
 * Singleton checkpoint row for resumable background migration from legacy
 * `chapters.content` + `chapter_originals` to [ChapterVersionEntity] + Disk.
 */
@Entity(tableName = "chapter_migration_state")
data class ChapterMigrationStateEntity(
    @PrimaryKey val id: Int = 1,
    val status: String = MigrationStatus.IDLE.name,
    val lastProcessedChapterId: String = "",
    val processedCount: Int = 0,
    val migratedOriginals: Int = 0,
    val migratedTranslated: Int = 0,
    val flaggedMismatchCount: Int = 0,
    val lastError: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
)
