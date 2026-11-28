package com.abhinavxt.novelforge.data.ingestion

import com.abhinavxt.novelforge.data.source.NovelUrlResolver
import com.abhinavxt.novelforge.data.source.Source
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.source.plugin.JsPluginSource

/**
 * Compatibility adapter wrapping existing JS plugins ([SourceManager] + [NovelUrlResolver])
 * so legacy plugins continue working inside the new Content Ingestion layer without
 * replacing the SiteProfile architecture.
 */
class JsPluginAdapter {

    data class Match(
        val sourceId: String,
        val sourceName: String,
        val novelId: String,
        val canonicalNovelUrl: String,
        val source: Source
    )

    fun resolve(url: String): Match? {
        // 1. Existing 7 legacy URL matchers
        val legacy = NovelUrlResolver.resolve(url)
        if (legacy != null) {
            val source = SourceManager.getSource(legacy.sourceId)
            if (source != null) {
                return Match(
                    sourceId = legacy.sourceId,
                    sourceName = source.name,
                    novelId = legacy.novelId,
                    canonicalNovelUrl = legacy.canonicalUrl,
                    source = source
                )
            }
        }

        // 2. Dynamic host match against installed JsPluginSource instances
        val host = SiteProfile.domainFromUrl(url) ?: return null
        val pluginSource = SourceManager.getAllSources()
            .filterIsInstance<JsPluginSource>()
            .firstOrNull { SiteProfile.domainFromUrl(it.baseUrl) == host }
            ?: return null

        val normalizedUrl = NovelUrlResolver.normalize(url) ?: return null
        val novelId = pluginSource.novelIdFromUrl(normalizedUrl)
        return Match(
            sourceId = pluginSource.id,
            sourceName = pluginSource.name,
            novelId = novelId,
            canonicalNovelUrl = normalizedUrl,
            source = pluginSource
        )
    }
}
