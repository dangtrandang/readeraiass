package com.abhinavxt.novelforge.data.ingestion

import com.google.gson.Gson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Room-backed repository for [SiteProfile]s keyed by normalized domain.
 */
class SiteProfileStore(
    private val dao: SiteProfileDao,
    private val gson: Gson = Gson()
) {
    private data class RulesPayload(
        val novelInfoRules: NovelInfoRules = NovelInfoRules(),
        val tocRules: TocRules = TocRules(),
        val chapterContentRules: ChapterContentRules = ChapterContentRules(),
        val paginationRules: PaginationRules = PaginationRules()
    )

    fun observeAll(): Flow<List<SiteProfile>> =
        dao.observeAll().map { rows -> rows.mapNotNull { it.toModel() } }

    suspend fun getAll(): List<SiteProfile> =
        dao.getAll().mapNotNull { it.toModel() }

    suspend fun getForDomain(domain: String): SiteProfile? {
        val norm = SiteProfile.normalizeDomain(domain)
        if (norm.isBlank()) return null
        return dao.getByDomain(norm)?.toModel()
    }

    suspend fun getForUrl(url: String): SiteProfile? {
        val domain = SiteProfile.domainFromUrl(url) ?: return null
        return dao.getByDomain(domain)?.toModel()
    }

    suspend fun save(profile: SiteProfile): SiteProfile {
        val norm = profile.normalizedDomain
        require(norm.isNotBlank()) { "SiteProfile domain cannot be blank" }
        val existing = dao.getByDomain(norm)
        val nextVersion = if (existing != null) maxOf(profile.profileVersion, existing.profileVersion + 1) else profile.profileVersion
        val normalized = profile.copy(
            domain = norm,
            displayName = profile.displayName.ifBlank { norm },
            profileVersion = nextVersion,
            updatedAt = System.currentTimeMillis()
        )
        val payload = RulesPayload(
            novelInfoRules = normalized.novelInfoRules,
            tocRules = normalized.tocRules,
            chapterContentRules = normalized.chapterContentRules,
            paginationRules = normalized.paginationRules
        )
        dao.upsert(
            SiteProfileEntity(
                domain = normalized.domain,
                displayName = normalized.displayName,
                profileVersion = normalized.profileVersion,
                verificationStatus = normalized.verificationStatus.name,
                charsetMode = normalized.charsetMode,
                requiresWebView = normalized.requiresWebView,
                rulesJson = gson.toJson(payload),
                updatedAt = normalized.updatedAt
            )
        )
        return normalized
    }

    suspend fun markInvalidated(domain: String) {
        val norm = SiteProfile.normalizeDomain(domain)
        if (norm.isNotBlank()) {
            dao.updateStatus(norm, SiteProfileStatus.INVALIDATED.name)
        }
    }

    suspend fun delete(domain: String) {
        val norm = SiteProfile.normalizeDomain(domain)
        if (norm.isNotBlank()) dao.deleteByDomain(norm)
    }

    private fun SiteProfileEntity.toModel(): SiteProfile? {
        val payload = runCatching { gson.fromJson(rulesJson, RulesPayload::class.java) }.getOrNull()
            ?: RulesPayload()
        val status = runCatching { SiteProfileStatus.valueOf(verificationStatus) }
            .getOrDefault(SiteProfileStatus.DRAFT)
        return SiteProfile(
            domain = domain,
            displayName = displayName,
            profileVersion = profileVersion,
            verificationStatus = status,
            charsetMode = charsetMode,
            requiresWebView = requiresWebView,
            novelInfoRules = payload.novelInfoRules,
            tocRules = payload.tocRules,
            chapterContentRules = payload.chapterContentRules,
            paginationRules = payload.paginationRules,
            updatedAt = updatedAt
        )
    }
}
