package com.abhinavxt.novelforge.data.ingestion

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.source.SourceHttp
import com.abhinavxt.novelforge.data.source.net.USER_AGENT
import com.abhinavxt.novelforge.data.source.net.WebViewSupport
import com.abhinavxt.novelforge.util.Logger
import com.abhinavxt.novelforge.util.ReaderText
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Deterministic DOM extraction engine driven strictly by saved [SiteProfile] rules.
 *
 * ZERO LLM calls are ever made here — bulk TOC and chapter fetching execute pure
 * HTTP/DOM CSS selector rules, reusing WebView session cookies and sniffing `<meta charset>`
 * (including GBK / GB18030 / UTF-8).
 */
class DomExtractionEngine(
    private val httpClient: OkHttpClient = SourceHttp.client,
    private val cookieProvider: (String) -> String? = ::defaultWebViewCookies
) {
    data class ExtractedChapter(
        val title: String,
        val content: String,
        val tocUrl: String?
    )

    /**
     * Classifies [url] (and optional rendered [html]) as novel/TOC vs chapter page.
     */
    fun classifyPage(url: String, html: String?, profile: SiteProfile): PageKind {
        val chPattern = profile.chapterContentRules.chapterUrlPattern.trim()
        if (chPattern.isNotEmpty() && runCatching { Regex(chPattern).containsMatchIn(url) }.getOrDefault(false)) {
            return PageKind.CHAPTER
        }
        val novelPattern = profile.novelInfoRules.novelUrlPattern.trim()
        if (novelPattern.isNotEmpty() && runCatching { Regex(novelPattern).containsMatchIn(url) }.getOrDefault(false)) {
            return PageKind.NOVEL_OR_TOC
        }
        if (!html.isNullOrBlank()) {
            val doc = Jsoup.parse(html, url)
            val hasChapterBody = profile.chapterContentRules.contentSelector.isNotBlank() &&
                doc.select(profile.chapterContentRules.contentSelector).text().trim().length >= MIN_CHAPTER_TEXT_CHARS
            val tocCount = if (profile.tocRules.chapterLinkSelector.isNotBlank()) {
                doc.select(profile.tocRules.chapterLinkSelector).size
            } else 0
            if (hasChapterBody && tocCount < 5) return PageKind.CHAPTER
            if (tocCount >= 3) return PageKind.NOVEL_OR_TOC
        }
        return PageKind.UNKNOWN
    }

    /**
     * Resolves a chapter page's parent novel/TOC URL using [ChapterContentRules.tocLinkSelector].
     */
    fun resolveNovelUrlFromChapterHtml(chapterUrl: String, html: String, profile: SiteProfile): String? {
        val selector = profile.chapterContentRules.tocLinkSelector.trim()
        if (selector.isEmpty()) return null
        val doc = Jsoup.parse(html, chapterUrl)
        val el = doc.selectFirst(selector) ?: return null
        val href = el.absUrl("href").ifBlank { el.attr("href") }.trim()
        return href.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    /**
     * Fetches [url] over OkHttp (reusing WebView cookies + User-Agent) and parses with Jsoup's
     * charset-aware InputStream parser (supports HTTP header charset + `<meta charset>` GBK/UTF-8).
     *
     * If [forceWebView] is true, the domain previously returned 403/503, or OkHttp receives
     * HTTP 403/503 (e.g. Cloudflare TLS fingerprinting / JS-rendered pages), automatically
     * falls back to rendering the page in an off-screen Android WebView (0 LLM calls).
     */
    suspend fun fetchHtml(
        url: String,
        charsetMode: String = "auto",
        forceWebView: Boolean = false
    ): String? = withContext(Dispatchers.IO) {
        val domain = SiteProfile.domainFromUrl(url)
        val useWebViewFirst = forceWebView || (domain != null && webViewPreferredDomains.contains(domain))
        if (useWebViewFirst) {
            fetchHtmlViaWebView(url)?.let { return@withContext it }
        }

        try {
            val ua = WebViewSupport.userAgent ?: USER_AGENT
            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", ua)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9,en-US;q=0.8,en;q=0.7")
                .header("Referer", url)
            cookieProvider(url)?.takeIf { it.isNotBlank() }?.let {
                reqBuilder.header("Cookie", it)
            }
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code == 403 || resp.code == 503) {
                    Logger.w(TAG, "HTTP ${resp.code} fetching $url — falling back to off-screen WebView")
                    if (domain != null) webViewPreferredDomains.add(domain)
                    return@withContext fetchHtmlViaWebView(url)
                }
                if (!resp.isSuccessful) {
                    Logger.w(TAG, "HTTP ${resp.code} fetching $url")
                    return@withContext null
                }
                val body = resp.body ?: return@withContext null
                val bytes = body.bytes()
                if (bytes.size > MAX_BODY_BYTES) return@withContext null
                val charset = when (charsetMode.lowercase()) {
                    "utf-8", "utf8" -> "UTF-8"
                    "gbk" -> "GBK"
                    "gb18030" -> "GB18030"
                    else -> body.contentType()?.charset()?.name() // null lets Jsoup sniff <meta charset>
                }
                val doc = Jsoup.parse(ByteArrayInputStream(bytes), charset, url)
                doc.outerHtml()
            }
        } catch (e: Exception) {
            Logger.e(TAG, "Failed fetching $url", e)
            null
        }
    }

    /**
     * Renders [url] in a headless off-screen Android [WebView] (images blocked, JS & cookies enabled)
     * and returns the live rendered DOM HTML. Used for Cloudflare-protected or JS-rendered sites.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun fetchHtmlViaWebView(url: String, timeoutMs: Long = 20_000L): String? {
        val context = WebViewSupport.context ?: return null
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val main = Handler(Looper.getMainLooper())
                val finished = AtomicBoolean(false)
                var webView: WebView? = null

                fun cleanupAndResume(html: String?) {
                    if (!finished.compareAndSet(false, true)) return
                    main.post {
                        runCatching {
                            CookieManager.getInstance().flush()
                            webView?.stopLoading()
                            webView?.destroy()
                            webView = null
                        }
                    }
                    if (cont.isActive) cont.resume(html)
                }

                cont.invokeOnCancellation {
                    if (finished.compareAndSet(false, true)) {
                        main.post {
                            runCatching {
                                webView?.stopLoading()
                                webView?.destroy()
                                webView = null
                            }
                        }
                    }
                }

                main.post {
                    runCatching {
                        CookieManager.getInstance().setAcceptCookie(true)
                        val wv = WebView(context).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.blockNetworkImage = true
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                                    super.onPageFinished(view, loadedUrl)
                                    // Brief settle delay so client-side JS populates chapter text
                                    main.postDelayed({
                                        if (finished.get()) return@postDelayed
                                        view?.evaluateJavascript("document.documentElement.outerHTML") { raw ->
                                            val decoded = runCatching {
                                                JsonParser.parseString(raw).asString
                                            }.getOrNull()
                                            cleanupAndResume(decoded?.takeIf { it.isNotBlank() })
                                        } ?: cleanupAndResume(null)
                                    }, 400L)
                                }
                            }
                            loadUrl(url)
                        }
                        webView = wv
                    }.onFailure { e ->
                        Logger.e(TAG, "Off-screen WebView fetch failed for $url", e)
                        cleanupAndResume(null)
                    }
                }
            }
        }
    }

    /**
     * Extracts novel metadata + full chapter list (following TOC link and TOC pagination).
     * [pageFetcher] defaults to [fetchHtml] so tests can inject static HTML fixtures.
     */
    suspend fun extractNovel(
        novelId: String,
        novelUrl: String,
        profile: SiteProfile,
        initialHtml: String? = null,
        pageFetcher: suspend (String) -> String? = { u -> fetchHtml(u, profile.charsetMode, profile.requiresWebView) }
    ): Novel? {
        val html = initialHtml ?: pageFetcher(novelUrl) ?: return null
        val doc = Jsoup.parse(html, novelUrl)

        val info = profile.novelInfoRules
        val title = selectText(doc, info.titleSelector)
            .ifBlank { doc.title().substringBefore(" - ").substringBefore("_").trim() }
            .ifBlank { "Untitled" }
        val author = selectText(doc, info.authorSelector)
            .replace(AUTHOR_PREFIX_REGEX, "")
            .trim()
            .ifBlank { "Unknown" }
        val description = selectText(doc, info.descriptionSelector)
        val status = selectText(doc, info.statusSelector).ifBlank { "Ongoing" }
        val coverUrl = selectCoverUrl(doc, info.coverSelector)

        // Follow separate TOC page if novel page links to one
        val tocRules = profile.tocRules
        var tocUrl = novelUrl
        var tocDoc = doc
        if (tocRules.tocLinkOnNovelPageSelector.isNotBlank()) {
            val link = doc.selectFirst(tocRules.tocLinkOnNovelPageSelector)
                ?.absUrl("href")
                ?.takeIf { it.startsWith("http") && it != novelUrl }
            if (link != null) {
                pageFetcher(link)?.let {
                    tocUrl = link
                    tocDoc = Jsoup.parse(it, link)
                }
            }
        }

        // Collect chapter links across TOC pagination
        val seenUrls = LinkedHashSet<String>()
        val rawChapters = mutableListOf<Pair<String, String>>() // url -> title
        val visitedPages = HashSet<String>().apply { add(tocUrl) }
        val maxPages = profile.paginationRules.maxTocPages.coerceIn(1, 200)
        var currentDoc: Document? = tocDoc
        var pageCount = 0

        while (currentDoc != null && pageCount < maxPages) {
            pageCount++
            if (tocRules.chapterLinkSelector.isNotBlank()) {
                for (el in currentDoc.select(tocRules.chapterLinkSelector)) {
                    val href = el.absUrl("href").trim()
                    if (!href.startsWith("http://") && !href.startsWith("https://")) continue
                    if (!seenUrls.add(href)) continue
                    val chTitle = if (tocRules.chapterTitleSelector.isNotBlank()) {
                        el.selectFirst(tocRules.chapterTitleSelector)?.text()?.trim().orEmpty()
                    } else {
                        el.text().trim()
                    }.ifBlank { "Chapter ${rawChapters.size + 1}" }
                    rawChapters.add(href to chTitle)
                }
            }

            val nextSel = profile.paginationRules.tocNextPageSelector.trim()
            val nextUrl = if (nextSel.isNotEmpty()) {
                currentDoc.selectFirst(nextSel)?.absUrl("href")?.trim()
            } else null

            if (nextUrl != null && nextUrl.startsWith("http") && visitedPages.add(nextUrl)) {
                val nextHtml = pageFetcher(nextUrl)
                currentDoc = nextHtml?.let { Jsoup.parse(it, nextUrl) }
            } else {
                currentDoc = null
            }
        }

        val ordered = if (tocRules.reverseOrder) rawChapters.reversed() else rawChapters
        val chapters = ordered.mapIndexed { index, (chUrl, chTitle) ->
            Chapter(
                id = chapterIdFor(novelId, chUrl),
                number = index + 1,
                title = chTitle,
                url = chUrl
            )
        }

        return Novel(
            id = novelId,
            title = title,
            author = author,
            coverUrl = coverUrl,
            description = description,
            source = profile.displayName,
            status = status,
            chapters = chapters
        )
    }

    /**
     * Extracts chapter content (and merges multi-page chapters if [PaginationRules.chapterNextPageSelector] is set).
     */
    suspend fun extractChapter(
        chapterUrl: String,
        profile: SiteProfile,
        initialHtml: String? = null,
        pageFetcher: suspend (String) -> String? = { u -> fetchHtml(u, profile.charsetMode, profile.requiresWebView) }
    ): ExtractedChapter? {
        val rules = profile.chapterContentRules
        if (rules.contentSelector.isBlank()) return null

        val firstHtml = initialHtml ?: pageFetcher(chapterUrl) ?: return null
        val visited = HashSet<String>().apply { add(chapterUrl) }
        val maxPages = profile.paginationRules.maxChapterPages.coerceIn(1, 30)
        val parts = mutableListOf<String>()

        var currentUrl = chapterUrl
        var currentHtml: String? = firstHtml
        var chapterTitle = ""
        var tocUrl: String? = null
        var pageCount = 0

        while (currentHtml != null && pageCount < maxPages) {
            pageCount++
            val doc = Jsoup.parse(currentHtml, currentUrl)
            if (pageCount == 1) {
                chapterTitle = selectText(doc, rules.titleSelector)
                tocUrl = resolveNovelUrlFromChapterHtml(currentUrl, currentHtml, profile)
            }
            for (rem in rules.removeSelectors) {
                if (rem.isNotBlank()) runCatching { doc.select(rem).remove() }
            }
            val contentEl = doc.selectFirst(rules.contentSelector)
            val text = contentEl?.let { ReaderText.fromHtml(it.html()) }.orEmpty()
            if (text.isNotBlank()) parts.add(text)

            val nextSel = profile.paginationRules.chapterNextPageSelector.trim()
            val nextUrl = if (nextSel.isNotEmpty()) {
                doc.selectFirst(nextSel)?.absUrl("href")?.trim()
            } else null

            // Only follow next link if it looks like a continuation of the same chapter
            // (different URL, not already visited, and not equal to tocUrl).
            if (nextUrl != null && nextUrl.startsWith("http") && nextUrl != tocUrl && visited.add(nextUrl)) {
                currentUrl = nextUrl
                currentHtml = pageFetcher(nextUrl)
            } else {
                currentHtml = null
            }
        }

        val combined = parts.joinToString("\n\n").trim()
        if (combined.isBlank()) return null
        return ExtractedChapter(
            title = chapterTitle,
            content = combined,
            tocUrl = tocUrl
        )
    }

    private fun selectText(doc: Document, selector: String): String {
        val sel = selector.trim()
        if (sel.isEmpty()) return ""
        return runCatching { doc.selectFirst(sel)?.text()?.trim().orEmpty() }.getOrDefault("")
    }

    private fun selectCoverUrl(doc: Document, selector: String): String? {
        val sel = selector.trim()
        if (sel.isEmpty()) return null
        val el = runCatching { doc.selectFirst(sel) }.getOrNull() ?: return null
        val raw = el.absUrl("src")
            .ifBlank { el.absUrl("data-src") }
            .ifBlank { el.absUrl("content") }
            .ifBlank { el.attr("src") }
            .trim()
        return raw.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    companion object {
        private const val TAG = "DomExtractionEngine"
        private const val MAX_BODY_BYTES = 10 * 1024 * 1024
        private const val MIN_CHAPTER_TEXT_CHARS = 120
        private val webViewPreferredDomains = ConcurrentHashMap.newKeySet<String>()
        private val AUTHOR_PREFIX_REGEX =
            Regex("^(?:作\\s*者|tác\\s*giả|author|by)\\s*[:：]?\\s*", RegexOption.IGNORE_CASE)

        fun chapterIdFor(novelId: String, chapterUrl: String): String {
            val digest = MessageDigest.getInstance("SHA-1").digest(chapterUrl.toByteArray(Charsets.UTF_8))
            val hex = digest.take(5).joinToString("") { "%02x".format(it) }
            return "${novelId}_c$hex"
        }

        private fun defaultWebViewCookies(url: String): String? =
            runCatching { CookieManager.getInstance()?.getCookie(url) }.getOrNull()
    }
}
