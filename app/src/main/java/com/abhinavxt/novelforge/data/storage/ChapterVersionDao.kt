package com.abhinavxt.novelforge.data.storage

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.abhinavxt.novelforge.data.database.ChapterLengths
import com.abhinavxt.novelforge.data.database.ChapterSearchResult
import com.abhinavxt.novelforge.data.database.CodexMention

data class LegacyChapterRow(
    val id: String,
    val novelId: String,
    val title: String,
    val content: String
)

data class VersionFtsMatch(
    val chapterId: String,
    val novelId: String,
    val versionId: String
)

@Dao
interface ChapterVersionDao {

    // ── chapter_versions ─────────────────────────────────────────

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVersion(version: ChapterVersionEntity)

    @Query("SELECT * FROM chapter_versions WHERE versionId = :versionId")
    suspend fun getByVersionId(versionId: String): ChapterVersionEntity?

    @Query("SELECT * FROM chapter_versions WHERE chapterId = :chapterId ORDER BY createdAt ASC")
    suspend fun getVersionsForChapter(chapterId: String): List<ChapterVersionEntity>

    @Query("SELECT * FROM chapter_versions WHERE chapterId = :chapterId AND isActive = 1 LIMIT 1")
    suspend fun getActiveVersion(chapterId: String): ChapterVersionEntity?

    @Query("SELECT * FROM chapter_versions WHERE chapterId = :chapterId AND kind = :kind ORDER BY updatedAt DESC LIMIT 1")
    suspend fun getLatestByKind(chapterId: String, kind: String): ChapterVersionEntity?

    @Query("SELECT * FROM chapter_versions WHERE novelId = :novelId")
    suspend fun getVersionsForNovel(novelId: String): List<ChapterVersionEntity>

    @Query("SELECT relativePath FROM chapter_versions")
    suspend fun getAllRelativePaths(): List<String>

    @Query("SELECT * FROM chapter_versions WHERE fileState = :fileState")
    suspend fun getByFileState(fileState: String): List<ChapterVersionEntity>

    @Query("SELECT * FROM chapter_versions WHERE ftsDirty = 1 AND isActive = 1")
    suspend fun getDirtyFtsActiveVersions(): List<ChapterVersionEntity>

    @Query("SELECT * FROM chapter_versions")
    suspend fun getAllVersions(): List<ChapterVersionEntity>

    @Query("UPDATE chapter_versions SET isActive = 0, updatedAt = :now WHERE chapterId = :chapterId AND isActive = 1")
    suspend fun clearActiveForChapter(chapterId: String, now: Long = System.currentTimeMillis())

    @Query("UPDATE chapter_versions SET isActive = 1, ftsDirty = :ftsDirty, updatedAt = :now WHERE versionId = :versionId")
    suspend fun markActive(versionId: String, ftsDirty: Boolean, now: Long = System.currentTimeMillis())

    @Query("UPDATE chapter_versions SET ftsDirty = :ftsDirty, updatedAt = :now WHERE versionId = :versionId")
    suspend fun setFtsDirty(versionId: String, ftsDirty: Boolean, now: Long = System.currentTimeMillis())

    @Query("UPDATE chapter_versions SET fileState = :fileState, updatedAt = :now WHERE versionId = :versionId")
    suspend fun setFileState(versionId: String, fileState: String, now: Long = System.currentTimeMillis())

    @Query("DELETE FROM chapter_versions WHERE novelId = :novelId")
    suspend fun deleteVersionsForNovel(novelId: String)

    @Query("SELECT * FROM chapter_versions WHERE provenance IN (:provenances)")
    suspend fun getByProvenances(provenances: List<String>): List<ChapterVersionEntity>

    @Query("DELETE FROM chapter_versions WHERE versionId IN (:versionIds)")
    suspend fun deleteByVersionIds(versionIds: List<String>)

    @Query("DELETE FROM chapter_versions")
    suspend fun deleteAllVersions()

    // ── chapter_version_fts (Method A: active version only) ──────

    @Query("DELETE FROM chapter_version_fts WHERE chapterId = :chapterId")
    suspend fun deleteFtsForChapter(chapterId: String)

    @Query("DELETE FROM chapter_version_fts WHERE novelId = :novelId")
    suspend fun deleteFtsForNovel(novelId: String)

    @Query("DELETE FROM chapter_version_fts WHERE versionId IN (:versionIds)")
    suspend fun deleteFtsByVersionIds(versionIds: List<String>)

    @Query("DELETE FROM chapter_version_fts")
    suspend fun deleteAllFts()

    @Insert
    suspend fun insertFts(entry: ChapterVersionFtsEntity)

    @Query("SELECT chapterId, novelId, versionId FROM chapter_version_fts WHERE chapter_version_fts MATCH :ftsQuery")
    suspend fun searchFts(ftsQuery: String): List<VersionFtsMatch>

    @Query("SELECT COUNT(*) FROM chapter_version_fts")
    suspend fun countFtsRows(): Int

    @Query(
        """
        SELECT c.id AS chapterId,
               c.novelId AS novelId,
               n.title AS novelTitle,
               n.coverUrl AS coverUrl,
               c.number AS chapterNumber,
               COALESCE(v.title, c.title) AS chapterTitle,
               c.url AS chapterUrl,
               snippet(chapter_version_fts, '${'\u0001'}', '${'\u0002'}', '…', 3, 10) AS snippet
        FROM chapter_version_fts
        JOIN chapters c ON c.id = chapter_version_fts.chapterId
        JOIN novels n ON n.id = c.novelId
        LEFT JOIN chapter_versions v ON v.versionId = chapter_version_fts.versionId
        WHERE chapter_version_fts MATCH :ftsQuery
        ORDER BY n.title COLLATE NOCASE ASC, c.number ASC
        LIMIT 200
        """
    )
    suspend fun searchActiveContent(ftsQuery: String): List<ChapterSearchResult>

    @Query(
        """
        SELECT c.id AS chapterId,
               c.number AS chapterNumber,
               COALESCE(v.title, c.title) AS chapterTitle,
               c.url AS chapterUrl,
               snippet(chapter_version_fts, '${'\u0001'}', '${'\u0002'}', '…', 3, 12) AS snippet
        FROM chapter_version_fts
        JOIN chapters c ON c.id = chapter_version_fts.chapterId
        LEFT JOIN chapter_versions v ON v.versionId = chapter_version_fts.versionId
        WHERE chapter_version_fts MATCH :ftsQuery
          AND c.novelId = :novelId
          AND c.number <= :maxChapterNumber
        ORDER BY c.number ASC
        LIMIT 400
        """
    )
    suspend fun getActiveMentions(
        novelId: String,
        ftsQuery: String,
        maxChapterNumber: Int
    ): List<CodexMention>

    @Query(
        """
        SELECT c.number
        FROM chapter_version_fts
        JOIN chapters c ON c.id = chapter_version_fts.chapterId
        WHERE chapter_version_fts MATCH :ftsQuery
          AND c.novelId = :novelId
          AND c.number <= :maxChapterNumber
        """
    )
    suspend fun getActiveMentionChapterNumbers(
        novelId: String,
        ftsQuery: String,
        maxChapterNumber: Int
    ): List<Int>

    @Query("SELECT EXISTS(SELECT 1 FROM chapter_versions WHERE chapterId = :chapterId AND kind != 'ORIGINAL')")
    suspend fun hasNonOriginalVersion(chapterId: String): Boolean

    @Query("SELECT * FROM chapter_versions WHERE novelId = :novelId AND isActive = 1")
    suspend fun getActiveVersionsForNovel(novelId: String): List<ChapterVersionEntity>

    @Query("SELECT * FROM chapter_versions WHERE novelId = :novelId AND kind = :kind")
    suspend fun getVersionsForNovelByKind(novelId: String, kind: String): List<ChapterVersionEntity>

    @Query(
        """
        SELECT COUNT(*) AS chapters, COALESCE(SUM(v.charCount), 0) AS chars
        FROM chapter_versions v
        JOIN chapters c ON c.id = v.chapterId
        WHERE v.novelId = :novelId AND v.isActive = 1 AND c.number > :afterNumber
        """
    )
    suspend fun getActiveLengthsAfter(novelId: String, afterNumber: Int): ChapterLengths

    // ── chapter_migration_state ──────────────────────────────────

    @Query("SELECT * FROM chapter_migration_state WHERE id = 1")
    suspend fun getMigrationState(): ChapterMigrationStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveMigrationState(state: ChapterMigrationStateEntity)

    // ── Read-only legacy chapter pagination for migration ────────

    @Query(
        """
        SELECT id, novelId, title, content
        FROM chapters
        WHERE content IS NOT NULL AND id > :afterChapterId
        ORDER BY id ASC
        LIMIT :limit
        """
    )
    suspend fun getLegacyChaptersBatch(afterChapterId: String, limit: Int): List<LegacyChapterRow>
}
