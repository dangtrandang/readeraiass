package com.abhinavxt.novelforge.data.ingestion

/**
 * Validates a [SiteProfile] draft directly against live rendered HTML via
 * [DomExtractionEngine] before persisting it. Prevents broken LLM selectors
 * from ever being saved as VERIFIED profiles.
 */
class SiteProfileValidator(
    private val engine: DomExtractionEngine
) {
    data class NovelValidationResult(
        val valid: Boolean,
        val previewTitle: String,
        val previewAuthor: String,
        val chapterCount: Int,
        val issues: List<String>
    )

    data class ChapterValidationResult(
        val valid: Boolean,
        val previewTitle: String,
        val charCount: Int,
        val sampleExcerpt: String,
        val resolvedTocUrl: String?,
        val issues: List<String>
    )

    suspend fun validateNovelPage(
        url: String,
        html: String,
        profile: SiteProfile,
        pageFetcher: suspend (String) -> String? = { null }
    ): NovelValidationResult {
        val issues = mutableListOf<String>()
        val novel = engine.extractNovel(
            novelId = "preview",
            novelUrl = url,
            profile = profile,
            initialHtml = html,
            pageFetcher = pageFetcher
        )
        if (novel == null) {
            return NovelValidationResult(false, "", "", 0, listOf("Không thể đọc HTML trang truyện"))
        }
        if (novel.title.isBlank() || novel.title == "Untitled") {
            issues.add("Không lấy được tên truyện với bộ chọn '${profile.novelInfoRules.titleSelector}'")
        }
        if (novel.chapters.isEmpty()) {
            issues.add("Tìm thấy 0 chương (bộ chọn '${profile.tocRules.chapterLinkSelector}')")
        }
        return NovelValidationResult(
            valid = issues.isEmpty(),
            previewTitle = novel.title,
            previewAuthor = novel.author,
            chapterCount = novel.chapters.size,
            issues = issues
        )
    }

    suspend fun validateChapterPage(
        url: String,
        html: String,
        profile: SiteProfile
    ): ChapterValidationResult {
        val issues = mutableListOf<String>()
        val extracted = engine.extractChapter(
            chapterUrl = url,
            profile = profile,
            initialHtml = html,
            pageFetcher = { null }
        )
        if (extracted == null) {
            return ChapterValidationResult(
                valid = false,
                previewTitle = "",
                charCount = 0,
                sampleExcerpt = "",
                resolvedTocUrl = null,
                issues = listOf("Content selector '${profile.chapterContentRules.contentSelector}' extracted no text")
            )
        }
        if (extracted.content.length < MIN_VALID_CHAPTER_CHARS) {
            issues.add("Extracted chapter text too short (${extracted.content.length} chars)")
        }
        return ChapterValidationResult(
            valid = issues.isEmpty(),
            previewTitle = extracted.title,
            charCount = extracted.content.length,
            sampleExcerpt = extracted.content.take(240),
            resolvedTocUrl = extracted.tocUrl,
            issues = issues
        )
    }

    companion object {
        private const val MIN_VALID_CHAPTER_CHARS = 80
    }
}
