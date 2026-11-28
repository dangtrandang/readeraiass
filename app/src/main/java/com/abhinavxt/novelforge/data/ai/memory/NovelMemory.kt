package com.abhinavxt.novelforge.data.ai.memory

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.infra.llm.LlmGateway
import com.abhinavxt.novelforge.data.storage.ChapterContentResolver
import com.abhinavxt.novelforge.data.translation.Glossary
import com.abhinavxt.novelforge.data.translation.Term
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.Flow

/**
 * Per-novel persistent AI memory and translation prompt overrides (M4 — Layer 3 AI Core).
 * Injected into translation prompts so genre, tone, character pronouns, and plot context
 * stay consistent across hundreds of chapters.
 */
@Entity(tableName = "novel_memories")
data class NovelMemoryEntity(
    @PrimaryKey
    val novelId: String,
    val genre: String = "",
    val styleGuide: String = "",
    val storySummary: String = "",
    val characterNotes: String = "",
    val customSystemPrompt: String = "",
    val updatedAt: Long = System.currentTimeMillis()
) {
    fun isEmpty(): Boolean =
        genre.isBlank() &&
            styleGuide.isBlank() &&
            storySummary.isBlank() &&
            characterNotes.isBlank() &&
            customSystemPrompt.isBlank()
}

@Dao
interface NovelMemoryDao {
    @Query("SELECT * FROM novel_memories WHERE novelId = :novelId LIMIT 1")
    fun observe(novelId: String): Flow<NovelMemoryEntity?>

    @Query("SELECT * FROM novel_memories WHERE novelId = :novelId LIMIT 1")
    suspend fun get(novelId: String): NovelMemoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(memory: NovelMemoryEntity)

    @Query("DELETE FROM novel_memories WHERE novelId = :novelId")
    suspend fun delete(novelId: String)
}

class NovelMemoryStore(
    private val dao: NovelMemoryDao
) {
    fun observe(novelId: String): Flow<NovelMemoryEntity?> = dao.observe(novelId)

    suspend fun get(novelId: String): NovelMemoryEntity? = dao.get(novelId)

    suspend fun save(memory: NovelMemoryEntity) {
        dao.upsert(
            memory.copy(
                genre = memory.genre.trim(),
                styleGuide = memory.styleGuide.trim(),
                storySummary = memory.storySummary.trim(),
                characterNotes = memory.characterNotes.trim(),
                customSystemPrompt = memory.customSystemPrompt.trim(),
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun clear(novelId: String) = dao.delete(novelId)
}

/**
 * Formats global custom System Prompt + per-novel [NovelMemoryEntity] into a compact
 * instruction block appended to the AI translator's system prompt.
 */
object NovelMemoryPromptBuilder {

    const val VIETNAMESE_NOVEL_PRESET: String =
        "Dịch sang tiếng Việt tự nhiên, mượt mà như truyện xuất bản; giữ nguyên tên riêng Hán Việt cho tên người và địa danh; giữ đúng xưng hô theo bối cảnh và quan hệ nhân vật; không giải thích thêm ngoài nội dung truyện."

    fun build(
        globalSystemPrompt: String,
        memory: NovelMemoryEntity?
    ): String {
        val sections = mutableListOf<String>()
        if (globalSystemPrompt.isNotBlank()) {
            sections += "User global translation instructions:\n${globalSystemPrompt.trim()}"
        }
        if (memory != null && !memory.isEmpty()) {
            val memLines = mutableListOf<String>()
            if (memory.genre.isNotBlank()) memLines += "- Genre: ${memory.genre.trim()}"
            if (memory.styleGuide.isNotBlank()) memLines += "- Style & pronouns: ${memory.styleGuide.trim()}"
            if (memory.storySummary.isNotBlank()) memLines += "- Story memory: ${memory.storySummary.trim()}"
            if (memory.characterNotes.isNotBlank()) memLines += "- Characters & relationships: ${memory.characterNotes.trim()}"
            if (memLines.isNotEmpty()) {
                sections += "Novel Memory (CRITICAL — strictly follow exact character names, terms, and pronoun conventions below without inventing alternative spellings):\n" + memLines.joinToString("\n")
            }
            if (memory.customSystemPrompt.isNotBlank()) {
                sections += "Book-specific translation instructions:\n${memory.customSystemPrompt.trim()}"
            }
        }
        return sections.joinToString("\n\n")
    }

    /**
     * Extracts unambiguous name mappings written in `characterNotes` or `customSystemPrompt`,
     * such as `贺乔 -> Hạ Kiều (nữ chính)`, `Hà Kiều => Hạ Kiều`, or `贺乔 = Hạ Kiều` (CJK source).
     * Prose lines with colons (e.g. `Hạ Kiều: nữ chính`) are ignored to avoid false replacements.
     */
    fun extractCharacterTerms(memory: NovelMemoryEntity?): List<Term> {
        if (memory == null || memory.isEmpty()) return emptyList()
        val combined = listOf(memory.characterNotes, memory.customSystemPrompt)
            .filter { it.isNotBlank() }
            .joinToString("\n")
        if (combined.isBlank()) return emptyList()

        val out = LinkedHashMap<String, Term>()
        for (rawLine in combined.lineSequence()) {
            val line = rawLine.trim().removePrefix("-").removePrefix("*").removePrefix("•").trim()
            if (line.isBlank()) continue
            val arrowMatch = ARROW_MAPPING_REGEX.matchEntire(line)
            val eqMatch = if (arrowMatch == null) CJK_EQUALS_MAPPING_REGEX.matchEntire(line) else null
            val match = arrowMatch ?: eqMatch ?: continue
            val source = match.groupValues[1].trim()
            val rawRight = match.groupValues[2].trim()
            val noteMatch = TRAILING_PAREN_REGEX.matchEntire(rawRight)
            val target = (noteMatch?.groupValues?.get(1) ?: rawRight).trim()
            val note = noteMatch?.groupValues?.get(2)?.trim().orEmpty()
            if (arrowMatch == null && !Glossary.hasCjk(source)) continue
            if (source.length in 1..40 && target.length in 1..60 &&
                !source.equals(target, ignoreCase = true) &&
                !SENTENCE_PUNCTUATION_REGEX.containsMatchIn(source)
            ) {
                out.putIfAbsent(source.lowercase(), Term(source = source, target = target, note = note))
            }
        }
        return out.values.toList()
    }

    private val ARROW_MAPPING_REGEX = Regex("""^([^\n=:->]{1,40}?)\s*(?:->|=>|→)\s*([^\n]{1,100})$""")
    private val CJK_EQUALS_MAPPING_REGEX = Regex("""^([^\n=:->]{1,40}?)\s*=\s*([^\n]{1,100})$""")
    private val TRAILING_PAREN_REGEX = Regex("""^(.+?)\s*[\(（]([^\)）]+)[\)）]\s*$""")
    private val SENTENCE_PUNCTUATION_REGEX = Regex("""[.!?。！？;；]""")
}

/**
 * Uses [LlmGateway] to summarize the novel's synopsis and recent downloaded chapters
 * into a structured [NovelMemoryEntity] (genre, styleGuide, storySummary, characterNotes),
 * preserving any user-written `customSystemPrompt`.
 */
class NovelMemoryUpdater(
    private val llmGateway: LlmGateway,
    private val memoryStore: NovelMemoryStore,
    private val contentResolver: ChapterContentResolver,
    private val database: AppDatabase
) {
    sealed interface UpdateResult {
        data class Success(val memory: NovelMemoryEntity) : UpdateResult
        data object NotConfigured : UpdateResult
        data class Failed(val message: String) : UpdateResult
    }

    suspend fun generateOrUpdate(novelId: String, targetLanguageName: String): UpdateResult {
        if (!llmGateway.isConfigured()) return UpdateResult.NotConfigured

        val novel = database.novelDao().getNovelById(novelId)
            ?: return UpdateResult.Failed("Novel not found in library.")
        val existing = memoryStore.get(novelId)

        val chapters = database.chapterDao().getChaptersForNovelOnce(novelId)
        val excerpts = mutableListOf<String>()
        var budget = MAX_SAMPLE_CHARS
        for (ch in chapters.take(15)) {
            if (budget <= 0) break
            val resolved = contentResolver.resolveActive(ch.id) ?: continue
            val snippet = resolved.content.trim().take(minOf(3_500, budget))
            if (snippet.isNotBlank()) {
                excerpts += "### ${ch.title}\n$snippet"
                budget -= snippet.length
                if (excerpts.size >= 3) break
            }
        }

        val userPrompt = buildString {
            append("Target language for memory notes: ").append(targetLanguageName).append('\n')
            append("Novel title: ").append(novel.title).append('\n')
            if (novel.author.isNotBlank()) append("Author: ").append(novel.author).append('\n')
            if (novel.description.isNotBlank()) append("Synopsis: ").append(novel.description.take(1500)).append('\n')
            if (existing != null && !existing.isEmpty()) {
                append("\nExisting memory to refine/keep:\n")
                if (existing.genre.isNotBlank()) append("genre: ${existing.genre}\n")
                if (existing.styleGuide.isNotBlank()) append("styleGuide: ${existing.styleGuide}\n")
                if (existing.storySummary.isNotBlank()) append("storySummary: ${existing.storySummary}\n")
                if (existing.characterNotes.isNotBlank()) append("characterNotes: ${existing.characterNotes}\n")
            }
            if (excerpts.isNotEmpty()) {
                append("\nSample chapter excerpts:\n")
                append(excerpts.joinToString("\n\n"))
            }
        }

        val reply = try {
            llmGateway.complete(MEMORY_SYSTEM_PROMPT, userPrompt)
        } catch (e: Exception) {
            return UpdateResult.Failed(e.message ?: "LLM request failed")
        } ?: return UpdateResult.Failed("AI returned an empty response.")

        val cleaned = reply.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) {
            return UpdateResult.Failed("AI response was not valid JSON.")
        }
        val json = runCatching {
            JsonParser.parseString(cleaned.substring(start, end + 1)).asJsonObject
        }.getOrNull() ?: return UpdateResult.Failed("Failed to parse AI JSON.")

        fun str(key: String, fallback: String): String {
            val el = json.get(key) ?: return fallback
            if (el.isJsonNull) return fallback
            return runCatching { el.asString.trim() }.getOrDefault(fallback).ifBlank { fallback }
        }

        val updated = NovelMemoryEntity(
            novelId = novelId,
            genre = str("genre", existing?.genre.orEmpty()),
            styleGuide = str("styleGuide", existing?.styleGuide.orEmpty()),
            storySummary = str("storySummary", existing?.storySummary.orEmpty()),
            characterNotes = str("characterNotes", existing?.characterNotes.orEmpty()),
            customSystemPrompt = existing?.customSystemPrompt.orEmpty(),
            updatedAt = System.currentTimeMillis()
        )
        memoryStore.save(updated)
        return UpdateResult.Success(updated)
    }

    companion object {
        private const val MAX_SAMPLE_CHARS = 10_000
        private const val MEMORY_SYSTEM_PROMPT = """
You are a literary analyst maintaining compact Novel Memory for a web novel translator.
Return ONLY a valid JSON object (no markdown fences, no commentary) with 4 concise string fields written in the requested target language:
{
  "genre": "Short genre tags (e.g. Mạt thế, Trọng sinh, Không gian)",
  "styleGuide": "1-2 sentences on tone, register, and pronoun conventions for consistent translation",
  "storySummary": "Compact 3-5 sentence plot summary so far",
  "characterNotes": "Key characters, roles, relationships, and preferred pronouns/names (one per line)"
}
Keep every field concise and accurate to the provided text. Do not invent facts.
"""
    }
}
