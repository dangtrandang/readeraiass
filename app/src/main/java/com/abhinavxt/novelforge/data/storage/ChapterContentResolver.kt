package com.abhinavxt.novelforge.data.storage

/**
 * Resolved chapter text returned by [ChapterContentResolver].
 * Consumers never need to know whether the text came from `.txt.gz` on disk
 * or from the legacy `chapters.content` dual-read fallback.
 */
data class ResolvedChapterContent(
    val chapterId: String,
    val novelId: String,
    val versionId: String?,
    val kind: ChapterVersionKind,
    val title: String?,
    val content: String,
    val sha256: String?,
    val fromLegacyFallback: Boolean
)

data class ChapterVersionInfo(
    val versionId: String,
    val chapterId: String,
    val novelId: String,
    val kind: ChapterVersionKind,
    val title: String?,
    val charCount: Int,
    val sha256: String,
    val isActive: Boolean,
    val provenance: ChapterVersionProvenance,
    val fileState: ChapterFileState,
    val engineMeta: String?,
    val createdAt: Long,
    val updatedAt: Long
)

data class StorageRepairReport(
    val deletedTempFiles: Int,
    val deletedOrphanFiles: Int,
    val markedMissingCount: Int,
    val repairedFtsCount: Int
)

/**
 * Unified read gate for chapter content across Reader, TTS, Export, Search,
 * Codex, Recap, and AI consumers.
 */
interface ChapterContentResolver {
    suspend fun resolveActive(chapterId: String): ResolvedChapterContent?
    suspend fun resolveVersion(chapterId: String, kind: ChapterVersionKind): ResolvedChapterContent?
    suspend fun listVersions(chapterId: String): List<ChapterVersionInfo>
    suspend fun getActiveCharCount(chapterId: String): Int?
}
