package com.abhinavxt.novelforge.data.ai.siteanalyzer

import com.abhinavxt.novelforge.data.infra.llm.LlmGateway
import com.abhinavxt.novelforge.data.ingestion.ChapterContentRules
import com.abhinavxt.novelforge.data.ingestion.NovelInfoRules
import com.abhinavxt.novelforge.data.ingestion.PaginationRules
import com.abhinavxt.novelforge.data.ingestion.SiteProfile
import com.abhinavxt.novelforge.data.ingestion.SiteProfileStatus
import com.abhinavxt.novelforge.data.ingestion.TocRules
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * AI Core component that analyzes sanitized DOM snapshots to propose CSS selector rules
 * for a website's [SiteProfile].
 *
 * Strictly scoped by page type ([analyzeNovelAndTocPage] / [analyzeChapterPage]):
 * called ONLY when onboarding a new domain or repairing an invalidated profile,
 * NEVER when downloading individual chapters.
 */
class AiSiteAnalyzer(
    private val llmGateway: LlmGateway
) {
    sealed interface AnalysisResult {
        data class Success(val draft: SiteProfile) : AnalysisResult
        data object NotConfigured : AnalysisResult
        data class Failed(val message: String) : AnalysisResult
    }

    suspend fun analyzeNovelAndTocPage(
        domain: String,
        url: String,
        rawHtml: String,
        existingProfile: SiteProfile? = null,
        previousFeedback: String? = null
    ): AnalysisResult {
        if (!llmGateway.isConfigured()) return AnalysisResult.NotConfigured
        val snapshot = DomSnapshotSanitizer.sanitize(rawHtml, url)
        val userPrompt = buildString {
            append("Domain: ").append(domain).append('\n')
            append("URL: ").append(url).append('\n')
            if (!previousFeedback.isNullOrBlank()) {
                append("Previous validation feedback to fix: ").append(previousFeedback).append('\n')
            }
            append("\nSanitized DOM:\n").append(snapshot)
        }

        val reply = try {
            llmGateway.complete(NOVEL_TOC_SYSTEM_PROMPT, userPrompt)
        } catch (e: Exception) {
            return AnalysisResult.Failed(e.message ?: "LLM call failed")
        } ?: return AnalysisResult.Failed("AI returned an empty response")

        val json = parseJsonObject(reply)
            ?: return AnalysisResult.Failed("AI response was not valid JSON")

        val base = existingProfile ?: SiteProfile(domain = SiteProfile.normalizeDomain(domain))
        val novelInfo = NovelInfoRules(
            titleSelector = json.str("titleSelector", base.novelInfoRules.titleSelector),
            authorSelector = json.str("authorSelector", base.novelInfoRules.authorSelector),
            descriptionSelector = json.str("descriptionSelector", base.novelInfoRules.descriptionSelector),
            coverSelector = json.str("coverSelector", base.novelInfoRules.coverSelector),
            statusSelector = json.str("statusSelector", base.novelInfoRules.statusSelector),
            novelUrlPattern = json.str("novelUrlPattern", base.novelInfoRules.novelUrlPattern)
        )
        val toc = TocRules(
            chapterLinkSelector = json.str("chapterLinkSelector", base.tocRules.chapterLinkSelector),
            chapterTitleSelector = json.str("chapterTitleSelector", base.tocRules.chapterTitleSelector),
            tocLinkOnNovelPageSelector = json.str("tocLinkOnNovelPageSelector", base.tocRules.tocLinkOnNovelPageSelector),
            reverseOrder = json.bool("reverseOrder", base.tocRules.reverseOrder)
        )
        val pagination = base.paginationRules.copy(
            tocNextPageSelector = json.str("tocNextPageSelector", base.paginationRules.tocNextPageSelector)
        )
        val draft = base.copy(
            domain = SiteProfile.normalizeDomain(domain),
            displayName = json.str("displayName", base.displayName.ifBlank { domain }),
            charsetMode = json.str("charsetMode", base.charsetMode),
            verificationStatus = SiteProfileStatus.DRAFT,
            novelInfoRules = novelInfo,
            tocRules = toc,
            paginationRules = pagination,
            updatedAt = System.currentTimeMillis()
        )
        return AnalysisResult.Success(draft)
    }

    suspend fun analyzeChapterPage(
        domain: String,
        url: String,
        rawHtml: String,
        existingProfile: SiteProfile? = null,
        previousFeedback: String? = null
    ): AnalysisResult {
        if (!llmGateway.isConfigured()) return AnalysisResult.NotConfigured
        val snapshot = DomSnapshotSanitizer.sanitize(rawHtml, url)
        val userPrompt = buildString {
            append("Domain: ").append(domain).append('\n')
            append("URL: ").append(url).append('\n')
            if (!previousFeedback.isNullOrBlank()) {
                append("Previous validation feedback to fix: ").append(previousFeedback).append('\n')
            }
            append("\nSanitized DOM:\n").append(snapshot)
        }

        val reply = try {
            llmGateway.complete(CHAPTER_SYSTEM_PROMPT, userPrompt)
        } catch (e: Exception) {
            return AnalysisResult.Failed(e.message ?: "LLM call failed")
        } ?: return AnalysisResult.Failed("AI returned an empty response")

        val json = parseJsonObject(reply)
            ?: return AnalysisResult.Failed("AI response was not valid JSON")

        val base = existingProfile ?: SiteProfile(domain = SiteProfile.normalizeDomain(domain))
        val chapterRules = ChapterContentRules(
            contentSelector = json.str("contentSelector", base.chapterContentRules.contentSelector),
            titleSelector = json.str("titleSelector", base.chapterContentRules.titleSelector),
            removeSelectors = json.strList("removeSelectors", base.chapterContentRules.removeSelectors),
            tocLinkSelector = json.str("tocLinkSelector", base.chapterContentRules.tocLinkSelector),
            chapterUrlPattern = json.str("chapterUrlPattern", base.chapterContentRules.chapterUrlPattern)
        )
        val pagination = base.paginationRules.copy(
            chapterNextPageSelector = json.str("chapterNextPageSelector", base.paginationRules.chapterNextPageSelector)
        )
        val draft = base.copy(
            domain = SiteProfile.normalizeDomain(domain),
            charsetMode = json.str("charsetMode", base.charsetMode),
            verificationStatus = SiteProfileStatus.DRAFT,
            chapterContentRules = chapterRules,
            paginationRules = pagination,
            updatedAt = System.currentTimeMillis()
        )
        return AnalysisResult.Success(draft)
    }

    private fun parseJsonObject(raw: String): JsonObject? {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching {
            JsonParser.parseString(cleaned.substring(start, end + 1)).asJsonObject
        }.getOrNull()
    }

    private fun JsonObject.str(key: String, fallback: String): String {
        val el = get(key) ?: return fallback
        if (el.isJsonNull) return fallback
        return runCatching { el.asString.trim() }.getOrDefault(fallback)
    }

    private fun JsonObject.bool(key: String, fallback: Boolean): Boolean {
        val el = get(key) ?: return fallback
        if (el.isJsonNull) return fallback
        return runCatching { el.asBoolean }.getOrDefault(fallback)
    }

    private fun JsonObject.strList(key: String, fallback: List<String>): List<String> {
        val el = get(key) ?: return fallback
        if (!el.isJsonArray) return fallback
        return runCatching {
            el.asJsonArray.mapNotNull { item ->
                if (item.isJsonNull) null else item.asString.trim().takeIf { it.isNotEmpty() }
            }
        }.getOrDefault(fallback)
    }

    companion object {
        private const val NOVEL_TOC_SYSTEM_PROMPT = """
You are a DOM structure analyzer for a web novel reader.
Given a sanitized HTML snapshot of a novel info / table-of-contents page, return ONLY a valid JSON object (no markdown fences, no commentary) with standard CSS selectors (Jsoup syntax):
{
  "displayName": "Human readable site name",
  "charsetMode": "auto | utf-8 | gbk | gb18030",
  "titleSelector": "CSS selector for novel title",
  "authorSelector": "CSS selector for author",
  "descriptionSelector": "CSS selector for synopsis/description",
  "coverSelector": "CSS selector for cover img or meta[property=og:image]",
  "statusSelector": "CSS selector for status (or empty string)",
  "novelUrlPattern": "Optional regex matching novel/TOC URLs on this domain",
  "chapterLinkSelector": "CSS selector for the FULL chapter list <a> links in the TOC (NOT the short 'Latest chapters' / 最新章节 preview box!)",
  "chapterTitleSelector": "Optional child selector inside each chapter link, or empty string",
  "tocLinkOnNovelPageSelector": "Optional CSS selector for link to separate full TOC page (e.g. 查看全部章节 / 完整目录), or empty string",
  "reverseOrder": false,
  "tocNextPageSelector": "Optional CSS selector for next TOC page <a> link, or empty string"
}
IMPORTANT: Many Chinese/Asian novel sites (e.g. Biquge) show a short 'Latest chapters' (最新章节, ~9-12 items in descending order) BEFORE the full chapter list (全部章节 / 正文目录). ALWAYS target the full chapter list container (or tocLinkOnNovelPageSelector if the full list is on another page), NEVER the short latest-chapters box. If the full list is descending (newest first), set reverseOrder to true.
Use empty strings for selectors not present on the page. Never invent selectors not supported by the DOM.
"""

        private const val CHAPTER_SYSTEM_PROMPT = """
You are a DOM structure analyzer for a web novel reader.
Given a sanitized HTML snapshot of a chapter reading page, return ONLY a valid JSON object (no markdown fences, no commentary) with standard CSS selectors (Jsoup syntax):
{
  "charsetMode": "auto | utf-8 | gbk | gb18030",
  "titleSelector": "CSS selector for chapter heading/title",
  "contentSelector": "CSS selector for the main chapter prose container",
  "removeSelectors": ["CSS selectors for ads, notices, watermarks inside contentSelector"],
  "tocLinkSelector": "CSS selector for the <a> link back to the novel info / TOC page",
  "chapterUrlPattern": "Optional regex matching chapter URLs on this domain",
  "chapterNextPageSelector": "Optional CSS selector for multi-page chapter continuation <a> link (NOT next chapter), or empty string"
}
Use empty strings / empty arrays for elements not present on the page.
"""
    }
}
