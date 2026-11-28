package com.abhinavxt.novelforge.data.ingestion

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.net.URI

enum class SiteProfileStatus {
    DRAFT,
    VERIFIED,
    INVALIDATED
}

enum class PageKind {
    NOVEL_OR_TOC,
    CHAPTER,
    UNKNOWN
}

/** Group 1: Novel metadata extraction rules. */
data class NovelInfoRules(
    val titleSelector: String = "",
    val authorSelector: String = "",
    val descriptionSelector: String = "",
    val coverSelector: String = "",
    val statusSelector: String = "",
    val novelUrlPattern: String = ""
)

/** Group 2: Table of contents (chapter list) rules. */
data class TocRules(
    val chapterLinkSelector: String = "",
    val chapterTitleSelector: String = "",
    val tocLinkOnNovelPageSelector: String = "",
    val reverseOrder: Boolean = false
)

/** Group 3: Chapter content extraction & chapter-to-novel resolution rules. */
data class ChapterContentRules(
    val contentSelector: String = "",
    val titleSelector: String = "",
    val removeSelectors: List<String> = emptyList(),
    val tocLinkSelector: String = "",
    val chapterUrlPattern: String = ""
)

/** Group 4: Pagination rules for multi-page TOCs and multi-page chapters. */
data class PaginationRules(
    val tocNextPageSelector: String = "",
    val chapterNextPageSelector: String = "",
    val maxTocPages: Int = 50,
    val maxChapterPages: Int = 10
)

/**
 * Domain-scoped extraction profile containing 4 distinct rule groups.
 * Once verified and saved, bulk chapter fetching runs deterministically with 0 LLM calls.
 */
data class SiteProfile(
    val domain: String,
    val displayName: String = domain,
    val profileVersion: Int = 1,
    val verificationStatus: SiteProfileStatus = SiteProfileStatus.DRAFT,
    val charsetMode: String = "auto", // "auto", "utf-8", "gbk", "gb18030"
    val requiresWebView: Boolean = false,
    val novelInfoRules: NovelInfoRules = NovelInfoRules(),
    val tocRules: TocRules = TocRules(),
    val chapterContentRules: ChapterContentRules = ChapterContentRules(),
    val paginationRules: PaginationRules = PaginationRules(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    val normalizedDomain: String get() = normalizeDomain(domain)

    companion object {
        fun normalizeDomain(raw: String): String {
            val trimmed = raw.trim().lowercase()
            val host = if (trimmed.contains("://")) {
                runCatching { URI(trimmed).host }.getOrNull().orEmpty()
            } else {
                trimmed.substringBefore("/").substringBefore(":")
            }
            return host.removePrefix("www.").removePrefix("m.")
        }

        fun domainFromUrl(url: String): String? {
            val host = runCatching { URI(url.trim()).host }.getOrNull() ?: return null
            val norm = host.lowercase().removePrefix("www.").removePrefix("m.")
            return norm.takeIf { it.isNotBlank() }
        }
    }
}

@Entity(tableName = "site_profiles")
data class SiteProfileEntity(
    @PrimaryKey val domain: String,
    val displayName: String,
    val profileVersion: Int,
    val verificationStatus: String,
    val charsetMode: String,
    val requiresWebView: Boolean,
    val rulesJson: String,
    val updatedAt: Long
)
