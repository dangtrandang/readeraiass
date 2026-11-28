package com.abhinavxt.novelforge.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.ingestion.IngestionCoordinator
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.source.NovelUrlResolver
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.web.WebArticle
import com.abhinavxt.novelforge.data.web.WebPageImporter
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * State + flow for the "Add from URL" screen.
 *
 * Two pipelines share one screen, chosen by whether the URL belongs to
 * a source we know:
 *
 *   MATCHED SOURCE
 *     start(url) -> Resolving -> Fetching -> Ready -> confirmAdd()
 *
 *   ANY OTHER PAGE  (the web-article path)
 *     start(url) -> Resolving -> ReadingPage -> ArticleReady
 *                -> saveArticle() -> Saving -> Saved
 *
 * The second pipeline is what makes "paste any webpage" work: when the
 * resolver has no match we no longer dead-end, we extract the readable
 * text and offer to save it as a one-chapter local book. From there the
 * existing EPUB export on the detail screen produces a real .epub.
 *
 * [confirmAdd] / [saveArticle] are the user pressing the CTA. Both write
 * to the DB; navigation happens in the composable so back-stack concerns
 * stay in the UI.
 */
class ImportFromUrlViewModel(
    private val repository: NovelRepository,
    private val webImporter: WebPageImporter,
    private val ingestionCoordinator: IngestionCoordinator? = null
) : ViewModel() {

    sealed class UiState {
        data object Resolving : UiState()
        data class Fetching(val sourceName: String) : UiState()

        /** Web-article path: fetching + extracting an unrecognised page. */
        data class ReadingPage(val host: String) : UiState()

        /** Web-article path: extraction succeeded, awaiting confirmation. */
        data class ArticleReady(val article: WebArticle) : UiState()

        /** Writing the novel or web article to the library. */
        data object Saving : UiState()

        /** Terminal success — DB write completed, safe to navigate. */
        data class Saved(
            val novelId: String,
            val title: String,
            val canonicalUrl: String = ""
        ) : UiState()

        data class Error(
            val url: String,
            val message: String,
            val retryable: Boolean = true
        ) : UiState()

        data class Ready(
            val novelId: String,
            val canonicalUrl: String,
            val sourceName: String,
            val title: String,
            val author: String,
            val description: String,
            val coverUrl: String,
            val chapterCount: Int,
            val alreadyInLibrary: Boolean,
            val targetChapterUrl: String? = null
        ) : UiState()
    }

    private val _uiState = MutableStateFlow<UiState>(UiState.Resolving)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    // Remembered for retry(). Only the original URL is needed — we'll
    // re-run the whole pipeline.
    private var lastUrl: String = ""

    // Held from the preview fetch so confirmAdd() writes directly to Room
    // without a second network round-trip or navigation race.
    private var pendingNovel: Novel? = null

    /**
     * Start the resolve -> fetch pipeline. Idempotent; calling twice with
     * the same URL while already working is a no-op.
     */
    fun start(url: String) {
        if (url == lastUrl && _uiState.value !is UiState.Resolving) return
        lastUrl = url
        run(url)
    }

    fun retry() {
        if (lastUrl.isNotBlank()) run(lastUrl)
    }

    private fun run(url: String) {
        _uiState.value = UiState.Resolving
        pendingNovel = null

        viewModelScope.launch {
            if (ingestionCoordinator != null) {
                when (val res = ingestionCoordinator.resolveUrl(url)) {
                    is IngestionCoordinator.Resolution.InvalidUrl -> {
                        _uiState.value = UiState.Error(
                            url = url,
                            message = "Liên kết không hợp lệ. Hãy dán đầy đủ địa chỉ " +
                                    "trang web bạn muốn lưu.",
                            retryable = false
                        )
                        return@launch
                    }
                    is IngestionCoordinator.Resolution.Unrecognized -> {
                        runWebArticle(res.normalizedUrl)
                        return@launch
                    }
                    is IngestionCoordinator.Resolution.MatchedSiteProfile -> {
                        _uiState.value = UiState.Fetching(sourceName = res.source.name)
                        val novel = try {
                            ingestionCoordinator.fetchNovel(res)
                        } catch (e: Exception) {
                            Logger.e("ImportFromUrl", "SiteProfile fetchNovel failed", e)
                            null
                        }
                        if (novel == null || novel.chapters.isEmpty()) {
                            _uiState.value = UiState.Error(
                                url = url,
                                message = "Không lấy được danh sách chương tự động cho trang này (có thể do tường lửa hoặc hồ sơ cũ). " +
                                        "Hãy bấm \"Trình duyệt\" bên dưới rồi bấm \"+ Nhập truyện này\" để AI tự nhận diện."
                            )
                            return@launch
                        }
                        pendingNovel = novel
                        val inLibrary = repository.isInLibrary(res.novelId)
                        _uiState.value = UiState.Ready(
                            novelId = res.novelId,
                            canonicalUrl = res.canonicalNovelUrl,
                            sourceName = res.source.name,
                            title = novel.title,
                            author = novel.author,
                            description = novel.description,
                            coverUrl = novel.coverUrl ?: "",
                            chapterCount = novel.chapters.size,
                            alreadyInLibrary = inLibrary,
                            targetChapterUrl = res.targetChapterUrl
                        )
                        return@launch
                    }
                    is IngestionCoordinator.Resolution.MatchedJsPlugin -> {
                        val match = res.match
                        _uiState.value = UiState.Fetching(sourceName = match.source.name)
                        val novel = try {
                            repository.fetchNovelDetails(match.novelId, match.canonicalNovelUrl)
                        } catch (e: Exception) {
                            Logger.e("ImportFromUrl", "fetchNovelDetails failed", e)
                            null
                        }
                        if (novel == null) {
                            _uiState.value = UiState.Error(
                                url = url,
                                message = "Đã tìm thấy nguồn (${match.source.name}) nhưng không thể " +
                                        "tải truyện này. Liên kết có thể bị hỏng hoặc trang web " +
                                        "tạm thời không khả dụng."
                            )
                            return@launch
                        }
                        pendingNovel = novel
                        val inLibrary = repository.isInLibrary(match.novelId)
                        _uiState.value = UiState.Ready(
                            novelId = match.novelId,
                            canonicalUrl = match.canonicalNovelUrl,
                            sourceName = match.source.name,
                            title = novel.title,
                            author = novel.author,
                            description = novel.description,
                            coverUrl = novel.coverUrl ?: "",
                            chapterCount = novel.chapters.size,
                            alreadyInLibrary = inLibrary
                        )
                        return@launch
                    }
                }
            }

            // Fallback when coordinator is not injected (unit tests)
            val resolved = NovelUrlResolver.resolve(url)
            val source = resolved?.let { SourceManager.getSource(it.sourceId) }

            if (resolved == null || source == null) {
                runWebArticle(url)
                return@launch
            }

            _uiState.value = UiState.Fetching(sourceName = source.name)

            val novel = try {
                repository.fetchNovelDetails(resolved.novelId, resolved.canonicalUrl)
            } catch (e: Exception) {
                Logger.e("ImportFromUrl", "fetchNovelDetails failed", e)
                null
            }

            if (novel == null) {
                _uiState.value = UiState.Error(
                    url = url,
                    message = "Đã tìm thấy nguồn (${source.name}) nhưng không thể " +
                            "tải truyện này. Liên kết có thể bị hỏng hoặc trang web " +
                            "tạm thời không khả dụng."
                )
                return@launch
            }

            pendingNovel = novel
            val inLibrary = repository.isInLibrary(resolved.novelId)

            _uiState.value = UiState.Ready(
                novelId = resolved.novelId,
                canonicalUrl = resolved.canonicalUrl,
                sourceName = source.name,
                title = novel.title,
                author = novel.author,
                description = novel.description,
                coverUrl = novel.coverUrl ?: "",
                chapterCount = novel.chapters.size,
                alreadyInLibrary = inLibrary
            )
        }
    }

    /**
     * Web-article path. Kept separate from [run] so the matched-source
     * flow above reads exactly as it did before.
     */
    private suspend fun runWebArticle(url: String) {
        val normalized = NovelUrlResolver.normalize(url)
        if (normalized == null || !normalized.startsWith("http")) {
            _uiState.value = UiState.Error(
                url = url,
                message = "Liên kết không hợp lệ. Hãy dán đầy đủ địa chỉ " +
                        "trang web bạn muốn lưu.",
                retryable = false
            )
            return
        }

        _uiState.value = UiState.ReadingPage(host = hostOf(normalized))

        when (val result = webImporter.load(normalized)) {
            is WebPageImporter.LoadResult.Success ->
                _uiState.value = UiState.ArticleReady(result.article)
            is WebPageImporter.LoadResult.Failure ->
                _uiState.value = UiState.Error(url = normalized, message = result.message)
        }
    }

    /**
     * Save the currently-previewed article to the library.
     * No-op unless we're in [UiState.ArticleReady], so a double-tap on the
     * CTA can't write the page twice.
     */
    fun saveArticle() {
        val ready = _uiState.value as? UiState.ArticleReady ?: return
        _uiState.value = UiState.Saving

        viewModelScope.launch {
            try {
                val novelId = webImporter.save(ready.article)
                _uiState.value = UiState.Saved(novelId = novelId, title = ready.article.title)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("ImportFromUrl", "saveArticle failed", e)
                _uiState.value = UiState.Error(
                    url = ready.article.url,
                    message = "Không thể lưu trang này vào thư viện. " +
                            "Bộ nhớ có thể đã đầy."
                )
            }
        }
    }

    /**
     * Write the currently-Ready novel to the library. Safe to call
     * even if already in library (upsert). Caller navigates to detail
     * after this returns.
     */
    fun confirmAdd() {
        val ready = _uiState.value as? UiState.Ready ?: return
        _uiState.value = UiState.Saving

        viewModelScope.launch {
            val novel = pendingNovel ?: try {
                repository.fetchNovelDetails(ready.novelId, ready.canonicalUrl)
            } catch (e: Exception) {
                Logger.e("ImportFromUrl", "confirmAdd refetch failed", e)
                null
            }

            if (novel != null) {
                repository.addToLibrary(novel)
            }
            _uiState.value = UiState.Saved(
                novelId = ready.novelId,
                title = ready.title,
                canonicalUrl = ready.canonicalUrl
            )
        }
    }

    private fun hostOf(url: String): String = try {
        java.net.URI(url).host?.removePrefix("www.").orEmpty()
    } catch (e: Exception) {
        ""
    }

    class Factory(
        private val repository: NovelRepository,
        context: Context
    ) : ViewModelProvider.Factory {
        // applicationContext only — a ViewModel outlives the Activity.
        private val appContext = context.applicationContext

        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            val coordinator = (appContext as? NovelReaderApplication)
                ?.ingestionContainer
                ?.ingestionCoordinator
            return ImportFromUrlViewModel(
                repository = repository,
                webImporter = WebPageImporter(appContext),
                ingestionCoordinator = coordinator
            ) as T
        }
    }
}