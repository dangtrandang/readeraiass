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
            _actionState.value = ActionState.Message("URL trang web không hợp lệ", isError = true)
            return
        }
        viewModelScope.launch {
            _actionState.value = ActionState.Working(
                if (isChapterPage) "Đang dùng AI phân tích trang chương…" else "Đang dùng AI phân tích trang truyện/mục lục…"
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
                            "Vui lòng cấu hình API key AI trong Cài đặt → Dịch truyện để dùng tính năng phân tích trang bằng AI.",
                            isError = true
                        )
                        return@launch
                    }
                    is AiSiteAnalyzer.AnalysisResult.Failed -> {
                        _actionState.value = ActionState.Message("Phân tích AI thất bại: ${res.message}", isError = true)
                        return@launch
                    }
                    is AiSiteAnalyzer.AnalysisResult.Success -> {
                        latestDraft = res.draft
                        if (isChapterPage) {
                            val v = validator.validateChapterPage(url, renderedHtml, res.draft)
                            latestSummary = "Chương: ${v.previewTitle.ifBlank { "(không tiêu đề)" }} (${v.charCount} ký tự)" +
                                (v.resolvedTocUrl?.let { "\nLiên kết mục lục: $it" } ?: "")
                            latestIssues = v.issues
                            if (v.valid) break
                            feedback = v.issues.joinToString("; ")
                        } else {
                            val v = validator.validateNovelPage(url, renderedHtml, res.draft)
                            latestSummary = "Truyện: ${v.previewTitle} — ${v.previewAuthor}\nSố chương tìm thấy: ${v.chapterCount}"
                            latestIssues = v.issues
                            if (v.valid) break
                            feedback = v.issues.joinToString("; ")
                        }
                    }
                }
            }

            val draft = latestDraft
            if (draft == null) {
                _actionState.value = ActionState.Message("Không thể tạo bản nháp Hồ sơ trang.", isError = true)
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
            _actionState.value = ActionState.Message("Đã lưu Hồ sơ trang cho ${saved.domain} (v${saved.profileVersion})")
        }
    }

    /**
     * Imports the current page's novel into the library using the saved [SiteProfile]
     * or [JsPluginAdapter] (0 LLM calls). Works on both novel/TOC pages and chapter pages.
     */
    fun importCurrentPage(url: String, renderedHtml: String) {
        viewModelScope.launch {
            _actionState.value = ActionState.Working("Đang trích xuất thông tin truyện…")
            try {
                val resolution = coordinator.resolveUrl(url, renderedHtml)
                when (resolution) {
                    is IngestionCoordinator.Resolution.MatchedSiteProfile -> {
                        val novel = coordinator.fetchNovel(resolution, renderedHtml)
                        if (novel == null) {
                            _actionState.value = ActionState.Message(
                                "Không thể trích xuất truyện bằng hồ sơ ${resolution.profile.domain}. Hãy thử phân tích lại trang.",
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
                            _actionState.value = ActionState.Message("Plugin không thể tải truyện.", isError = true)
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
                            "Chưa có Hồ sơ trang cho ${resolution.domain ?: "trang này"}. Hãy nhấn \"AI Truyện\" hoặc \"AI Chương\" trước.",
                            isError = true
                        )
                    }
                    is IngestionCoordinator.Resolution.InvalidUrl -> {
                        _actionState.value = ActionState.Message("URL không hợp lệ", isError = true)
                    }
                }
            } catch (e: Exception) {
                Logger.e("BrowserViewModel", "Import failed", e)
                _actionState.value = ActionState.Message("Nhập thất bại: ${e.message}", isError = true)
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
