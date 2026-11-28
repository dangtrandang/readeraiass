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
            return detectLikelyPageKind(url, html)
        }
        return PageKind.UNKNOWN
    }

    /**
     * Heuristic 0-LLM classifier used before a SiteProfile exists (or to prevent running
     * `analyzeChapterPage` on a Novel/TOC page by mistake).
     */
    fun detectLikelyPageKind(url: String, html: String): PageKind {
        val doc = Jsoup.parse(html, url)
        val navTexts = doc.select("a").map { it.text().trim() }
        val hasChapterNav = navTexts.any { PREV_NEXT_CHAPTER_REGEX.containsMatchIn(it) }
        val chapterLikeLinks = doc.select("a[href]").count { a ->
            val href = a.absUrl("href").ifBlank { a.attr("href") }
            val text = a.text().trim()
            href.isNotBlank() && (CHAPTER_TITLE_HINT_REGEX.containsMatchIn(text) || CHAPTER_HREF_HINT_REGEX.containsMatchIn(href))
        }
        val bodyParagraphChars = doc.select("p, #content, #chaptercontent, .chapter-content, .read-content, article")
            .sumOf { it.ownText().trim().length }

        return when {
            hasChapterNav && chapterLikeLinks < 12 -> PageKind.CHAPTER
            chapterLikeLinks >= 8 -> PageKind.NOVEL_OR_TOC
            bodyParagraphChars >= 600 && !url.endsWith("/") -> PageKind.CHAPTER
            else -> PageKind.NOVEL_OR_TOC
        }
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
        val metaDoc = stripRecommendationSections(doc.clone())

        val info = profile.novelInfoRules
        val title = extractCanonicalTitle(doc, metaDoc, info.titleSelector)
        val author = extractCanonicalAuthor(doc, metaDoc, info.authorSelector)
        val description = extractCanonicalDescription(doc, metaDoc, info.descriptionSelector)
        val status = metaContent(doc, "meta[property=og:novel:status]")
            .ifBlank { selectTextWithLinkFallback(metaDoc, info.statusSelector) }
            .ifBlank { "Ongoing" }
        val coverUrl = extractCanonicalCoverUrl(doc, metaDoc, info.coverSelector)

        val tocRules = profile.tocRules
        val chPatternRegex = profile.chapterContentRules.chapterUrlPattern.trim()
            .takeIf { it.isNotEmpty() }
            ?.let { runCatching { Regex(it) }.getOrNull() }

        // Collect chapters available directly on [novelUrl] (plus any pagination from novelUrl)
        val directChapters = collectChaptersAcrossPages(
            startUrl = novelUrl,
            startDoc = doc,
            profile = profile,
            novelUrl = novelUrl,
            pageFetcher = pageFetcher
        )

        // Also check separate full-TOC page (configured selector OR automatic Biquge full-TOC link discovery
        // when the novel info page only previews ~0–25 latest chapters).
        val separateTocUrl = resolveFullTocUrl(doc, novelUrl, tocRules.tocLinkOnNovelPageSelector, chPatternRegex)
        val rawChapters = if (separateTocUrl != null) {
            val tocHtml = pageFetcher(separateTocUrl)
            if (tocHtml != null) {
                val tocChapters = collectChaptersAcrossPages(
                    startUrl = separateTocUrl,
                    startDoc = Jsoup.parse(tocHtml, separateTocUrl),
                    profile = profile,
                    novelUrl = novelUrl,
                    pageFetcher = pageFetcher
                )
                if (tocChapters.size > directChapters.size) tocChapters else directChapters
            } else {
                directChapters
            }
        } else {
            directChapters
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

    private fun resolveFullTocUrl(
        doc: Document,
        novelUrl: String,
        configuredSelector: String,
        chapterUrlRegex: Regex?
    ): String? {
        fun isValidTocCandidate(href: String): Boolean {
            if (!href.startsWith("http://") && !href.startsWith("https://")) return false
            if (href == novelUrl) return false
            if (SiteProfile.domainFromUrl(href) != SiteProfile.domainFromUrl(novelUrl)) return false
            // Never mistake an individual chapter reading URL for a TOC page!
            if (chapterUrlRegex != null && chapterUrlRegex.containsMatchIn(href)) return false
            return true
        }

        // OpenGraph canonical TOC URL (standard across Biquge / PTWXZ / Jieqi novel pages)
        val ogReadUrl = doc.selectFirst("meta[property=og:novel:read_url]")
            ?.let { it.absUrl("content").ifBlank { it.attr("content").trim() } }
            .orEmpty()
        if (isValidTocCandidate(ogReadUrl)) return ogReadUrl

        if (configuredSelector.isNotBlank()) {
            val candidates = runCatching { doc.select(configuredSelector) }.getOrNull().orEmpty()
            val best = candidates.firstOrNull { a ->
                val href = a.absUrl("href").trim()
                isValidTocCandidate(href) && TOC_LINK_TEXT_REGEX.containsMatchIn(a.text())
            } ?: candidates.firstOrNull { a ->
                val href = a.absUrl("href").trim()
                isValidTocCandidate(href) && (href.endsWith("/") || href.contains("index") || href.contains("catalog") || href.contains("chapters"))
            } ?: candidates.firstOrNull { a ->
                isValidTocCandidate(a.absUrl("href").trim())
            }
            best?.absUrl("href")?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        }

        // Fallback discovery for novel info pages (e.g. /book/204486.html -> /book/204486/)
        val basePrefix = novelUrl.removeSuffix(".html").removeSuffix(".htm").trimEnd('/')
        val autoCandidate = doc.select("a[href]").firstOrNull { a ->
            val href = a.absUrl("href").trim()
            val text = a.text().trim()
            isValidTocCandidate(href) && (
                TOC_LINK_TEXT_REGEX.containsMatchIn(text) ||
                    href.trimEnd('/') == basePrefix
                )
        }
        return autoCandidate?.absUrl("href")?.trim()?.takeIf { it.isNotBlank() }
    }

    private suspend fun collectChaptersAcrossPages(
        startUrl: String,
        startDoc: Document,
        profile: SiteProfile,
        novelUrl: String,
        pageFetcher: suspend (String) -> String?
    ): List<Pair<String, String>> {
        val tocRules = profile.tocRules
        val seenUrls = LinkedHashSet<String>()
        val rawChapters = mutableListOf<Pair<String, String>>()
        val visitedPages = HashSet<String>().apply { add(startUrl) }
        val maxPages = profile.paginationRules.maxTocPages.coerceIn(1, 200)
        var currentDoc: Document? = startDoc
        var pageCount = 0

        while (currentDoc != null && pageCount < maxPages) {
            pageCount++
            val elements = if (tocRules.chapterLinkSelector.isNotBlank()) {
                runCatching { currentDoc.select(tocRules.chapterLinkSelector) }.getOrNull().orEmpty()
            } else emptyList()

            val effectiveElements = if (elements.isNotEmpty()) elements else fallbackChapterLinks(currentDoc, novelUrl, startUrl)
            for (el in effectiveElements) {
                val href = el.absUrl("href").trim()
                if (!href.startsWith("http://") && !href.startsWith("https://")) continue
                if (href == novelUrl || href == startUrl) continue
                if (!seenUrls.add(href)) continue
                val chTitle = if (tocRules.chapterTitleSelector.isNotBlank()) {
                    el.selectFirst(tocRules.chapterTitleSelector)?.text()?.trim().orEmpty()
                } else {
                    el.text().trim()
                }.ifBlank { "Chapter ${rawChapters.size + 1}" }
                rawChapters.add(href to chTitle)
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
        return rawChapters
    }

    private fun fallbackChapterLinks(doc: Document, novelUrl: String, tocUrl: String): List<org.jsoup.nodes.Element> {
        val bookPrefix = novelUrl.removeSuffix(".html").removeSuffix(".htm").trimEnd('/') + "/"
        val scoped = doc.select("a[href]").filter { a ->
            val href = a.absUrl("href").trim()
            href.startsWith(bookPrefix) && href != tocUrl && href != novelUrl && !TOC_LINK_TEXT_REGEX.containsMatchIn(a.text())
        }
        return if (scoped.size >= 5) scoped else emptyList()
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

    private fun stripRecommendationSections(doc: Document): Document {
        runCatching {
            doc.select(".tuijian, #tuijian, [class*=recommend], [id*=recommend], [class*=hotbook], [class*=hot-list]").remove()
            for (heading in doc.select("h2, h3, h4, dt, .title, .hd, .bar")) {
                if (RECOMMENDATION_HEADING_REGEX.containsMatchIn(heading.ownText().ifBlank { heading.text() })) {
                    val parent = heading.parent()
                    if (parent != null && parent.tagName() != "body" && parent.selectFirst("h1") == null) {
                        parent.remove()
                    } else {
                        var sib = heading.nextElementSibling()
                        heading.remove()
                        while (sib != null) {
                            val next = sib.nextElementSibling()
                            sib.remove()
                            sib = next
                        }
                    }
                }
            }
        }
        return doc
    }

    private fun metaContent(doc: Document, selector: String): String =
        runCatching { doc.selectFirst(selector)?.attr("content")?.trim().orEmpty() }.getOrDefault("")

    private fun selectTextWithLinkFallback(doc: Document, selector: String): String {
        val sel = selector.trim()
        if (sel.isEmpty()) return ""
        val direct = selectText(doc, sel)
        if (direct.isNotBlank()) return direct
        // A selector learned on a TOC subpage (e.g. `.book .right h1 a`) misses on the book info page
        // where `<h1>` is plain text without an `<a>` child.
        if (sel.endsWith(" a")) {
            return selectText(doc, sel.removeSuffix(" a").trim())
        }
        return ""
    }

    private fun extractCanonicalTitle(doc: Document, metaDoc: Document, titleSelector: String): String {
        val ogBookName = metaContent(doc, "meta[property=og:novel:book_name]")
        if (ogBookName.isNotBlank()) return ogBookName

        val headTitle = metaContent(doc, "meta[property=og:title]").ifBlank { doc.title().trim() }
        val topH1 = metaDoc.selectFirst("h1")?.text()?.trim().orEmpty()
        val selectorTitle = selectTextWithLinkFallback(metaDoc, titleSelector)

        if (selectorTitle.isNotBlank()) {
            // Guard against matching a sidebar / recommendation book title not present in <title>
            val mismatchedWithHead = headTitle.isNotBlank() &&
                !headTitle.contains(selectorTitle) &&
                topH1.isNotBlank() &&
                headTitle.contains(topH1)
            return if (mismatchedWithHead) topH1 else selectorTitle
        }
        if (topH1.isNotBlank()) return topH1
        return headTitle
            .substringBefore("_")
            .substringBefore(" - ")
            .substringBefore("最新章节")
            .substringBefore("(")
            .substringBefore("（")
            .trim()
            .ifBlank { "Untitled" }
    }

    private fun extractCanonicalAuthor(doc: Document, metaDoc: Document, authorSelector: String): String {
        val ogAuthor = metaContent(doc, "meta[property=og:novel:author]")
        if (ogAuthor.isNotBlank()) return ogAuthor.replace(AUTHOR_PREFIX_REGEX, "").trim()

        val selected = selectTextWithLinkFallback(metaDoc, authorSelector)
            .replace(AUTHOR_PREFIX_REGEX, "")
            .trim()
        if (selected.isNotBlank()) return selected

        val bodyAuthor = INLINE_AUTHOR_REGEX.find(metaDoc.text())?.groupValues?.getOrNull(1)?.trim().orEmpty()
        return bodyAuthor.ifBlank { "Unknown" }
    }

    private fun extractCanonicalDescription(doc: Document, metaDoc: Document, descriptionSelector: String): String {
        val selected = selectText(metaDoc, descriptionSelector)
        if (selected.isNotBlank()) return selected
        val ogDesc = metaContent(doc, "meta[property=og:description]")
            .ifBlank { metaContent(doc, "meta[name=description]") }
        if (ogDesc.isNotBlank()) return ogDesc
        val leafSelector = descriptionSelector.trim().substringAfterLast(' ').takeIf { it.startsWith(".") || it.startsWith("#") }
        if (leafSelector != null) {
            selectText(metaDoc, leafSelector).takeIf { it.isNotBlank() }?.let { return it }
        }
        return selectText(metaDoc, ".intro, #intro, .book-intro, .synopsis")
    }

    private fun extractCanonicalCoverUrl(doc: Document, metaDoc: Document, selector: String): String? {
        fun extractFromElement(el: org.jsoup.nodes.Element?): String? {
            if (el == null) return null
            val candidates = listOf(
                el.absUrl("data-original"),
                el.absUrl("data-src"),
                el.absUrl("data-lazy-src"),
                el.absUrl("src"),
                el.absUrl("content"),
                el.attr("content").trim(),
                el.attr("data-original").trim(),
                el.attr("src").trim()
            )
            return candidates.firstOrNull { raw ->
                (raw.startsWith("http://") || raw.startsWith("https://")) &&
                    !COVER_PLACEHOLDER_REGEX.containsMatchIn(raw)
            }
        }

        // 1. Canonical OpenGraph novel cover in <head> (immune to sidebar / recommendation cards!)
        for (ogSel in listOf("meta[property=og:novel:image]", "meta[property=og:image]", "meta[name=og:image]")) {
            val ogUrl = extractFromElement(doc.selectFirst(ogSel))
            if (ogUrl != null && !SITE_LOGO_REGEX.containsMatchIn(ogUrl)) {
                return ogUrl
            }
        }

        // 2. Configured selector on recommendation-stripped metaDoc
        val sel = selector.trim()
        if (sel.isNotEmpty()) {
            extractFromElement(runCatching { metaDoc.selectFirst(sel) }.getOrNull())?.let { return it }
        }

        // 3. Common book cover containers on metaDoc
        val fallbackSelectors = listOf(
            "#fmimg img",
            ".book-img img",
            ".book-info img",
            ".detail img",
            ".book .cover img",
            ".cover img"
        )
        for (fb in fallbackSelectors) {
            extractFromElement(metaDoc.selectFirst(fb))?.let { return it }
        }
        return null
    }

    companion object {
        private const val TAG = "DomExtractionEngine"
        private const val MAX_BODY_BYTES = 10 * 1024 * 1024
        private const val MIN_CHAPTER_TEXT_CHARS = 120
        private val webViewPreferredDomains = ConcurrentHashMap.newKeySet<String>()
        private val AUTHOR_PREFIX_REGEX =
            Regex("^(?:作\\s*者|tác\\s*giả|author|by)\\s*[:：]?\\s*", RegexOption.IGNORE_CASE)
        private val TOC_LINK_TEXT_REGEX =
            Regex("(?:完整目录|全部章节|查看目录|章节目录|目录列表|完整章节|table\\s*of\\s*contents|all\\s*chapters)", RegexOption.IGNORE_CASE)
        private val PREV_NEXT_CHAPTER_REGEX =
            Regex("(?:上一章|下一章|上一页|下一页|prev(?:ious)?\\s*chapter|next\\s*chapter)", RegexOption.IGNORE_CASE)
        private val CHAPTER_TITLE_HINT_REGEX =
            Regex("(?:第[0-9零一二三四五六七八九十百千万]+[章节回]|chapter\\s*\\d+|chương\\s*\\d+)", RegexOption.IGNORE_CASE)
        private val CHAPTER_HREF_HINT_REGEX =
            Regex("/\\d{4,}\\.html?$")
        private val COVER_PLACEHOLDER_REGEX =
            Regex("(?:nocover|noimg|default[_-]?cover|blank\\.gif|loading\\.gif)", RegexOption.IGNORE_CASE)
        private val SITE_LOGO_REGEX =
            Regex("(?:^|/)(?:logo|favicon|site[_-]?icon|banner)(?:[._-]|$)", RegexOption.IGNORE_CASE)
        private val RECOMMENDATION_HEADING_REGEX =
            Regex("(?:推荐阅读|猜你喜欢|热门推荐|同类推荐|相关推荐|新书推荐|recommended\\s+for\\s+you)", RegexOption.IGNORE_CASE)
        private val INLINE_AUTHOR_REGEX =
            Regex("(?:作\\s*者|tác\\s*giả|author)\\s*[:：]\\s*([^\\s|<>/]{1,30})", RegexOption.IGNORE_CASE)

        fun chapterIdFor(novelId: String, chapterUrl: String): String {
            val digest = MessageDigest.getInstance("SHA-1").digest(chapterUrl.toByteArray(Charsets.UTF_8))
            val hex = digest.take(5).joinToString("") { "%02x".format(it) }
            return "${novelId}_c$hex"
        }

        private fun defaultWebViewCookies(url: String): String? =
            runCatching { CookieManager.getInstance()?.getCookie(url) }.getOrNull()
    }
}
