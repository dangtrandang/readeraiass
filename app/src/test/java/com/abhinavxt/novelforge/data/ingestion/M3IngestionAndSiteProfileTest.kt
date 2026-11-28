package com.abhinavxt.novelforge.data.ingestion

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.ai.siteanalyzer.AiSiteAnalyzer
import com.abhinavxt.novelforge.data.ai.siteanalyzer.DomSnapshotSanitizer
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.ChapterEntity
import com.abhinavxt.novelforge.data.database.NovelEntity
import com.abhinavxt.novelforge.data.infra.llm.LlmGateway
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.data.storage.AudioCacheStore
import com.abhinavxt.novelforge.data.storage.ChapterVersionKind
import com.abhinavxt.novelforge.data.storage.ChapterVersionStore
import com.abhinavxt.novelforge.data.storage.DiskChapterStorage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class M3IngestionAndSiteProfileTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var diskStorage: DiskChapterStorage
    private lateinit var versionStore: ChapterVersionStore
    private lateinit var profileStore: SiteProfileStore
    private lateinit var engine: DomExtractionEngine
    private lateinit var validator: SiteProfileValidator
    private lateinit var coordinator: IngestionCoordinator

    private class FakeLlmGateway(
        private val responses: ArrayDeque<String>
    ) : LlmGateway {
        var callCount: Int = 0
            private set

        override fun isConfigured(): Boolean = true

        override suspend fun complete(systemPrompt: String, userPrompt: String): String {
            callCount++
            return responses.removeFirstOrNull()
                ?: error("Unexpected LLM call #$callCount")
        }
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        diskStorage = DiskChapterStorage(File(tempFolder.root, "chapter_store"))
        val audioCache = AudioCacheStore(File(tempFolder.root, "audio_cache"))
        versionStore = ChapterVersionStore(db, diskStorage, audioCache)
        profileStore = SiteProfileStore(db.siteProfileDao())
        engine = DomExtractionEngine()
        validator = SiteProfileValidator(engine)
        coordinator = IngestionCoordinator(
            profileStore = profileStore,
            extractionEngine = engine,
            jsPluginAdapter = JsPluginAdapter(),
            versionStore = versionStore
        )
    }

    @After
    fun tearDown() {
        SourceManager.unregisterSource("sp-biquge.test")
        SourceManager.unregisterSource("sp-example.test")
        db.close()
    }

    @Test
    fun siteProfileStore_normalizesDomainAndBumpsVersionOnUpdate() = runBlocking {
        val draft = SiteProfile(
            domain = "www.Biquge.TEST",
            displayName = "Biquge Test",
            novelInfoRules = NovelInfoRules(titleSelector = "h1.book-title"),
            tocRules = TocRules(chapterLinkSelector = "#list dd a"),
            verificationStatus = SiteProfileStatus.DRAFT
        )
        val savedV1 = profileStore.save(draft)
        assertEquals("biquge.test", savedV1.normalizedDomain)
        assertEquals(1, savedV1.profileVersion)

        val fetchedFromMobile = profileStore.getForUrl("https://m.biquge.test/book/123/")
        assertNotNull(fetchedFromMobile)
        assertEquals("Biquge Test", fetchedFromMobile!!.displayName)

        val savedV2 = profileStore.save(
            savedV1.copy(
                chapterContentRules = ChapterContentRules(contentSelector = "#content"),
                verificationStatus = SiteProfileStatus.VERIFIED
            )
        )
        assertEquals(2, savedV2.profileVersion)
        assertEquals(SiteProfileStatus.VERIFIED, savedV2.verificationStatus)
        assertEquals("#content", profileStore.getForDomain("biquge.test")?.chapterContentRules?.contentSelector)
    }

    @Test
    fun domExtractionEngine_extractsPaginatedTocAndMultiPageChineseChapter() = runBlocking {
        val profile = SiteProfile(
            domain = "biquge.test",
            displayName = "Biquge Test",
            novelInfoRules = NovelInfoRules(
                titleSelector = "div#info h1",
                authorSelector = "div#info p.author",
                descriptionSelector = "div#intro",
                coverSelector = "div#fmimg img",
                novelUrlPattern = "/book/\\d+/?$"
            ),
            tocRules = TocRules(
                chapterLinkSelector = "div#list dd a"
            ),
            chapterContentRules = ChapterContentRules(
                titleSelector = "h1.chap-title",
                contentSelector = "div#content",
                removeSelectors = listOf(".ad-banner", "script"),
                tocLinkSelector = "a.back-toc",
                chapterUrlPattern = "/book/\\d+/\\d+\\.html$"
            ),
            paginationRules = PaginationRules(
                tocNextPageSelector = "a.toc-next",
                chapterNextPageSelector = "a.chap-next",
                maxTocPages = 5,
                maxChapterPages = 5
            ),
            verificationStatus = SiteProfileStatus.VERIFIED
        )

        val pages = mapOf(
            "https://biquge.test/book/42/" to """
                <html><body>
                  <div id="fmimg"><img src="/covers/42.jpg" /></div>
                  <div id="info">
                    <h1>凡人修仙传</h1>
                    <p class="author">作者：忘语</p>
                  </div>
                  <div id="intro">一个普通山村穷小子，偶然之下跨入江湖小门派。</div>
                  <div id="list">
                    <dd><a href="/book/42/1.html">第一章 山边小村</a></dd>
                    <dd><a href="/book/42/2.html">第二章 青牛镇</a></dd>
                  </div>
                  <a class="toc-next" href="/book/42/index_2.html">下一页</a>
                </body></html>
            """.trimIndent(),
            "https://biquge.test/book/42/index_2.html" to """
                <html><body>
                  <div id="list">
                    <dd><a href="/book/42/2.html">第二章 青牛镇</a></dd>
                    <dd><a href="/book/42/3.html">第三章 七玄门</a></dd>
                  </div>
                </body></html>
            """.trimIndent(),
            "https://biquge.test/book/42/1.html" to """
                <html><body>
                  <a class="back-toc" href="/book/42/">返回目录</a>
                  <h1 class="chap-title">第一章 山边小村</h1>
                  <div id="content">
                    <div class="ad-banner">广告请忽略</div>
                    &nbsp;&nbsp;&nbsp;&nbsp;韩立抬头看天。<br><br>
                    &nbsp;&nbsp;&nbsp;&nbsp;山村很安静。
                  </div>
                  <a class="chap-next" href="/book/42/1_2.html">下一页</a>
                </body></html>
            """.trimIndent(),
            "https://biquge.test/book/42/1_2.html" to """
                <html><body>
                  <div id="content">
                    &nbsp;&nbsp;&nbsp;&nbsp;第二页正文继续。
                  </div>
                </body></html>
            """.trimIndent()
        )

        val fetcher: suspend (String) -> String? = { url -> pages[url] }

        // Classify novel vs chapter URL
        assertEquals(PageKind.NOVEL_OR_TOC, engine.classifyPage("https://biquge.test/book/42/", null, profile))
        assertEquals(PageKind.CHAPTER, engine.classifyPage("https://biquge.test/book/42/1.html", null, profile))

        // Resolve chapter URL -> parent novel TOC URL
        val parentUrl = engine.resolveNovelUrlFromChapterHtml(
            chapterUrl = "https://biquge.test/book/42/1.html",
            html = pages.getValue("https://biquge.test/book/42/1.html"),
            profile = profile
        )
        assertEquals("https://biquge.test/book/42/", parentUrl)

        // Extract novel + deduplicated 2-page TOC
        val novel = engine.extractNovel(
            novelId = "sp-biquge.test_42",
            novelUrl = "https://biquge.test/book/42/",
            profile = profile,
            pageFetcher = fetcher
        )
        assertNotNull(novel)
        assertEquals("凡人修仙传", novel!!.title)
        assertEquals("忘语", novel.author)
        assertEquals("https://biquge.test/covers/42.jpg", novel.coverUrl)
        assertEquals(3, novel.chapters.size)
        assertEquals("第一章 山边小村", novel.chapters[0].title)
        assertEquals("第三章 七玄门", novel.chapters[2].title)

        // Extract multi-page chapter + verify ad removed & CN paragraphs preserved
        val chapter = engine.extractChapter(
            chapterUrl = "https://biquge.test/book/42/1.html",
            profile = profile,
            pageFetcher = fetcher
        )
        assertNotNull(chapter)
        assertEquals("第一章 山边小村", chapter!!.title)
        assertFalse(chapter.content.contains("广告请忽略"))
        assertTrue(chapter.content.contains("韩立抬头看天。"))
        assertTrue(chapter.content.contains("山村很安静。"))
        assertTrue(chapter.content.contains("第二页正文继续。"))
    }

    @Test
    fun domSnapshotSanitizer_stripsNoiseAndCollapsesLongChapterList() {
        val sb = StringBuilder("<html><head><script>alert(1)</script><style>body{color:red}</style></head><body>")
        sb.append("<!-- hidden comment --><svg><path d='M0 0'/></svg>")
        sb.append("<h1 class='title'>My Novel</h1><ul id='chapters'>")
        for (i in 1..200) {
            sb.append("<li><a href='/c/$i.html'>Chapter $i</a></li>")
        }
        sb.append("</ul></body></html>")

        val sanitized = DomSnapshotSanitizer.sanitize(sb.toString())
        assertFalse(sanitized.contains("alert(1)"))
        assertFalse(sanitized.contains("color:red"))
        assertFalse(sanitized.contains("<svg"))
        assertFalse(sanitized.contains("hidden comment"))
        assertTrue(sanitized.contains("Chapter 1"))
        assertTrue(sanitized.contains("Chapter 200"))
        assertTrue(sanitized.length <= 18_064)
    }

    @Test
    fun aiSiteAnalyzer_andBulkExtraction_usesZeroLlmCallsPerChapterAndSavesViaVersionStore() = runBlocking {
        val novelJson = """
            {
              "displayName": "Example Novel Site",
              "titleSelector": "h1.novel-title",
              "authorSelector": "span.novel-author",
              "descriptionSelector": "div.synopsis",
              "coverSelector": "img.cover",
              "novelUrlPattern": "/novel/\\d+/?$",
              "chapterLinkSelector": "ul.toc li a",
              "tocNextPageSelector": ""
            }
        """.trimIndent()

        val chapterJson = """
            {
              "titleSelector": "h2.chapter-heading",
              "contentSelector": "article.chapter-body",
              "removeSelectors": [".promo"],
              "tocLinkSelector": "a.toc-home",
              "chapterUrlPattern": "/novel/\\d+/ch-\\d+\\.html$",
              "chapterNextPageSelector": ""
            }
        """.trimIndent()

        val fakeLlm = FakeLlmGateway(ArrayDeque(listOf(novelJson, chapterJson)))
        val analyzer = AiSiteAnalyzer(fakeLlm)

        val novelUrl = "https://example.test/novel/100/"
        val novelHtml = buildString {
            append("<html><body>")
            append("<img class='cover' src='/img/100.png'/>")
            append("<h1 class='novel-title'>Starlight Chronicles</h1>")
            append("<span class='novel-author'>Author: Jane Doe</span>")
            append("<div class='synopsis'>An epic journey across the cosmos.</div>")
            append("<ul class='toc'>")
            for (i in 1..10) {
                append("<li><a href='/novel/100/ch-$i.html'>Chapter $i</a></li>")
            }
            append("</ul></body></html>")
        }

        val chapterPages = (1..10).associate { i ->
            "https://example.test/novel/100/ch-$i.html" to """
                <html><body>
                  <a class="toc-home" href="/novel/100/">Table of Contents</a>
                  <h2 class="chapter-heading">Chapter $i</h2>
                  <article class="chapter-body">
                    <div class="promo">Subscribe now!</div>
                    <p>This is the opening paragraph of chapter $i with plenty of narrative text to pass validation cleanly.</p>
                    <p>Second paragraph of chapter $i continues the story without needing any LLM call.</p>
                  </article>
                </body></html>
            """.trimIndent()
        }

        val fetcher: suspend (String) -> String? = { url ->
            if (url == novelUrl) novelHtml else chapterPages[url]
        }

        // Step 1: AI analyzes novel/TOC page (1 LLM call) + local validator verifies
        val r1 = analyzer.analyzeNovelAndTocPage("example.test", novelUrl, novelHtml)
        assertTrue("Expected Success, got $r1", r1 is AiSiteAnalyzer.AnalysisResult.Success)
        val draft1 = (r1 as AiSiteAnalyzer.AnalysisResult.Success).draft
        val novelValidation = validator.validateNovelPage(novelUrl, novelHtml, draft1)
        assertTrue("Expected novel validation to pass: ${novelValidation.issues}", novelValidation.valid)
        assertEquals(10, novelValidation.chapterCount)
        assertEquals(1, fakeLlm.callCount)

        // Step 2: AI analyzes 1 sample chapter page (1 LLM call) + local validator verifies
        val sampleChapterUrl = "https://example.test/novel/100/ch-1.html"
        val r2 = analyzer.analyzeChapterPage(
            domain = "example.test",
            url = sampleChapterUrl,
            rawHtml = chapterPages.getValue(sampleChapterUrl),
            existingProfile = draft1
        )
        assertTrue("Expected Success, got $r2", r2 is AiSiteAnalyzer.AnalysisResult.Success)
        val draft2 = (r2 as AiSiteAnalyzer.AnalysisResult.Success).draft
        val chapterValidation = validator.validateChapterPage(
            url = sampleChapterUrl,
            html = chapterPages.getValue(sampleChapterUrl),
            profile = draft2
        )
        assertTrue("Expected chapter validation to pass: ${chapterValidation.issues}", chapterValidation.valid)
        assertEquals(2, fakeLlm.callCount)

        // Step 3: Save & register verified SiteProfile
        val savedProfile = coordinator.saveAndRegisterProfile(
            draft2.copy(verificationStatus = SiteProfileStatus.VERIFIED)
        )

        // Step 4: Resolve chapter URL -> maps to parent novel URL and preserves targetChapterUrl
        val chapterResolution = coordinator.resolveUrl(
            rawUrl = "https://example.test/novel/100/ch-5.html",
            pageFetcher = fetcher
        )
        assertTrue(chapterResolution is IngestionCoordinator.Resolution.MatchedSiteProfile)
        val matched = chapterResolution as IngestionCoordinator.Resolution.MatchedSiteProfile
        assertEquals(novelUrl, matched.canonicalNovelUrl)
        assertEquals("https://example.test/novel/100/ch-5.html", matched.targetChapterUrl)
        assertEquals(novelUrl, SourceManager.constructNovelUrl(matched.novelId))

        // Insert novel + chapter metadata rows (with legacy content = null)
        val extractedNovel = coordinator.fetchNovel(matched, pageFetcher = fetcher)
        assertNotNull(extractedNovel)
        assertEquals(10, extractedNovel!!.chapters.size)

        db.novelDao().insertNovel(
            NovelEntity(
                id = matched.novelId,
                title = extractedNovel.title,
                author = extractedNovel.author,
                coverUrl = extractedNovel.coverUrl,
                description = extractedNovel.description,
                source = matched.source.name,
                status = extractedNovel.status,
                totalChapters = extractedNovel.chapters.size
            )
        )
        db.chapterDao().insertChapters(
            extractedNovel.chapters.map { ch ->
                ChapterEntity(
                    id = ch.id,
                    novelId = matched.novelId,
                    number = ch.number,
                    title = ch.title,
                    url = ch.url,
                    content = null,
                    isDownloaded = false
                )
            }
        )

        // Step 5: Bulk extract ALL 10 chapters deterministically -> MUST make 0 LLM calls
        val llmCallsBeforeBulk = fakeLlm.callCount
        for (ch in extractedNovel.chapters) {
            val content = coordinator.fetchAndStoreOriginalChapter(
                novelId = matched.novelId,
                chapterId = ch.id,
                chapterTitle = ch.title,
                chapterUrl = ch.url,
                profile = savedProfile,
                pageFetcher = fetcher
            )
            assertNotNull(content)
            assertFalse(content!!.contains("Subscribe now!"))
        }

        // Strict guarantee: 0 LLM calls during bulk extraction
        assertEquals(llmCallsBeforeBulk, fakeLlm.callCount)
        assertEquals(2, fakeLlm.callCount)

        // Verify chapters are stored in ChapterVersionStore as ORIGINAL and legacy chapters.content stays null
        for (ch in extractedNovel.chapters) {
            val legacyRow = db.chapterDao().getChapterById(ch.id)
            assertNotNull(legacyRow)
            assertNull("Legacy chapters.content must NOT be written directly", legacyRow!!.content)

            val resolved = versionStore.resolveActive(ch.id)
            assertNotNull(resolved)
            assertEquals(ChapterVersionKind.ORIGINAL, resolved!!.kind)
            assertTrue(resolved.content.contains("opening paragraph"))
        }
    }

    @Test
    fun ingestionCoordinator_handlesUnrecognizedAndInvalidUrls() = runBlocking {
        val invalid = coordinator.resolveUrl("not a url at all")
        assertTrue(invalid is IngestionCoordinator.Resolution.InvalidUrl)

        val unrecognized = coordinator.resolveUrl("https://unknown-blog.example.org/post/1")
        assertTrue(unrecognized is IngestionCoordinator.Resolution.Unrecognized)
        assertEquals(
            "unknown-blog.example.org",
            (unrecognized as IngestionCoordinator.Resolution.Unrecognized).domain
        )
    }

    @Test
    fun biqugeRegression_ignoresChapterLinkAsTocAndDiscoversFullTocAndOgCover() = runBlocking {
        val profile = SiteProfile(
            domain = "biquge.tw",
            displayName = "笔趣阁",
            novelInfoRules = NovelInfoRules(
                titleSelector = ".book .right h1 a",
                authorSelector = ".book .right h2 span:nth-child(1) a",
                descriptionSelector = ".book .intro",
                coverSelector = ".book .cover img"
            ),
            tocRules = TocRules(
                chapterLinkSelector = ".chapterlist a",
                // Broken AI rule that previously pointed at Chapter 1 instead of the TOC!
                tocLinkOnNovelPageSelector = ".chapterlist a"
            ),
            chapterContentRules = ChapterContentRules(
                contentSelector = "#chaptercontent",
                chapterUrlPattern = "/book/\\d+/\\d+\\.html"
            )
        )

        val infoHtml = """
            <html>
              <head>
                <title>言教授要撞坏了_言教授要撞坏了最新章节_笔趣阁</title>
                <meta property="og:title" content="言教授要撞坏了"/>
                <meta property="og:image" content="https://img.biquge.tw/204/204486/204486s.jpg"/>
              </head>
              <body>
                <div class="book-detail">
                  <div class="pic"><img src="https://img.biquge.tw/204/204486/204486s.jpg"/></div>
                  <div class="info">
                    <h1>言教授要撞坏了</h1>
                    <p>作者：野风wind</p>
                  </div>
                  <div class="intro">主角：阮谊言征。简介正文。</div>
                </div>
                <div class="chapterlist">
                  <a href="/book/204486/101.html">第1章 开始</a>
                  <a href="/book/204486/102.html">第2章 觉醒</a>
                </div>
                <div class="more"><a href="/book/204486/">章节目录</a></div>
                <div class="recommend-box">
                  <h3>推荐阅读</h3>
                  <div class="book">
                    <div class="cover"><img src="https://img.biquge.tw/999/wrong_cover.jpg"/></div>
                    <div class="right">
                      <h1><a href="/book/999999.html">超级小婿</a></h1>
                      <h2><span><a href="/author/other">错误作者</a></span></h2>
                    </div>
                    <div class="intro">错误简介</div>
                  </div>
                </div>
              </body>
            </html>
        """.trimIndent()

        val fullTocHtml = buildString {
            append("<html><body><div class='chapterlist'>")
            for (i in 1..50) {
                append("<a href='/book/204486/${100 + i}.html'>第${i}章 内容</a>")
            }
            append("</div></body></html>")
        }

        val chapter1Html = """
            <html><body>
              <div class="nav"><a href="/book/204486/">目录</a><a href="/book/204486/102.html">下一章</a></div>
              <h1>第1章 开始</h1>
              <div id="chaptercontent">这是第一章的正文内容，字数充足。</div>
            </body></html>
        """.trimIndent()

        assertEquals(PageKind.NOVEL_OR_TOC, engine.detectLikelyPageKind("https://www.biquge.tw/book/204486.html", infoHtml))
        assertEquals(PageKind.CHAPTER, engine.detectLikelyPageKind("https://www.biquge.tw/book/204486/101.html", chapter1Html))

        val novel = engine.extractNovel(
            novelId = "sp-biquge.tw_204486",
            novelUrl = "https://www.biquge.tw/book/204486.html",
            profile = profile,
            initialHtml = infoHtml,
            pageFetcher = { u ->
                when (u) {
                    "https://www.biquge.tw/book/204486/" -> fullTocHtml
                    "https://www.biquge.tw/book/204486/101.html" -> chapter1Html
                    else -> null
                }
            }
        )
        assertNotNull(novel)
        assertEquals("言教授要撞坏了", novel!!.title)
        assertEquals("野风wind", novel.author)
        assertEquals("https://img.biquge.tw/204/204486/204486s.jpg", novel.coverUrl)
        assertEquals("主角：阮谊言征。简介正文。", novel.description)
        assertEquals(50, novel.chapters.size)
        assertEquals("第1章 内容", novel.chapters.first().title)
    }
}
