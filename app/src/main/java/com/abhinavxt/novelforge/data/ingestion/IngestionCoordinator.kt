package com.abhinavxt.novelforge.data.ingestion

import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.source.NovelUrlResolver
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.storage.ChapterVersionProvenance
import com.abhinavxt.novelforge.data.storage.ChapterVersionStore
import com.abhinavxt.novelforge.util.Logger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Central Content Ingestion coordinator (Layer 2).
 *
 * Resolution priority:
 * 1. Saved [SiteProfile] matching the URL's domain (supports both novel & chapter URLs).
 * 2. [JsPluginAdapter] (compatibility adapter for installed JS plugins).
 * 3. Unrecognized -> caller opens In-App Browser (to log in / run AI Site Analyzer)
 *    or falls back to single-page WebArticle import.
 */
class IngestionCoordinator(
    val profileStore: SiteProfileStore,
    val extractionEngine: DomExtractionEngine,
    private val jsPluginAdapter: JsPluginAdapter = JsPluginAdapter(),
    private val versionStore: ChapterVersionStore? = null,
    private val invalidationThreshold: Int = DEFAULT_INVALIDATION_THRESHOLD
) {
    private val consecutiveFailures = ConcurrentHashMap<String, AtomicInteger>()

    sealed interface Resolution {
        data class MatchedSiteProfile(
            val profile: SiteProfile,
            val source: SiteProfileSource,
            val novelId: String,
            val canonicalNovelUrl: String,
            val targetChapterUrl: String? = null
        ) : Resolution

        data class MatchedJsPlugin(
            val match: JsPluginAdapter.Match
        ) : Resolution

        data class Unrecognized(
            val normalizedUrl: String,
            val domain: String?
        ) : Resolution

        data class InvalidUrl(val rawUrl: String) : Resolution
    }

    /** Registers all saved verified/draft SiteProfiles into [SourceManager] on app startup. */
    suspend fun registerAllSiteProfiles() {
        for (profile in profileStore.getAll()) {
            if (profile.verificationStatus != SiteProfileStatus.INVALIDATED) {
                SourceManager.registerSource(SiteProfileSource(profile, extractionEngine))
            }
        }
    }

    /** Saves [profile] to Room and registers/updates its [SiteProfileSource] in [SourceManager]. */
    suspend fun saveAndRegisterProfile(profile: SiteProfile): SiteProfile {
        val saved = profileStore.save(profile)
        if (saved.verificationStatus != SiteProfileStatus.INVALIDATED) {
            SourceManager.registerSource(SiteProfileSource(saved, extractionEngine))
        }
        return saved
    }

    /**
     * Resolves an incoming [rawUrl] (novel URL or chapter URL).
     * When [renderedHtml] is provided (e.g. from BrowserScreen), avoids an extra HTTP fetch.
     */
    suspend fun resolveUrl(
        rawUrl: String,
        renderedHtml: String? = null,
        pageFetcher: suspend (String) -> String? = { u -> extractionEngine.fetchHtml(u) }
    ): Resolution {
        val normalized = NovelUrlResolver.normalize(rawUrl)
        val domain = normalized?.let { SiteProfile.domainFromUrl(it) }
        if (normalized == null ||
            (!normalized.startsWith("http://") && !normalized.startsWith("https://")) ||
            normalized.any { it.isWhitespace() } ||
            domain == null ||
            !domain.contains('.')
        ) {
            return Resolution.InvalidUrl(rawUrl)
        }

        // 1. SiteProfile match by domain
        val profile = profileStore.getForUrl(normalized)
        if (profile != null && profile.verificationStatus != SiteProfileStatus.INVALIDATED) {
            val source = SiteProfileSource(profile, extractionEngine)
            SourceManager.registerSource(source)

            val pageKind = extractionEngine.classifyPage(normalized, renderedHtml, profile)
            if (pageKind == PageKind.CHAPTER) {
                val html = renderedHtml ?: pageFetcher(normalized)
                val tocUrl = html?.let { extractionEngine.resolveNovelUrlFromChapterHtml(normalized, it, profile) }
                val canonicalNovelUrl = tocUrl ?: normalized
                return Resolution.MatchedSiteProfile(
                    profile = profile,
                    source = source,
                    novelId = source.novelIdFromUrl(canonicalNovelUrl),
                    canonicalNovelUrl = canonicalNovelUrl,
                    targetChapterUrl = if (tocUrl != null) normalized else null
                )
            }

            return Resolution.MatchedSiteProfile(
                profile = profile,
                source = source,
                novelId = source.novelIdFromUrl(normalized),
                canonicalNovelUrl = normalized,
                targetChapterUrl = null
            )
        }

        // 2. JsPlugin compatibility adapter
        jsPluginAdapter.resolve(normalized)?.let { match ->
            return Resolution.MatchedJsPlugin(match)
        }

        // 3. Unrecognized domain -> Browser / AI Site Analyzer or WebArticle
        return Resolution.Unrecognized(
            normalizedUrl = normalized,
            domain = SiteProfile.domainFromUrl(normalized)
        )
    }

    /** Extracts novel metadata + chapters using the matched source (0 LLM calls). */
    suspend fun fetchNovel(
        resolution: Resolution,
        initialHtml: String? = null,
        pageFetcher: (suspend (String) -> String?)? = null
    ): Novel? = when (resolution) {
        is Resolution.MatchedSiteProfile -> {
            val useInitial = if (resolution.targetChapterUrl == null) initialHtml else null
            val effectiveFetcher = pageFetcher
                ?: { u -> extractionEngine.fetchHtml(u, resolution.profile.charsetMode, resolution.profile.requiresWebView) }
            extractionEngine.extractNovel(
                novelId = resolution.novelId,
                novelUrl = resolution.canonicalNovelUrl,
                profile = resolution.profile,
                initialHtml = useInitial,
                pageFetcher = effectiveFetcher
            )
        }
        is Resolution.MatchedJsPlugin -> {
            resolution.match.source.getNovelDetails(resolution.match.canonicalNovelUrl)
        }
        else -> null
    }

    /**
     * Fetches and persists a single chapter's ORIGINAL content via [ChapterVersionStore.saveOriginal],
     * never writing directly to legacy `chapters.content`.
     */
    suspend fun fetchAndStoreOriginalChapter(
        novelId: String,
        chapterId: String,
        chapterTitle: String,
        chapterUrl: String,
        profile: SiteProfile,
        pageFetcher: suspend (String) -> String? = { u -> extractionEngine.fetchHtml(u, profile.charsetMode, profile.requiresWebView) }
    ): String? {
        val extracted = extractionEngine.extractChapter(
            chapterUrl = chapterUrl,
            profile = profile,
            pageFetcher = pageFetcher
        )
        if (extracted == null) {
            recordExtractionFailure(profile)
            return null
        }
        recordExtractionSuccess(profile.normalizedDomain)
        val store = versionStore
        if (store != null && store.versionStoreEnabled) {
            store.saveOriginal(
                novelId = novelId,
                chapterId = chapterId,
                title = extracted.title.ifBlank { chapterTitle },
                content = extracted.content,
                provenance = ChapterVersionProvenance.FRESH_INGESTION,
                makeActiveIfNone = true
            )
        }
        return extracted.content
    }

    /**
     * Tracks consecutive extraction failures for a domain. After [invalidationThreshold]
     * consecutive failures, marks the saved [SiteProfile] as [SiteProfileStatus.INVALIDATED]
     * and unregisters its source — never auto-spamming the LLM in the background.
     */
    suspend fun recordExtractionFailure(profile: SiteProfile): Boolean {
        val domain = profile.normalizedDomain
        val count = consecutiveFailures.getOrPut(domain) { AtomicInteger(0) }.incrementAndGet()
        if (count >= invalidationThreshold) {
            consecutiveFailures.remove(domain)
            Logger.w("IngestionCoordinator", "Invalidating SiteProfile '$domain' after $count consecutive extraction failures")
            profileStore.markInvalidated(domain)
            SourceManager.unregisterSource(SiteProfileSource.sourceIdForDomain(domain))
            return true
        }
        return false
    }

    fun recordExtractionSuccess(domain: String) {
        consecutiveFailures.remove(SiteProfile.normalizeDomain(domain))
    }

    companion object {
        const val DEFAULT_INVALIDATION_THRESHOLD = 3
    }
}
