package com.abhinavxt.novelforge.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.ai.siteanalyzer.AiSiteAnalyzer
import com.abhinavxt.novelforge.data.ingestion.IngestionCoordinator
import com.abhinavxt.novelforge.data.ingestion.PageKind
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
     * Auto-detects whether the current page is a Novel/TOC page or a Chapter reading page,
     * runs [AiSiteAnalyzer], validates against live WebView fetching (up to 2 attempts),
     * and presents a preview for confirmation.
     */
    fun analyzePageAuto(url: String, renderedHtml: String) {
        val kind = coordinator.extractionEngine.detectLikelyPageKind(url, renderedHtml)
        analyzeCurrentPage(url, renderedHtml, isChapterPage = kind == PageKind.CHAPTER)
    }

    fun analyzeCurrentPage(url: String, renderedHtml: String, isChapterPage: Boolean) {
        val domain = SiteProfile.domainFromUrl(url)
        if (domain == null) {
            _actionState.value = ActionState.Message("URL trang web không hợp lệ", isError = true)
            return
        }
        viewModelScope.launch {
            val detectedKind = coordinator.extractionEngine.detectLikelyPageKind(url, renderedHtml)
            val treatAsChapter = if (isChapterPage && detectedKind == PageKind.NOVEL_OR_TOC) false else isChapterPage

            _actionState.value = ActionState.Working(
                if (treatAsChapter) "Đang dùng AI nhận diện nội dung trang Chương…"
                else "Đang dùng AI nhận diện thông tin Truyện & Mục lục…"
            )
            val existing = coordinator.profileStore.getForDomain(domain)
            val webViewFetcher: suspend (String) -> String? = { u ->
                coordinator.extractionEngine.fetchHtml(u, existing?.charsetMode ?: "auto", forceWebView = true)
            }
            var feedback: String? = null
            var latestDraft: SiteProfile? = null
            var latestSummary = ""
            var latestIssues: List<String> = emptyList()

            for (attempt in 1..2) {
                val res = if (treatAsChapter) {
                    analyzer.analyzeChapterPage(domain, url, renderedHtml, existing, feedback)
                } else {
                    analyzer.analyzeNovelAndTocPage(domain, url, renderedHtml, existing, feedback)
                }
                when (res) {
                    is AiSiteAnalyzer.AnalysisResult.NotConfigured -> {
                        _actionState.value = ActionState.Message(
                            "Vui lòng cấu hình API key AI trong Cài đặt → Dịch truyện trước.",
                            isError = true
                        )
                        return@launch
                    }
                    is AiSiteAnalyzer.AnalysisResult.Failed -> {
                        _actionState.value = ActionState.Message("Phân tích AI thất bại: ${res.message}", isError = true)
                        return@launch
                    }
                    is AiSiteAnalyzer.AnalysisResult.Success -> {
                        val candidate = res.draft.copy(requiresWebView = true)
                        latestDraft = candidate
                        if (treatAsChapter) {
                            val v = validator.validateChapterPage(url, renderedHtml, candidate)
                            latestSummary = "Đã nhận diện trang Chương:\n• Tiêu đề: ${v.previewTitle.ifBlank { "(không tiêu đề)" }}\n• Độ dài: ${v.charCount} ký tự" +
                                (v.resolvedTocUrl?.let { "\n• Link mục lục: $it" } ?: "")
                            latestIssues = v.issues
                            if (v.valid) break
                            feedback = v.issues.joinToString("; ")
                        } else {
                            val v = validator.validateNovelPage(url, renderedHtml, candidate, webViewFetcher)
                            latestSummary = "Đã nhận diện trang Truyện/Mục lục:\n• Tên: ${v.previewTitle}\n• Tác giả: ${v.previewAuthor}\n• Số chương tìm thấy: ${v.chapterCount}"
                            latestIssues = v.issues
                            if (v.valid) break
                            feedback = v.issues.joinToString("; ")
                        }
                    }
                }
            }

            val draft = latestDraft
            if (draft == null) {
                _actionState.value = ActionState.Message("Không thể tạo Hồ sơ trang.", isError = true)
                return@launch
            }
            val verifiedDraft = draft.copy(
                requiresWebView = true,
                verificationStatus = if (latestIssues.isEmpty()) SiteProfileStatus.VERIFIED else SiteProfileStatus.DRAFT
            )
            _actionState.value = ActionState.DraftReady(verifiedDraft, latestSummary, latestIssues)
        }
    }

    fun confirmSaveDraft(draft: SiteProfile) {
        viewModelScope.launch {
            val saved = coordinator.saveAndRegisterProfile(
                draft.copy(requiresWebView = true, verificationStatus = SiteProfileStatus.VERIFIED)
            )
            _activeProfile.value = saved
            val needsChapterRule = saved.chapterContentRules.contentSelector.isBlank() ||
                saved.chapterContentRules.contentSelector == saved.novelInfoRules.descriptionSelector
            val nextHint = if (needsChapterRule) {
                "\n\nGợi ý: Bạn có thể bấm \"+ Nhập truyện này\" ngay — app sẽ tự học nốt cấu trúc trang Chương!"
            } else {
                "\n\nHồ sơ đã hoàn chỉnh! Bấm \"+ Nhập truyện này\" để lưu truyện vào thư viện."
            }
            _actionState.value = ActionState.Message("Đã lưu Hồ sơ trang cho ${saved.domain} (v${saved.profileVersion}).$nextHint")
        }
    }

    /**
     * 1-Tap Smart Import:
     * 1. Uses existing SiteProfile / JsPlugin if it extracts > 0 chapters.
     * 2. If domain is new or existing profile fails (0 chapters), automatically runs AI on the
     *    open page to learn Novel/TOC rules.
     * 3. If chapter prose selector is missing or corrupted (e.g. equal to descriptionSelector),
     *    automatically fetches Chapter 1 once via WebView and learns chapterContentRules with AI!
     */
    fun importCurrentPage(url: String, renderedHtml: String) {
        viewModelScope.launch {
            _actionState.value = ActionState.Working("Đang kiểm tra và trích xuất truyện…")
            try {
                val domain = SiteProfile.domainFromUrl(url)
                if (domain == null) {
                    _actionState.value = ActionState.Message("URL không hợp lệ", isError = true)
                    return@launch
                }
                val webViewFetcher: suspend (String) -> String? = { u ->
                    coordinator.extractionEngine.fetchHtml(u, "auto", forceWebView = true)
                }

                // Step 1: Try JS Plugin first if matched and no SiteProfile exists
                val initialRes = coordinator.resolveUrl(url, renderedHtml, webViewFetcher)
                if (initialRes is IngestionCoordinator.Resolution.MatchedJsPlugin) {
                    val novel = coordinator.fetchNovel(initialRes)
                    if (novel != null && novel.chapters.isNotEmpty()) {
                        repository.addToLibrary(novel)
                        _actionState.value = ActionState.Imported(
                            novelId = novel.id,
                            canonicalUrl = initialRes.match.canonicalNovelUrl,
                            targetChapterUrl = null
                        )
                        return@launch
                    }
                }

                // Step 2: Check existing SiteProfile; if missing or yields 0 chapters, auto-learn with AI!
                var profile = coordinator.profileStore.getForDomain(domain)
                var resolution = initialRes as? IngestionCoordinator.Resolution.MatchedSiteProfile
                var novel = resolution?.let { coordinator.fetchNovel(it, renderedHtml, webViewFetcher) }

                if (profile == null || novel == null || novel.chapters.isEmpty()) {
                    _actionState.value = ActionState.Working("Trang mới hoặc cần cập nhật — AI đang tự học Mục lục…")
                    val detectedKind = coordinator.extractionEngine.detectLikelyPageKind(url, renderedHtml)

                    var targetNovelUrl = url
                    var targetNovelHtml = renderedHtml

                    // If user clicked Import while reading a Chapter page on a brand-new domain, learn chapter first to hop to TOC!
                    if (detectedKind == PageKind.CHAPTER) {
                        val chLearn = analyzer.analyzeChapterPage(domain, url, renderedHtml, profile)
                        if (chLearn is AiSiteAnalyzer.AnalysisResult.NotConfigured) {
                            _actionState.value = ActionState.Message(
                                "Trang này chưa có mẫu sẵn. Vui lòng nhập API key AI trong Cài đặt → Dịch truyện để app tự nhận diện trang web mới.",
                                isError = true
                            )
                            return@launch
                        }
                        if (chLearn is AiSiteAnalyzer.AnalysisResult.Success) {
                            profile = coordinator.saveAndRegisterProfile(
                                chLearn.draft.copy(requiresWebView = true, verificationStatus = SiteProfileStatus.VERIFIED)
                            )
                            _activeProfile.value = profile
                            val tocUrl = coordinator.extractionEngine.resolveNovelUrlFromChapterHtml(url, renderedHtml, profile)
                            if (tocUrl != null) {
                                val fetchedToc = webViewFetcher(tocUrl)
                                if (!fetchedToc.isNullOrBlank()) {
                                    targetNovelUrl = tocUrl
                                    targetNovelHtml = fetchedToc
                                }
                            }
                        }
                    }

                    // Learn Novel + TOC rules on targetNovelUrl
                    var feedback: String? = null
                    for (attempt in 1..2) {
                        val nvRes = analyzer.analyzeNovelAndTocPage(domain, targetNovelUrl, targetNovelHtml, profile, feedback)
                        when (nvRes) {
                            is AiSiteAnalyzer.AnalysisResult.NotConfigured -> {
                                _actionState.value = ActionState.Message(
                                    "Trang này chưa có mẫu sẵn. Vui lòng nhập API key AI trong Cài đặt → Dịch truyện để app tự nhận diện trang web mới.",
                                    isError = true
                                )
                                return@launch
                            }
                            is AiSiteAnalyzer.AnalysisResult.Failed -> {
                                _actionState.value = ActionState.Message("AI nhận diện thất bại: ${nvRes.message}", isError = true)
                                return@launch
                            }
                            is AiSiteAnalyzer.AnalysisResult.Success -> {
                                val candidate = nvRes.draft.copy(requiresWebView = true)
                                val v = validator.validateNovelPage(targetNovelUrl, targetNovelHtml, candidate, webViewFetcher)
                                if (v.chapterCount > 0) {
                                    profile = coordinator.saveAndRegisterProfile(
                                        candidate.copy(verificationStatus = SiteProfileStatus.VERIFIED)
                                    )
                                    _activeProfile.value = profile
                                    break
                                }
                                feedback = v.issues.joinToString("; ")
                            }
                        }
                    }

                    val refreshed = coordinator.resolveUrl(targetNovelUrl, targetNovelHtml, webViewFetcher)
                    resolution = refreshed as? IngestionCoordinator.Resolution.MatchedSiteProfile
                    novel = resolution?.let { coordinator.fetchNovel(it, targetNovelHtml, webViewFetcher) }
                }

                if (profile == null || resolution == null || novel == null || novel.chapters.isEmpty()) {
                    _actionState.value = ActionState.Message(
                        "Không tìm thấy danh sách chương trên trang đang mở. Hãy mở trang Giới thiệu hoặc Mục lục đầy đủ của truyện rồi bấm \"+ Nhập truyện này\".",
                        isError = true
                    )
                    return@launch
                }

                // Step 3: Auto-heal / auto-learn Chapter Content rules if missing or corrupted!
                val chapterSelectorCorrupted = profile.chapterContentRules.contentSelector.isBlank() ||
                    (profile.novelInfoRules.descriptionSelector.isNotBlank() &&
                        profile.chapterContentRules.contentSelector == profile.novelInfoRules.descriptionSelector)
                if (chapterSelectorCorrupted) {
                    val firstChapterUrl = novel.chapters.first().url
                    _actionState.value = ActionState.Working("Đang tự động học cấu trúc nội dung Chương 1…")
                    val sampleChHtml = webViewFetcher(firstChapterUrl)
                    if (!sampleChHtml.isNullOrBlank()) {
                        var chFeedback: String? = null
                        for (attempt in 1..2) {
                            val chRes = analyzer.analyzeChapterPage(domain, firstChapterUrl, sampleChHtml, profile, chFeedback)
                            if (chRes is AiSiteAnalyzer.AnalysisResult.Success) {
                                val candidate = chRes.draft.copy(requiresWebView = true)
                                val cv = validator.validateChapterPage(firstChapterUrl, sampleChHtml, candidate)
                                if (cv.valid) {
                                    profile = coordinator.saveAndRegisterProfile(
                                        candidate.copy(verificationStatus = SiteProfileStatus.VERIFIED)
                                    )
                                    _activeProfile.value = profile
                                    break
                                }
                                chFeedback = cv.issues.joinToString("; ")
                            } else break
                        }
                    } else if (!profile.requiresWebView) {
                        profile = coordinator.saveAndRegisterProfile(profile.copy(requiresWebView = true))
                        _activeProfile.value = profile
                    }
                } else if (!profile.requiresWebView) {
                    // Ensure WebView mode stays saved for Cloudflare-protected domains opened via Browser
                    profile = coordinator.saveAndRegisterProfile(profile.copy(requiresWebView = true))
                    _activeProfile.value = profile
                }

                repository.addToLibrary(novel)
                _actionState.value = ActionState.Imported(
                    novelId = novel.id,
                    canonicalUrl = resolution.canonicalNovelUrl,
                    targetChapterUrl = if (url != resolution.canonicalNovelUrl && resolution.targetChapterUrl != null) url else resolution.targetChapterUrl
                )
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
