package com.abhinavxt.novelforge.data.ingestion

import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.Source
import java.util.Base64

/**
 * [Source] implementation backed by a saved [SiteProfile] and [DomExtractionEngine].
 *
 * Registered into [com.abhinavxt.novelforge.data.source.SourceManager] under `sp-<domain>`
 * so existing DownloadManager, UpdateCheckerWorker, and NovelRepository pipelines work
 * seamlessly with SiteProfile-imported novels while executing 0 LLM calls.
 */
class SiteProfileSource(
    val profile: SiteProfile,
    private val engine: DomExtractionEngine
) : Source {

    override val id: String = sourceIdForDomain(profile.normalizedDomain)
    override val name: String = profile.displayName.ifBlank { profile.normalizedDomain }
    override val baseUrl: String = "https://${profile.normalizedDomain}"

    fun novelIdFromUrl(novelUrl: String): String {
        val encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(novelUrl.toByteArray(Charsets.UTF_8))
        return "${id}_$encoded"
    }

    fun novelUrlFromId(novelId: String): String {
        val prefix = "${id}_"
        if (!novelId.startsWith(prefix)) return ""
        val encoded = novelId.removePrefix(prefix)
        return runCatching {
            String(Base64.getUrlDecoder().decode(encoded), Charsets.UTF_8)
        }.getOrDefault("")
    }

    override suspend fun search(query: String): List<NovelPreview> = emptyList()

    override suspend fun getPopular(page: Int): List<NovelPreview> = emptyList()

    override suspend fun getNovelDetails(novelUrl: String): Novel? =
        engine.extractNovel(
            novelId = novelIdFromUrl(novelUrl),
            novelUrl = novelUrl,
            profile = profile
        )

    override suspend fun getChapterContent(chapterUrl: String): String? =
        engine.extractChapter(
            chapterUrl = chapterUrl,
            profile = profile
        )?.content

    companion object {
        const val ID_PREFIX = "sp-"

        fun sourceIdForDomain(domain: String): String {
            val sanitized = SiteProfile.normalizeDomain(domain)
                .replace(Regex("[^a-z0-9.-]"), "-")
            return "$ID_PREFIX$sanitized"
        }
    }
}
