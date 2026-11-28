package com.abhinavxt.novelforge.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.ai.siteanalyzer.AiSiteAnalyzer
import com.abhinavxt.novelforge.data.ingestion.IngestionCoordinator
import com.abhinavxt.novelforge.data.ingestion.SiteProfile
import com.abhinavxt.novelforge.data.ingestion.SiteProfileStatus
import com.abhinavxt.novelforge.data.ingestion.SiteProfileValidator
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class BrowserViewModel(
    private val coordinator: IngestionCoordinator,
    private val analyzer: AiSiteAnalyzer,
    private val validator: SiteProfileValidator,
    private val repository: NovelRepository
) : ViewModel() {

    sealed interface ActionState {
        data object Idle : ActionState
        data class Working(val message: String) : ActionState
        data class DraftReady(
            val draft: SiteProfile,
            val summary: String,
            val issues: List<String>
        ) : ActionState
        data class Imported(
            val novelId: String,
            val canonicalUrl: String,
            val targetChapterUrl: String?
        ) : ActionState
        data class Message(val text: String, val isError: Boolean = false) : ActionState
    }

    private val _currentUrl = MutableStateFlow("")
    val currentUrl: StateFlow<String> = _currentUrl.asStateFlow()

    private val _activeProfile = MutableStateFlow<SiteProfile?>(null)
    val activeProfile: StateFlow<SiteProfile?> = _activeProfile.asStateFlow()

    private val _actionState = MutableStateFlow<ActionState>(ActionState.Idle)
    val actionState: StateFlow<ActionState> = _actionState.asStateFlow()

    fun onPageUrlChanged(url: String) {
        _currentUrl.value = url
        viewModelScope.launch {
            _activeProfile.value = coordinator.profileStore.getForUrl(url)
        }
    }

    fun dismissActionState() {
        _actionState.value = ActionState.Idle
    }

    /**
     * Runs [AiSiteAnalyzer] on the current page's live DOM (novel/TOC or chapter page),
     * validates the resulting draft locally via [SiteProfileValidator] (up to 2 attempts),
     * and presents a preview for confirmation before saving.
     */
    fun analyzeCurrentPage(url: String, renderedHtml: String, isChapterPage: Boolean) {
        val domain = SiteProfile.domainFromUrl(url)
        if (domain == null) {
            _actionState.value = ActionState.Message("Invalid webpage URL", isError = true)
            return
        }
        viewModelScope.launch {
            _actionState.value = ActionState.Working(
                if (isChapterPage) "Analyzing chapter DOM with AI…" else "Analyzing novel/TOC DOM with AI…"
            )
            val existing = coordinator.profileStore.getForDomain(domain)
            var feedback: String? = null
            var latestDraft: SiteProfile? = null
            var latestSummary = ""
            var latestIssues: List<String> = emptyList()

            for (attempt in 1..2) {
                val res = if (isChapterPage) {
                    analyzer.analyzeChapterPage(domain, url, renderedHtml, existing, feedback)
                } else {
                    analyzer.analyzeNovelAndTocPage(domain, url, renderedHtml, existing, feedback)
                }
                when (res) {
                    is AiSiteAnalyzer.AnalysisResult.NotConfigured -> {
                        _actionState.value = ActionState.Message(
                            "Configure an AI API key in Settings → Translation to use AI Site Analyzer.",
                            isError = true
                        )
                        return@launch
                    }
                    is AiSiteAnalyzer.AnalysisResult.Failed -> {
                        _actionState.value = ActionState.Message("AI analysis failed: ${res.message}", isError = true)
                        return@launch
                    }
                    is AiSiteAnalyzer.AnalysisResult.Success -> {
                        latestDraft = res.draft
                        if (isChapterPage) {
                            val v = validator.validateChapterPage(url, renderedHtml, res.draft)
                            latestSummary = "Chapter: ${v.previewTitle.ifBlank { "(untitled)" }} (${v.charCount} chars)" +
                                (v.resolvedTocUrl?.let { "\nTOC link: $it" } ?: "")
                            latestIssues = v.issues
                            if (v.valid) break
                            feedback = v.issues.joinToString("; ")
                        } else {
                            val v = validator.validateNovelPage(url, renderedHtml, res.draft)
                            latestSummary = "Novel: ${v.previewTitle} by ${v.previewAuthor}\nChapters found: ${v.chapterCount}"
                            latestIssues = v.issues
                            if (v.valid) break
                            feedback = v.issues.joinToString("; ")
                        }
                    }
                }
            }

            val draft = latestDraft
            if (draft == null) {
                _actionState.value = ActionState.Message("Could not produce a Site Profile draft.", isError = true)
                return@launch
            }
            val verifiedDraft = draft.copy(
                verificationStatus = if (latestIssues.isEmpty()) SiteProfileStatus.VERIFIED else SiteProfileStatus.DRAFT
            )
            _actionState.value = ActionState.DraftReady(verifiedDraft, latestSummary, latestIssues)
        }
    }

    fun confirmSaveDraft(draft: SiteProfile) {
        viewModelScope.launch {
            val saved = coordinator.saveAndRegisterProfile(
                draft.copy(verificationStatus = SiteProfileStatus.VERIFIED)
            )
            _activeProfile.value = saved
            _actionState.value = ActionState.Message("Saved Site Profile for ${saved.domain} (v${saved.profileVersion})")
        }
    }

    /**
     * Imports the current page's novel into the library using the saved [SiteProfile]
     * or [JsPluginAdapter] (0 LLM calls). Works on both novel/TOC pages and chapter pages.
     */
    fun importCurrentPage(url: String, renderedHtml: String) {
        viewModelScope.launch {
            _actionState.value = ActionState.Working("Extracting novel details…")
            try {
                val resolution = coordinator.resolveUrl(url, renderedHtml)
                when (resolution) {
                    is IngestionCoordinator.Resolution.MatchedSiteProfile -> {
                        val novel = coordinator.fetchNovel(resolution, renderedHtml)
                        if (novel == null) {
                            _actionState.value = ActionState.Message(
                                "Could not extract novel with profile ${resolution.profile.domain}. Try re-analyzing the page.",
                                isError = true
                            )
                            return@launch
                        }
                        repository.addToLibrary(novel)
                        _actionState.value = ActionState.Imported(
                            novelId = novel.id,
                            canonicalUrl = resolution.canonicalNovelUrl,
                            targetChapterUrl = resolution.targetChapterUrl
                        )
                    }
                    is IngestionCoordinator.Resolution.MatchedJsPlugin -> {
                        val novel = coordinator.fetchNovel(resolution)
                        if (novel == null) {
                            _actionState.value = ActionState.Message("Plugin failed to load novel.", isError = true)
                            return@launch
                        }
                        repository.addToLibrary(novel)
                        _actionState.value = ActionState.Imported(
                            novelId = novel.id,
                            canonicalUrl = resolution.match.canonicalNovelUrl,
                            targetChapterUrl = null
                        )
                    }
                    is IngestionCoordinator.Resolution.Unrecognized -> {
                        _actionState.value = ActionState.Message(
                            "No Site Profile for ${resolution.domain ?: "this site"} yet. Tap \"Analyze\" first.",
                            isError = true
                        )
                    }
                    is IngestionCoordinator.Resolution.InvalidUrl -> {
                        _actionState.value = ActionState.Message("Invalid URL", isError = true)
                    }
                }
            } catch (e: Exception) {
                Logger.e("BrowserViewModel", "Import failed", e)
                _actionState.value = ActionState.Message("Import failed: ${e.message}", isError = true)
            }
        }
    }

    class Factory(
        private val coordinator: IngestionCoordinator,
        private val analyzer: AiSiteAnalyzer,
        private val validator: SiteProfileValidator,
        private val repository: NovelRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            BrowserViewModel(coordinator, analyzer, validator, repository) as T
    }
}
