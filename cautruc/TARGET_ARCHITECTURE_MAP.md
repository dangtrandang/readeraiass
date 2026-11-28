# BẢN ĐỒ KIẾN TRÚC ĐÍCH & ĐỐI CHIẾU CODEBASE NOVELFORGE v2.12.0

- **Tài liệu nền tảng:** Tổng hợp từ 4 báo cáo audit đã xác minh trên mã nguồn `AbhinavXT/NovelForge` v2.12.0 (`commit 3f567cd`):
  - `novelforge_audit_report.md`
  - `cautruc/DEEP_AUDIT_CHAPTER_STORAGE.md`
  - `cautruc/DEEP_AUDIT_TTS_PIPELINE.md`
  - `cautruc/DEEP_AUDIT_SOURCE_IMPORT.md`
- **Mục tiêu:** Đối chiếu toàn bộ codebase hiện tại với kiến trúc đích 6 tầng của **AI Novel Reader**, xác định ranh giới interface và thứ tự triển khai.
- **Phạm vi:** Chỉ phân tích và thiết kế kiến trúc. **Không sửa code, không chốt schema DB, không viết code interface, không di chuyển/xóa file.**
- **Quy ước phân loại:**
  - `KEEP`: Giữ lại, dùng trực tiếp (chỉ sửa nhẹ để kết nối interface mới nếu cần).
  - `REFACTOR`: Tái cấu trúc đáng kể về kiến trúc, hợp đồng hoặc luồng dữ liệu.
  - `REMOVE/HIDE`: Loại bỏ mã chết hoặc ẩn khỏi luồng chính.
  - `NEW`: Thành phần chưa có, cần xây dựng mới.
  - `UNKNOWN / NEED VERIFICATION`: Chưa đọc chi tiết từng dòng trong các đợt audit trước — cần kiểm tra trước khi chạm vào.

---

## 1. Kiến trúc đích 6 tầng & Nguyên tắc bất biến

### 1.1. Sơ đồ 6 tầng logic

```mermaid
flowchart TB
    L1["1. APPLICATION<br/>Library · Reader · Browser · Player · Settings · AI Chat"]
    L2["2. CONTENT INGESTION<br/>WebView · DOM Extraction · AI Site Analyzer · Site Profile · JsPlugin Adapter"]
    L3["3. AI CORE<br/>AI Orchestrator · Translation · Genre Analysis · Rewrite · Novel Memory · Q&A"]
    L4["4. SPEECH ENGINE<br/>Speech Script · Speaker · Emotion · Voice · TTS · Playback"]
    L5["5. DATA LAYER<br/>Room (Metadata/Index/Memory/Profiles/Progress) + Disk (Chapter Versions/Audio Cache)"]
    L6["6. INFRASTRUCTURE<br/>LLM API · TTS API · Model Router · VPS · Secret Vault · Backup · Sync"]

    L1 --> L2
    L1 --> L3
    L1 --> L4
    L1 --> L5

    L2 --> L3
    L2 --> L5
    L2 --> L6

    L3 --> L5
    L3 --> L6

    L4 --> L5
    L4 --> L6

    L5 --> L6
```

### 1.2. 8 nguyên tắc kiến trúc bắt buộc
1. **AI Site Analyzer chỉ chạy theo domain** (lần đầu gặp site hoặc khi `Site Profile` vỡ DOM), tuyệt đối **không gọi LLM cho từng chương** chỉ để trích xuất văn bản.
2. **DOM Extraction chạy thuần theo quy tắc đã lưu** (`Site Profile`) thông qua WebView / Jsoup / HTTP.
3. **`JsPlugin` hiện tại được giữ làm Adapter tương thích** trong tầng Content Ingestion ở giai đoạn chuyển đổi (tận dụng các nguồn sẵn có như `royalroad`, `wtrlab`, `wuxiaclick`).
4. **Room chỉ lưu dữ liệu có cấu trúc & gọn nhẹ:** metadata truyện/chương, index/FTS, tiến độ đọc, `Site Profile`, `Reading Profile`, `Novel Memory`, metadata audio, trạng thái hàng đợi.
5. **Disk lưu dữ liệu dung lượng lớn:** nội dung văn bản chương dài theo từng phiên bản (`Original`, `Translated`, `Rewritten`, `Speech Script`), audio cache và ảnh EPUB; Room chỉ giữ metadata và tham chiếu file/hash.
6. **AI Core và Speech Engine độc lập với nhà cung cấp (provider-agnostic):** tách hoàn toàn khỏi SDK/API cụ thể (Claude, OpenAI, Gemini, DeepSeek, VPS, Local LLM, Piper, Kokoro, Remote TTS).
7. **Content Storage đa phiên bản bất biến bản gốc:** tuyệt đối không ghi đè nội dung gốc (`Original`) khi dịch, biên tập hay tạo kịch bản TTS.
8. **Không dồn AI logic vào `NovelRepository` hoặc `ReaderViewModel`:** tách rõ App Shell (NovelForge) và AI Core qua các interface nghiệp vụ rõ ràng.

---

## 2. Ma trận đối chiếu Codebase NovelForge v2.12.0

### 2.0. Nền tảng ứng dụng, DI & Modules

| Đường dẫn file | Class / Thành phần | Trách nhiệm hiện tại (đã xác minh) | Phân loại | Hướng xử lý trong kiến trúc đích |
|---|---|---|---|---|
| `settings.gradle.kts`, `app/build.gradle.kts`, `source-api/build.gradle.kts` | `:app`, `:source-api` | 2 module Gradle; `isMinifyEnabled = false`; `abiFilters` thiếu `armeabi-v7a`; Sherpa-ONNX là `libs/*.aar` chưa gắn version; chưa có `networkSecurityConfig` cho HTTP LAN/VPS. | `REFACTOR` | Tách thêm ranh giới package/module logic cho `ai-core`, `speech-engine`, `ingestion`; bổ sung `networkSecurityConfig` (cho VPS/LAN tùy chọn); chuẩn hóa release build. |
| `app/.../NovelReaderApplication.kt` | `NovelReaderApplication` | Service Locator thủ công chứa >20 singleton `by lazy`, khởi tạo `WebViewSupport`, `PluginManager`, `DownloadManager`, wiring vòng bằng `var` trong `onCreate()`. | `REFACTOR` | Chuyển sang DI chuẩn (Hilt hoặc Koin) hoặc tách container theo 6 tầng; xóa dần việc ép kiểu `applicationContext as NovelReaderApplication` trong Workers/Managers. |
| `app/.../AppConfig.kt` | `AppConfig` | Hằng biên dịch `ONLINE_SOURCES_ENABLED = true`. | `KEEP` | Giữ làm feature flag nếu cần bản thuần offline/local. |
| `app/.../MainActivity.kt` | `MainActivity`, `handleDeepLink()` | Single-Activity Compose, xử lý phím âm lượng, `AppLock`, deep-link từ Notification, Widget và `ACTION_SEND` (`text/plain`). | `REFACTOR` | Giữ khung Single-Activity; nâng cấp `handleDeepLink()` để điều hướng URL chia sẻ sang luồng **Browser / Content Ingestion** mới (cân nhắc bổ sung `ACTION_VIEW`). |
| `app/.../data/NovelRepository.kt` | `NovelRepository` (~1.166 dòng) | God Repository ôm 11+ DAO, scraping, recap, migrate source, backup helper, đọc/ghi `chapters.content` trực tiếp. | `REFACTOR` | Tách nhỏ thành các Repository chuyên biệt (Library, ReadingProgress, Annotations) và chuyển toàn bộ đọc/ghi nội dung chương qua `ChapterVersionStore`. Không thêm bất kỳ AI logic nào vào đây. |

---

### 2.1. Tầng 1 — APPLICATION (UI, Library, Reader, Browser, Player, Settings, AI Chat)

| Đường dẫn file | Class / Thành phần | Trách nhiệm hiện tại (đã xác minh) | Phân loại | Hướng xử lý trong kiến trúc đích |
|---|---|---|---|---|
| `app/.../ui/Navigation.kt` | `Screen` (27 routes), `NavigationHost` | Điều hướng Compose string-based, BottomBar 5 tab, prop-drilling thủ công hàng loạt manager xuống từng màn hình. | `REFACTOR` | Giữ khung Compose Navigation; bỏ prop-drilling khi có DI; thêm route cho **Browser**, **AI Chat**, **Book AI Profile / Memory**, **Version Switcher**. |
| `app/.../ui/screens/ReaderScreen.kt`, `ReaderContent.kt`, `ReaderChrome.kt`, `ReaderFind.kt`, `ReaderTheming.kt`, `ui/components/Pagedreadercontent.kt`, `BionicReading.kt`, `DropCap.kt`, `Quicksettingssheet.kt` | Reader UI (Scroll & Paged) | Hiển thị đọc truyện hoàn chỉnh, cuộn/lật trang, E-Ink, Bionic, Drop Cap, tìm kiếm trong chương, highlight, auto-scroll theo TTS (scroll mode). | `KEEP` (có `REFACTOR` có mục tiêu) | Giữ toàn bộ trải nghiệm đọc; cập nhật `ReaderContent` đọc nội dung theo **phiên bản đang chọn** (`Original`/`Translated`/`Rewritten`), hiển thị selector chuyển phiên bản, kiểm tra khớp highlight theo version; sửa TTS cho `PagedReaderContent` nếu được chọn. |
| `app/.../ui/viewmodel/ReaderViewModel.kt` | `ReaderViewModel` (~1.285 dòng, 13 tham số) | Quản lý tải chương, gọi `TranslationManager` trực tiếp trong `readable()`, stitching 50 chương, lưu tiến độ, highlight, định nghĩa từ, recap. | `REFACTOR` | Cắt gọn: rút logic dịch/AI ra `AiPipelineOrchestrator`, rút logic chọn phiên bản ra `ChapterVersionStore`, giảm mạnh tham số constructor qua DI. |
| `app/.../ui/screens/LibraryScreen.kt`, `NovelDetailScreen.kt`, `NovelDetailContent.kt`, `NovelDetailHeader.kt`, `NovelDetailDialogs.kt`, `NovelDetailListItems.kt`, `HistoryScreen.kt`, `HighlightsScreen.kt`, `DownloadsScreen.kt`, `UpdatesScreen.kt`, `Readingstatsscreen.kt`, `Textsearchscreen.kt` | Màn hình thư viện & chi tiết truyện | Quản lý kệ sách, mục lục, tải offline, lịch sử, highlight, tìm kiếm toàn văn, thống kê đọc. | `KEEP` (`REFACTOR` nhẹ) | Giữ nguyên làm khung app; bổ sung nút cấu hình **Reading Profile / Genre Prompt / System Prompt / Novel Memory** và trạng thái phiên bản trên `NovelDetailScreen`. |
| `app/.../ui/screens/HomeScreen.kt`, `Browsescreen.kt`, `SearchScreen.kt` | Khám phá nguồn web cũ | Duyệt/tìm kiếm truyện qua danh sách `Source` (JS Plugins). | `REFACTOR` hoặc `REMOVE/HIDE` | Chuyển thành tab phụ (Adapter nguồn cũ) hoặc ẩn khi **Browser + AI Extraction** trở thành luồng nhập truyện chính. (`UNKNOWN / NEED VERIFICATION`: chi tiết layout nội bộ của `HomeScreen.kt`, `Browsescreen.kt`, `SearchScreen.kt` chưa đọc từng dòng.) |
| `app/.../ui/screens/Importfromurlscreen.kt`, `ui/viewmodel/Importfromurlviewmodel.kt` | Nhập truyện từ URL | Gọi `NovelUrlResolver` (7 domain cứng) → fallback `WebPageImporter` (bài báo 1 chương); có race condition `confirmAdd()`. | `REFACTOR` | Thay thế luồng cứng bằng giao tiếp với tầng **Content Ingestion** mới (WebView + `Site Profile` + `AI Site Analyzer`, hỗ trợ cả URL chương). |
| `app/.../ui/screens/Pluginsscreen.kt`, `ui/viewmodel/Pluginsviewmodel.kt`, `ui/components/Sourcepickersheet.kt` | Quản lý JS Plugin | Cài/cập nhật/sideload `.js` plugin từ `index.json`. | `KEEP` (chuyển sang mục Nâng cao / Adapter) | Giữ ở phần cài đặt nâng cao cho `JsPlugin Adapter` trong giai đoạn chuyển đổi. |
| `app/.../ui/screens/ReaderTtsPanel.kt`, `ui/components/CharacterVoicesSheet.kt`, `ui/screens/Pronunciationscreen.kt` | UI điều khiển TTS & phân vai | Bảng điều khiển TTS trong Reader, gán giọng theo nhân vật, quy tắc phát âm. | `REFACTOR` | Mở rộng để hiển thị engine Remote/VPS, trạng thái kịch bản biểu cảm (`Speech Script`), và nút chuyển giọng/cảm xúc. |
| `app/.../ui/components/TTSControls.kt` | `TTSControls` | Composable TTS cũ, **0 nơi gọi** trong toàn bộ codebase. | `REMOVE/HIDE` | Xóa mã chết ở GĐ1. |
| `app/.../ui/screens/Audiolibraryscreen.kt`, `Audioplayerscreen.kt`, `ui/viewmodel/Audioplayerviewmodel.kt` | Trình phát file audio đã xuất | Quét `Music/NovelForge/` và phát bằng `MediaPlayer` trần trong ViewModel (không FGS, không MediaSession, không AudioFocus). | `REFACTOR` | Nâng cấp thành **Player** thống nhất dùng chung hạ tầng playback nền / MediaSession của tầng Speech Engine. |
| `app/.../ui/screens/Codexscreen.kt`, `Codexgraphscreen.kt`, `ui/viewmodel/Codexviewmodel.kt`, `Codexgraphviewmodel.kt` | UI Character Codex & Graph | Hiển thị thực thể regex (chỉ đọc), biểu đồ đồng xuất hiện top 25, nút `AskAboutCharacter`. | `REFACTOR` | Nâng cấp thành giao diện **Novel Memory** (nhân vật, alias, quan hệ có ngữ nghĩa, sự kiện, bối cảnh, cho phép người dùng chỉnh sửa và xem nguồn chương). |
| `app/.../ui/components/TranslationSettingsSection.kt`, `TranslationSheet.kt`, `RecapSheet.kt`, `SettingsScreen.kt` | Cài đặt AI/Dịch & Recap | Cấu hình 1 provider AI toàn cục, bật/tắt dịch từng truyện, glossary, popup recap. | `REFACTOR` | Tách thành **AI Settings** (nhiều LLM/TTS provider, Model Router, VPS, theo dõi chi phí/token) và **Per-Book AI Profile Sheet**. |
| `app/.../ui/screens/AnnasArchiveScreen.kt`, `OpdsScreen.kt`, `VocabularyScreen.kt`, `GuideScreen.kt`, `Changelogscreen.kt`, `ui/components/Onboarding.kt`, `YearInReviewViews.kt`, `QuoteCard.kt`, `Statssharecard.kt`, `widget/*` | Màn hình phụ trợ & Widget | OPDS, Anna's Archive, từ vựng, StarDict, Year in Review, Glance Widget. | `KEEP` hoặc `REMOVE/HIDE` tùy ưu tiên | `UNKNOWN / NEED VERIFICATION`: chưa audit chi tiết từng màn hình phụ này; mặc định `KEEP` nếu không xung đột, hoặc ẩn các mục không phục vụ sản phẩm. |
| *(Chưa có)* | **In-App Browser Screen** | Trình duyệt WebView tích hợp để duyệt site truyện, đăng nhập cookie/CAPTCHA, bấm "Thêm truyện / Tải chương". | `NEW` | Xây mới ở GĐ3, kết nối trực tiếp tầng Content Ingestion. |
| *(Chưa có)* | **AI Chat / Q&A Screen & Sheet** | Hội thoại đa lượt về truyện dựa trên `Novel Memory` + ngữ cảnh có khóa chống spoiler. | `NEW` | Xây mới ở GĐ5, thay thế `AskAboutCharacter` 1 lượt hiện tại. |
| *(Chưa có)* | **Book AI Profile & Prompt Studio UI** | Quản lý `System Prompt`, `Genre Prompt`, `Reading Profile`, quản lý chi phí/token. | `NEW` | Xây mới ở GĐ4–GĐ5. |

---

### 2.2. Tầng 2 — CONTENT INGESTION (WebView, DOM Extraction, AI Site Analyzer, Site Profile, JsPlugin Adapter)

| Đường dẫn file | Class / Thành phần | Trách nhiệm hiện tại (đã xác minh) | Phân loại | Hướng xử lý trong kiến trúc đích |
|---|---|---|---|---|
| `app/.../data/source/providers/NovelFullProvider.kt`, `EfremnetProvider.kt` | Legacy Kotlin Providers | **100% bị comment (mã chết)**. | `REMOVE/HIDE` | Xóa sạch ở GĐ1. |
| `app/.../data/source/Novelurlresolver.kt` | `NovelUrlResolver` | 7 regex hardcode cho 7 domain tiếng Anh cũ; không khớp động domain plugin; hỏng với URL chương của đa số site. | `REMOVE/HIDE` (hoặc `REFACTOR` thành fallback) | Thay bằng **Site Profile Matcher** (khớp theo domain của `Site Profile` đã lưu + `JsPlugin Adapter`). |
| `source-api/.../Source.kt`, `Browsesource.kt`, `app/.../data/source/SourceManager.kt`, `data/source/plugin/PluginManager.kt`, `JsPlugin.kt`, `JsPluginSource.kt`, `CreditStripper.kt` | Hệ thống JS Plugin (Mozilla Rhino 1.7.15) | Chạy script `.js` sandboxed, tải từ `index.json`, sideload, `aesGcmDecrypt`, `rateLimitMs`. Có hạn chế GBK charset, thiếu `CookieJar`, search chỉ trang 1. | `REFACTOR` (đóng gói thành **JsPlugin Adapter**) | Giữ nguyên năng lực chạy `.js` như **1 adapter tương thích** đứng sau interface `ContentIngestionSource` trong giai đoạn chuyển đổi; không mở rộng làm trung tâm nhập truyện. |
| `app/.../data/source/net/Cloudflare.kt` | `WebViewSupport`, `CloudflareInterceptor` | Giải Cloudflare bằng WebView ẩn (timeout 30s), lưu cookie vào `android.webkit.CookieManager`; không xử lý Turnstile/CAPTCHA tương tác. | `REFACTOR` | Tái sử dụng & hợp nhất với cơ chế WebView của tầng Content Ingestion để chia sẻ cookie phiên và hỗ trợ bật WebView hiện khi gặp CAPTCHA. |
| `app/.../data/annas/ChallengeWebView.kt` | `ChallengeWebView` | Mẫu WebView ẩn trước → trả `Result.NeedsPerson` → bật WebView hiện cho người dùng vượt DDoS-Guard (đang `internal` trong `data/annas`). | `REFACTOR` (tái sử dụng mẫu thiết kế) | Nâng cấp thành thành phần dùng chung của tầng Content Ingestion cho mọi site có WAF/CAPTCHA/đăng nhập. |
| `app/.../data/web/Webpagefetcher.kt`, `Articleextractor.kt`, `Webpageimporter.kt` | Web Article Importer | Tải 1 URL (có đánh hơi `<meta charset>` qua Jsoup), trích xuất kiểu Readability, lưu thành sách local 1 chương. | `REFACTOR` | Tận dụng logic đánh hơi charset của `WebPageFetcher` và heuristic làm sạch DOM của `ArticleExtractor` cho bộ **DOM Extraction** fallback. |
| `app/.../util/ReaderText.kt` | `ReaderText.fromHtml()` | Chuyển HTML thành text; **có bug** bỏ rơi toàn bộ thân `<br>` nếu dính 1 thẻ `<p>` lẻ và không trim `\u00A0` (NBSP). | `REFACTOR` | Vá 2 bug này và chuẩn hóa làm bộ chuẩn hóa HTML → text dùng chung cho cả DOM Extraction và JsPlugin Adapter. |
| `app/.../data/epub/EpubImporter.kt`, `EpubParser.kt`, `Textdocumentparser.kt`, `Documentformat.kt`, `EpubToc.kt`, `EpubFormatting.kt` | Local Book Importer (EPUB/TXT/MD) | Nhập file local hoàn chỉnh; đọc toàn bộ file vào RAM; `TextDocumentParser.CHAPTER_LINE` chỉ có regex tiêu đề chương tiếng Anh. | `KEEP` (`REFACTOR` mục tiêu) | Giữ làm nhánh **Local File Ingestion**; bổ sung regex tách chương tiếng Trung (`第...章`) & tiếng Việt (`Chương ...`), và ghi nội dung qua `ChapterVersionStore` (disk). |
| `app/.../data/source/health/Sourcehealth.kt`, `worker/Sourcehealthworker.kt` | Kiểm tra sống/chết nguồn | Ping HTTP trang chủ (không phát hiện vỡ DOM). | `KEEP` (chỉ cho JsPlugin Adapter) | Giữ nếu còn bật JsPlugin Adapter; với `Site Profile` mới, phát hiện vỡ DOM sẽ diễn ra trực tiếp khi DOM Extraction trả rỗng/lỗi. |
| `app/.../data/opds/*`, `data/annas/*` | OPDS & Anna's Archive | Kênh tải EPUB độc lập. | `KEEP` hoặc `REMOVE/HIDE` | Độc lập với kiến trúc AI; có thể giữ nguyên làm nguồn nhập EPUB phụ. |
| *(Chưa có)* | **WebView Browser Engine** | Tải trang trong WebView thật (xử lý SPA, cookie, đăng nhập, GBK/UTF-8 tự nhiên, CAPTCHA). | `NEW` | Xây mới ở GĐ3. |
| *(Chưa có)* | **DOM Extraction Engine** | Trích xuất metadata truyện, mục lục (có phân trang), nội dung chương (kể cả chương nhiều trang) và link chương kế/mục lục thuần bằng quy tắc trong `Site Profile`. | `NEW` | Xây mới ở GĐ3; chạy hoàn toàn không tốn LLM. |
| *(Chưa có)* | **AI Site Analyzer** | Phân tích cấu trúc DOM rút gọn (sanitized DOM snapshot) của 1 trang truyện / 1 trang chương để sinh hoặc sửa `Site Profile` (chỉ gọi LLM theo domain hoặc khi profile hỏng). | `NEW` | Xây mới ở GĐ3, gọi AI Core qua interface `SiteAnalyzerPort`. |
| *(Chưa có)* | **Site Profile Manager** | Lưu trữ, kiểm chứng, version hóa và khớp `Site Profile` theo domain/URL pattern (hỗ trợ cả URL chương → lần về URL truyện). | `NEW` | Xây mới ở GĐ3. |

---

### 2.3. Tầng 3 — AI CORE (Orchestrator, Translation, Genre Analysis, Rewrite, Novel Memory, Q&A)

| Đường dẫn file | Class / Thành phần | Trách nhiệm hiện tại (đã xác minh) | Phân loại | Hướng xử lý trong kiến trúc đích |
|---|---|---|---|---|
| `app/.../data/translation/TranslationManager.kt` | `TranslationManager` | Điều phối dịch chương & dịch hàng loạt; **ghi đè trực tiếp `chapters.content`/`chapters.title`** và lưu bản gốc vào `chapter_originals`; dừng hàng loạt ngay ở lỗi đầu tiên. | `REFACTOR` | Tái thiết kế thành **Translation Engine** trong AI Core: đọc bản `Original` từ `ChapterVersionStore`, ghi kết quả vào phiên bản `Translated` (không ghi đè gốc), dùng `Model Router`, có retry/backoff. |
| `app/.../data/translation/TranslationText.kt` | `TranslationText`, `Glossary` | Chia batch 4.000 ký tự, lọc glossary liên quan, prompt dịch cứng (global), parser JSON + thuật toán đệ quy chia đôi batch khi cắt cụt. | `REFACTOR` | **Tái sử dụng** thuật toán batching + đệ quy chia đôi + lọc glossary; thay prompt cứng bằng hệ thống **Prompt Template** nhận `System Prompt` + `Genre Prompt` + `Reading Profile` + `Novel Memory`. |
| `app/.../data/translation/Translators.kt`, `AiCompletions.kt`, `TranslationSettings.kt` | `ClaudeCompletion`, `OpenAiCompatibleCompletion`, `OnDeviceTranslator`, `TranslationSettings` | Chứa lẫn cả logic gọi HTTP/SDK provider, cài đặt plaintext SharedPrefs, và logic dịch thuật. | `REFACTOR` (tách tầng) | Đẩy phần gọi API/SDK/Key xuống **Tầng 6 (Infrastructure — LLM API & Model Router)**; giữ `OnDeviceTranslator` (ML Kit) như 1 provider nhẹ của Infrastructure; xóa lưu key plaintext. |
| `app/.../data/ai/ReaderAssistant.kt` | `ReaderAssistant`, `AssistantContext` | 2 tác vụ AI 1 lượt không lưu cache (`storySoFar` 24k ký tự / 30 chương, `askAboutCharacter` dựa trên FTS), chống spoiler tốt. | `REFACTOR` | Giữ nguyên nguyên tắc **khóa chống spoiler theo tiến độ đọc**; nâng cấp thành **Q&A Engine** đa lượt đọc ngữ cảnh từ **Novel Memory** + tóm tắt chương thay vì chỉ cắt 24k ký tự thô. |
| `app/.../data/Recap.kt` | `Recap` | Tóm tắt ngoại tuyến bằng heuristic (3 chương gần nhất, đoạn đang dừng, top 6 Codex, 3 highlight) sau ≥ 7 ngày. | `KEEP` (làm fallback offline) | Giữ làm chế độ recap tức thời khi offline/không bật AI; khi có AI, hiển thị tóm tắt từ `Novel Memory` + `Chapter Summaries`. |
| `app/.../data/codex/NameExtractor.kt`, `CodexEngine.kt` | `NameExtractor`, `CodexEngine` | Quét thực thể theo chữ viết hoa & động từ tiếng Anh (regex); **vô dụng trên văn bản tiếng Trung gốc**; chỉ đọc; không có quan hệ ngữ nghĩa. | `REMOVE/HIDE` (thay bằng Novel Memory) | Có thể giữ làm chế độ quét offline đơn giản cho truyện tiếng Anh, nhưng **không dùng làm lõi Novel Memory**. |
| `app/.../data/TextReplacements.kt`, `TextReplacementManager.kt` | Quy tắc thay thế hiển thị | Tìm/thay thế regex lúc hiển thị & TTS có ánh xạ offset 2 chiều, không sửa văn bản lưu trữ. | `KEEP` | Giữ nguyên — rất hữu ích để người dùng sửa nhanh tên riêng/xưng hô không cần dịch lại. |
| *(Chưa có)* | **AI Orchestrator** | Điều phối pipeline nhiều bước theo cấu hình từng truyện (VD: `Original → Translated → Summary + Memory Update → Rewritten → Speech Script`), quản lý hàng đợi nền, hủy/tạm dừng, theo dõi token & chi phí. | `NEW` | Xây mới ở GĐ4. |
| *(Chưa có)* | **Genre Analysis Engine** | Phân tích thể loại (Tiên hiệp, Đô thị, Huyền huyễn, Ngôn tình...), giọng văn, hệ thống xưng hô để gợi ý/áp dụng `Genre Prompt` và `Reading Profile`. | `NEW` | Xây mới ở GĐ4. |
| *(Chưa có)* | **Rewrite / Editing Engine** | Biên tập lại chương theo thể loại, nâng chất lượng văn phong tiếng Việt và tối ưu câu chữ cho trải nghiệm nghe, lưu thành phiên bản `Rewritten` độc lập. | `NEW` | Xây mới ở GĐ4. |
| *(Chưa có)* | **Novel Memory Engine** | Trích xuất, hợp nhất alias, lưu trữ và truy xuất nhân vật, quan hệ có ngữ nghĩa, sự kiện, bối cảnh, trạng thái xuyên suốt truyện; gắn nguồn chương (`sourceChapter`) và tách biệt `FACT` vs `AI_INFERENCE`. | `NEW` | Xây mới ở GĐ5. |
| *(Chưa có)* | **Prompt & Cost Manager** | Quản lý bộ `System Prompt`, `Genre Prompt`, `Reading Profile` (mặc định + ghi đè theo từng cuốn truyện) và nhật ký tiêu thụ token/chi phí. | `NEW` | Xây mới ở GĐ4–GĐ5. |

---

### 2.4. Tầng 4 — SPEECH ENGINE (Speech Script, Speaker, Emotion, Voice, TTS, Playback)

| Đường dẫn file | Class / Thành phần | Trách nhiệm hiện tại (đã xác minh) | Phân loại | Hướng xử lý trong kiến trúc đích |
|---|---|---|---|---|
| `app/.../data/TTSManager.kt` | `TTSManager` | Quản lý hàng đợi phát, lookahead (ép kiểu cứng `SherpaOnnxEngine`), hardcode 2 engine, chuyển chương nền đọc cứng `chapters.content`, lưu tiến độ; có bug race ở `advanceToNextChapter()`, bug `stop()` không xóa `_nowPlaying`, bug `skipNext/Prev` xóa cache. | `REFACTOR` | Tái cấu trúc thành **Playback Coordinator** nhận `SpeechScript` (`List<SpeechSegment>`), kéo nội dung chương tiếp theo qua `ChapterContentResolver` (đúng phiên bản đang chọn), đăng ký engine động qua interface, sửa các bug race/cache/ducking. |
| `app/.../data/tts/TTSEngine.kt` | `TTSEngine`, `VoiceInfo` | Interface tối giản: `speak(text, id, speed, pitch, volume, ...)`; thiếu `voiceId`, `emotion`, `pauseAfterMs`, `prefetch`, `synthesizePcm`, `setLiveVolume`. | `REFACTOR` | Mở rộng hợp đồng (mức khái niệm) nhận `SpeechRequest` đầy đủ thuộc tính biểu cảm/giọng, hỗ trợ prefetch & tổng hợp PCM cho cả phát trực tiếp lẫn export. |
| `app/.../data/tts/SherpaOnnxEngine.kt`, `TTSModelManager.kt`, `com/k2fsa/sherpa/onnx/*` | On-device Neural TTS (Piper/Kokoro/Kitten/Matcha) | Chạy ONNX cục bộ, stream ra `AudioTrack`, 53 model tải về (có 1 model Piper tiếng Việt `vais1000`). | `KEEP` (`REFACTOR` adapter) | Giữ làm **Local Neural TTS Provider** (đặc biệt cho chế độ offline); bọc lại theo hợp đồng `TTSEngine` mới. |
| `app/.../data/tts/GoogleTTSEngine.kt` | Android System TTS | Bọc `android.speech.tts.TextToSpeech`; **đang hardcode `Locale.US` và lọc giọng `language == "en"`** (ẩn giọng tiếng Việt). | `REFACTOR` | Sửa lọc ngôn ngữ để mở lại giọng tiếng Việt hệ thống, giữ làm **System Fallback TTS Provider**. |
| `app/.../data/Ttsforegroundservice.kt`, `data/tts/Audiofocushelper.kt` | Phát nền, MediaSession, AudioFocus, WakeLock | Có ForegroundService `mediaPlayback`, MediaSession, điều khiển tai nghe/Bluetooth; có bug ducking (lưu đè volume + đọc lại câu từ đầu), bug WakeLock 2h và lệch trạng thái khi pause từ UI. | `REFACTOR` | Giữ khung nền tảng rất tốt này; vá các bug ducking/WakeLock/đồng bộ trạng thái, bỏ stop/start service mỗi lần chuyển chương, thêm trạng thái `BUFFERING` cho Remote TTS. |
| `app/.../data/tts/Dialogue.kt`, `VoiceCasting.kt`, `CastSupport.kt` | Tách thoại & Phân vai nhân vật | Tách ngoặc kép & đoán người nói bằng **51 động từ tiếng Anh**; ánh xạ giọng từ Codex + từ khóa giới tính tiếng Anh; 3 `CastKind` cố định. | `REFACTOR` | Tách thành: (1) **Voice Cast Manager** (mở rộng thêm `REMOTE_VOICE`, kết nối `Novel Memory`), và (2) bộ heuristic tách thoại tiếng Việt làm fallback khi chưa có **Speech Script** từ AI. |
| `app/.../data/Pronunciationmanager.kt`, `Pronunciationrules.kt`, `Pronunciationio.kt` | Quy tắc phát âm | Biên dịch regex 1 lượt (từ dài trước), loại bỏ ký tự thừa. | `KEEP` | Giữ nguyên và nối bổ sung vào `AudioExporter` (hiện đang bỏ sót). |
| `app/.../data/tts/AudioExporter.kt`, `ExportForegroundService.kt`, `M4BAudiobookBuilder.kt`, `Audiomerger.kt`, `ExportTuning.kt` | Xuất Audiobook (WAV/AAC/M4B) | Xuất audio nền có ForegroundService, dựng M4B có chapter marker; hardcode `useSherpa`/`useGoogle`, bỏ qua pronunciation/replacements, đặt tên file theo `chapter.title` dễ mất dấu khi đổi phiên bản. | `REFACTOR` | Chuyển sang gọi đa hình qua `TTSEngine` mới (hỗ trợ cả Remote TTS & `SpeechScript`), tách định danh file khỏi `chapter.title` khả biến. |
| *(Chưa có)* | **Speech Script Generator** | Chuyển văn bản chương (thường là bản `Rewritten` hoặc `Translated`) thành danh sách `SpeechSegment` có `speaker`, `emotion`, `voiceId`, `speed`, `pitch`, `pauseAfterMs`, giữ ánh xạ về `paragraphIndex` để highlight. | `NEW` | Xây mới ở GĐ6 (kết hợp AI Core + fallback rule tiếng Việt). |
| *(Chưa có)* | **Remote / VPS TTS Provider** | Kết nối API TTS ngoài hoặc Docker VPS (VieNeu, F5-TTS, CosyVoice, Edge-TTS, OpenAI-TTS...), có lookahead prefetch, decode stream và cache đĩa. | `NEW` | Xây mới ở GĐ6, kết nối Tầng 6 (Infrastructure). |

---

### 2.5. Tầng 5 — DATA LAYER (Room Metadata/Index/Memory/Profiles + Disk Chapter Versions/Audio Cache)

| Đường dẫn file | Class / Thành phần | Trách nhiệm hiện tại (đã xác minh) | Phân loại | Hướng xử lý trong kiến trúc đích |
|---|---|---|---|---|
| `app/.../data/database/AppDatabase.kt`, `Daos.kt`, `Entities.kt` | Room DB v31 (22 bảng, 17 DAO) | `exportSchema = false`, không Foreign Key, 24 migration thủ công; `chapters.content` chứa trực tiếp text chương; `chapter_originals` 1-1 với `translatedHash` 32-bit; rò rỉ 4 bảng mồ côi khi xóa truyện. | `REFACTOR` | Bật `exportSchema = true`; giữ Room cho metadata, tiến độ, index, profiles, memory; **di chuyển nội dung chương dài theo phiên bản ra Disk** (Room chỉ giữ metadata/đường dẫn/hash và chọn lọc dữ liệu cần cho FTS); gom toàn bộ ghi/xóa truyện vào 1 cổng thống nhất. |
| `app/.../data/database/Entities.kt` (`ChapterFtsEntity`), `DatabaseCompactor.kt` | FTS4 & Nén DB | `chapters_fts` external-content gắn chặt `chapters.content` (`simple` tokenizer); `DatabaseCompactor` bỏ qua `VACUUM` khi DB > 256 MB. | `REFACTOR` | Đánh giá lại chiến lược FTS khi text chuyển ra Disk (VD: FTS độc lập chỉ lập chỉ mục bản active hoặc tìm kiếm theo chỉ mục gọn); giảm kích thước Room xuống rất nhỏ nhờ đưa text chương ra Disk. |
| `app/.../data/database/Entities.kt` (`HighlightEntity`, `BookmarkEntity`, `ChapterFormattingEntity`), `data/epub/BookFormattingStore.kt` | Annotations & EPUB Formatting | `HighlightEntity` lưu `(paragraphIndex, startOffset, endOffset)` không có `versionId`; `ChapterFormattingEntity` khóa theo `chapterId`, bị tắt sạch khi dịch. | `REFACTOR` | Gắn ngữ cảnh phiên bản cho `HighlightEntity` (hoặc cơ chế đối chiếu `selectedText`); giữ `ChapterFormattingEntity` gắn với phiên bản `Original` (EPUB gốc). |
| `app/.../data/epub/LocalBookArchive.kt`, `data/LibraryStorage.kt`, `data/LibraryRemover.kt` | Lưu trữ, Archive sách local & Dọn dẹp | `LocalBookArchive.archive()` kiểm tra khớp từng ký tự với `chapters.content` → vỡ khi chương đã dịch; `LibraryRemover` bỏ sót 4 bảng. | `REFACTOR` | Cho `LocalBookArchive` luôn đối chiếu trên phiên bản `Original` (không đụng bản `Translated`/`Rewritten`); bổ sung dọn dẹp file Disk (chapter versions, audio cache) và các bảng AI mới khi xóa truyện. |
| `app/.../data/ChapterPrefetcher.kt` | Prefetch RAM (LRU 5 chương) | Cache text thô theo `chapterId`. | `REFACTOR` | Đổi khóa cache theo `(chapterId, versionId)` hoặc để `ChapterVersionStore` quản lý bộ đệm đọc. |
| `app/.../data/DownloadManager.kt`, `worker/ChapterDownloadWorker.kt` | Hàng đợi tải offline | Queue bền vững trong Room, ForegroundService, retry 3 lần, Wi-Fi only, delete-after-reading. | `KEEP` (`REFACTOR` điểm ghi) | Giữ nguyên hạ tầng hàng đợi rất tốt này; đổi điểm ghi từ `chapterDao.markChapterDownloaded()` sang `ChapterVersionStore` (lưu file `Original` trên Disk) và bảo vệ các phiên bản AI khi bật delete-after-reading. |
| `app/.../data/Readingstatstracker.kt`, `data/Vocabulary.kt`, `data/DictionaryRepository.kt`, `data/StarDict.kt`, `data/StarDictManager.kt`, `data/ThemePreferences.kt`, `data/ReaderFonts.kt`, `data/EinkMode.kt` | Thống kê, Từ điển, Giao diện | Lưu trữ cục bộ các tính năng đọc phụ trợ. | `KEEP` | `UNKNOWN / NEED VERIFICATION` chi tiết nội bộ của `StarDict`/`Vocabulary`, nhưng các thành phần này độc lập với AI nên giữ nguyên. |
| `app/.../util/EpubExporter.kt`, `AnnotationExporter.kt` | Xuất EPUB & Ghi chú | `EpubExporter` đọc `chapters.content`/`title`; `AnnotationExporter` đọc `Highlight`/`Bookmark`. | `REFACTOR` (nhẹ) | Cho `EpubExporter` chọn phiên bản muốn xuất (`Original`/`Translated`/`Rewritten`) từ `ChapterVersionStore`. |
| *(Chưa có)* | **Disk Chapter Version Store** | Lưu/đọc/nén file văn bản theo từng phiên bản (`Original`, `Translated`, `Rewritten`, `Speech Script`) trên Disk; Room chỉ giữ metadata, trạng thái, hash và tham chiếu đường dẫn. | `NEW` | Xây mới ở GĐ2 — trung tâm dữ liệu của toàn hệ thống. |
| *(Chưa có)* | **Novel Memory Store & Book Profile Store** | Lưu cấu trúc `Novel Memory`, `Chapter Summary`, `Reading Profile`, `System Prompt`, `Genre Prompt` theo từng cuốn truyện trong Room. | `NEW` | Xây mới ở GĐ4–GĐ5. |
| *(Chưa có)* | **Audio Cache Store (Disk + Room Metadata)** | Quản lý file audio tổng hợp từ Remote/Local TTS trên Disk kèm chính sách dung lượng/LRU; Room giữ metadata tham chiếu. | `NEW` | Xây mới ở GĐ6. |

---

### 2.6. Tầng 6 — INFRASTRUCTURE (LLM API, TTS API, Model Router, VPS, Secret Vault, Backup, Sync)

| Đường dẫn file | Class / Thành phần | Trách nhiệm hiện tại (đã xác minh) | Phân loại | Hướng xử lý trong kiến trúc đích |
|---|---|---|---|---|
| `source-api/.../SourceHttp.kt`, `data/sync/SyncHttp.kt`, `worker/Sourcehealthworker.kt`, `NovelReaderApplication.newImageLoader()`, `SyncViewModel.kt` | 5 cấu hình `OkHttpClient` phân mảnh | Mỗi nơi tạo 1 client; `RetryInterceptor` dùng `Thread.sleep()` và **không retry `POST`**, không có `429 Retry-After` hay SSE streaming. | `REFACTOR` | Giữ `SourceHttp` cho adapter nguồn web; xây **AI/VPS HTTP Client** tập trung hỗ trợ `POST` retry, `429` backoff, Bearer/JWT auth, SSE streaming và `networkSecurityConfig` cho VPS/LAN. |
| `app/.../data/sync/SecretStore.kt` | `KeystoreSecretStore` | Mã hóa AES-256-GCM bằng AndroidKeyStore — hiện **chỉ dùng cho mật khẩu WebDAV**, chưa dùng cho AI API key. | `KEEP` (mở rộng phạm vi) | Nâng thành **Secret Vault** dùng chung cho toàn bộ LLM API key, TTS API key, VPS token và mật khẩu WebDAV. |
| `app/.../data/BackupManager.kt`, `worker/AutoBackupWorker.kt` | Sao lưu & Khôi phục | Serialize toàn bộ thư viện + text chương vào 1 chuỗi JSON trong RAM (nguy cơ OOM); bỏ sót `highlights`, `categories`, `codex`, nhiều trường `ReaderSettings`. | `REFACTOR` | Chuyển sang **Streaming Backup Archive (ZIP)** gom metadata Room + file phiên bản chương trên Disk + profiles + Novel Memory (loại trừ secrets & audio cache tạm); bổ sung các bảng bị thiếu. |
| `app/.../data/sync/*` (`SyncEngine.kt`, `WebDavClient.kt`, `SyncMerger.kt`, `HybridClock.kt`, `RoomSyncStore.kt`, `SyncModel.kt`, `SyncSettings.kt`, `SyncFileCodec.kt`, `SyncGate.kt`, `worker/SyncWorker.kt`, `SyncScheduler.kt`) | Đồng bộ đa thiết bị WebDAV | Kiến trúc HLC + shadow table `sync_records` + gzip + ETag rất tốt; hiện chưa đồng bộ `glossary`, `chapter_originals`, hay dữ liệu AI; `backfillFingerprints` bị lệch nếu dịch in-place. | `REFACTOR` (mở rộng) | Giữ lõi `SyncEngine` + `HybridClock`; bổ sung `SyncKind` mới cho `BookProfile`, `NovelMemory`, `Glossary` (và tùy chọn đồng bộ phiên bản chương / VPS sync ở GĐ7); sửa `backfillFingerprints` đọc từ `Original`. |
| `app/.../worker/Updatecheckerworker.kt`, `AnnasDownloadWorker.kt`, `OpdsDownloadWorker.kt`, `util/Networkmonitor.kt` | Background Workers & Network Monitor | Kiểm tra chương mới, tải sách, giám sát kết nối mạng reactive (`StateFlow<Boolean>`). | `KEEP` (`REFACTOR` nhẹ) | Giữ `NetworkMonitor`; cập nhật `UpdateCheckerWorker` hỗ trợ cả nguồn dùng `Site Profile` mới bên cạnh `JsPlugin Adapter`. |
| *(Chưa có)* | **LLM Provider Adapters & Model Router** | Chuẩn hóa giao tiếp Cloud LLM (Claude, OpenAI, Gemini, DeepSeek, OpenRouter), **Docker VPS Backend**, và **Local On-Device LLM** (nếu bổ sung); định tuyến theo tác vụ (VD: model rẻ cho tóm tắt/phân tích DOM, model mạnh cho dịch/biên tập) + fallback. | `NEW` | Xây mới ở GĐ4 (hoặc khung tối thiểu từ GĐ3 cho AI Site Analyzer). |
| *(Chưa có)* | **TTS Provider Adapters** | Chuẩn hóa giao tiếp Remote TTS API / Docker VPS TTS (streaming audio, lấy danh sách giọng, tham số cảm xúc/ngữ điệu) và bọc Local TTS (Sherpa/Google). | `NEW` | Xây mới ở GĐ6. |

---

## 3. Bản đồ ranh giới Interface giữa 6 tầng (Mức khái niệm)

*(Chưa viết code interface và chưa chốt schema DB; chỉ xác định trách nhiệm và luồng trao đổi dữ liệu.)*

### 3.1. `ChapterVersionStore` (Ranh giới lõi dữ liệu)
- **Bên cung cấp:** Tầng 5 — Data Layer (Room metadata + Disk file storage).
- **Bên sử dụng:** Tầng 1 (Application/Reader), Tầng 2 (Content Ingestion), Tầng 3 (AI Core), Tầng 4 (Speech Engine), Tầng 6 (Backup/Sync).
- **Đầu vào / Đầu ra (khái niệm):**
  - Ghi: `(novelId, chapterId, versionKind, metadata, contentStream/text)` → trả về `VersionRef` (không bao giờ ghi đè `Original`).
  - Đọc: `(chapterId, preferredPolicy hoặc versionId)` → trả về `ChapterContent` (text + `versionId` + tiêu đề tương ứng + trạng thái).
  - Quản lý: danh sách phiên bản hiện có của chương, chuyển phiên bản đang xem, xóa theo truyện.
- **Vì sao cần tách:** Phá bỏ sự phụ thuộc trực tiếp vào `chapters.content` ở ~25 vị trí; đảm bảo lưu văn bản dài trên Disk trong khi Room chỉ giữ metadata/tham chiếu; bảo vệ `LocalBookArchive`, Highlight và FTS khỏi lệch dữ liệu.

### 3.2. `ContentIngestionService` & `IngestionAdapter`
- **Bên cung cấp:** Tầng 2 — Content Ingestion (WebView + DOM Extraction + Site Profile + JsPlugin Adapter + Local EPUB/TXT).
- **Bên sử dụng:** Tầng 1 — Application (Browser, Share Intent, Library, Update Worker).
- **Đầu vào / Đầu ra (khái niệm):**
  - Đầu vào: `url` (có thể là URL trang truyện **hoặc** URL chương), file URI local, hoặc lệnh từ Browser đang mở (kèm phiên cookie/DOM hiện tại).
  - Đầu ra: kết quả nhận diện (`NovelSummary`, danh sách chương chuẩn hóa, `canonicalNovelUrl`, `targetChapterUrl?`) và luồng nội dung thô từng chương để ghi vào `ChapterVersionStore` dưới dạng `Original`.
- **Vì sao cần tách:** Tách Application khỏi cách lấy dữ liệu (WebView + Site Profile vs JsPlugin vs EPUB/TXT); cho phép thay thế dần `JsPlugin` mà không sửa UI thư viện hay Download Queue.

### 3.3. `SiteAnalyzerPort`
- **Bên cung cấp:** Tầng 3 — AI Core.
- **Bên sử dụng:** Tầng 2 — Content Ingestion (chỉ khi gặp domain mới chưa có `Site Profile` hoặc khi DOM Extraction báo vỡ quy tắc).
- **Đầu vào / Đầu ra (khái niệm):**
  - Đầu vào: `domain`, `url`, mẫu DOM đã làm sạch/rút gọn (không gửi rác script/style), loại trang (mục lục / chương / tìm kiếm), mã lỗi extraction cũ (nếu sửa profile).
  - Đầu ra: đề xuất `SiteProfileDraft` (CSS selector, quy tắc phân trang, quy tắc nhận diện URL chương/truyện, gợi ý charset/WebView) để Content Ingestion kiểm chứng trực tiếp trên trang thật trước khi lưu.
- **Vì sao cần tách:** Thực thi nguyên tắc **không gọi LLM cho từng chương** — Content Ingestion chỉ nhờ AI Core đúng lúc phân tích cấu trúc domain, sau đó tự chạy DOM Extraction thuần túy.

### 3.4. `AiPipelineOrchestrator`
- **Bên cung cấp:** Tầng 3 — AI Core.
- **Bên sử dụng:** Tầng 1 — Application (Reader, Novel Detail, Background AI Queue) và Tầng 4 (Speech Engine khi cần tạo `Speech Script`).
- **Đầu vào / Đầu ra (khái niệm):**
  - Đầu vào: yêu cầu tác vụ (`Translate`, `AnalyzeGenre`, `Summarize`, `Rewrite`, `UpdateMemory`, `GenerateSpeechScript`) kèm `(novelId, chapterRange, bookProfileRef)` và trạng thái hủy/tiến độ.
  - Đầu ra: luồng tiến độ (`Queued / Running / Completed / Failed`), phiên bản mới được lưu vào `ChapterVersionStore` hoặc cập nhật vào `NovelMemoryStore`, cùng báo cáo token/chi phí.
- **Vì sao cần tách:** Giữ `ReaderViewModel` và `NovelRepository` sạch hoàn toàn khỏi chuỗi gọi LLM, batching, đệ quy chia đôi và quản lý chi phí.

### 3.5. `NovelMemoryPort` & `BookProfilePort`
- **Bên cung cấp:** Tầng 5 — Data Layer (lưu trữ) & Tầng 3 — AI Core (trích xuất/truy vấn ngữ cảnh).
- **Bên sử dụng:** Tầng 1 (UI chỉnh sửa Memory/Profile, AI Chat), Tầng 3 (Translation, Rewrite, Q&A), Tầng 4 (Voice Casting cần danh sách nhân vật/giới tính/tính cách).
- **Đầu vào / Đầu ra (khái niệm):**
  - `BookProfilePort`: đọc/ghi `System Prompt`, `Genre Prompt`, `Reading Profile` (giọng văn, quy tắc xưng hô, ưu tiên phiên bản đọc/nghe) theo `novelId`.
  - `NovelMemoryPort`: truy vấn ngữ cảnh có **trần chống spoiler (`upToChapterNumber`)** gồm nhân vật + alias, quan hệ có ngữ nghĩa, tóm tắt sự kiện, bối cảnh (phân biệt `FACT` vs `AI_INFERENCE`), và thao tác người dùng thêm/sửa/gộp thực thể.
- **Vì sao cần tách:** Ngăn việc AI Chat hay Voice Casting tự truy vấn trực tiếp bảng Room/FTS; đảm bảo nguyên tắc chống spoiler và tách biệt dữ liệu thực tế với suy luận AI ở đúng một nơi duy nhất.

### 3.6. `LlmGateway` / `ModelRouter`
- **Bên cung cấp:** Tầng 6 — Infrastructure.
- **Bên sử dụng:** Tầng 3 — AI Core (mọi engine: Site Analyzer, Translation, Genre, Rewrite, Memory, Q&A, Speech Script).
- **Đầu vào / Đầu ra (khái niệm):**
  - Đầu vào: `TaskType` (dịch / biên tập / tóm tắt / phân tích DOM / chat), tập message (system + user + context), ràng buộc cấu trúc đầu ra (JSON/text), tham số sampling, cờ streaming.
  - Đầu ra: kết quả văn bản/JSON hoặc luồng token (stream) + `UsageMetrics` (input/output tokens, chi phí ước tính, model thực tế đã chạy, lỗi chuẩn hóa).
- **Vì sao cần tách:** AI Core hoàn toàn không biết đằng sau là Claude, OpenAI, Gemini, DeepSeek, Docker VPS hay Local LLM; cho phép đổi model theo từng loại tác vụ và xử lý retry/429/auth tập trung.

### 3.7. `SpeechPlaybackController` & `SpeechScriptProvider`
- **Bên cung cấp:** Tầng 4 — Speech Engine.
- **Bên sử dụng:** Tầng 1 — Application (Reader TTS Panel, Player Screen, Notification/MediaSession).
- **Đầu vào / Đầu ra (khái niệm):**
  - Đầu vào: lệnh phát `(novelId, chapterId, versionId, startParagraph)`, điều khiển phát (play/pause/stop/next/prev/speed/sleep timer), cấu hình phân vai.
  - Đầu ra: `StateFlow` trạng thái phát (`Idle/Buffering/Playing/Paused/Error`), tọa độ hiện tại `(chapterId, versionId, paragraphIndex, sentenceIndex)` để Reader highlight, và tự động lấy chương kế tiếp theo đúng `versionId`/chính sách qua `ChapterVersionStore`.
- **Vì sao cần tách:** Thống nhất luồng đọc TTS trực tiếp trong Reader và phát audio trong Player Screen; loại bỏ việc `TTSManager` tự chọc vào `chapters.content` hay `ReaderScreen` phải tự quản lý vòng đời service.

### 3.8. `TtsProviderGateway`
- **Bên cung cấp:** Tầng 6 — Infrastructure (Remote/VPS TTS Adapter) và Tầng 4 (Local Sherpa-ONNX / Google TTS Adapter).
- **Bên sử dụng:** Tầng 4 — Speech Engine (`Playback Coordinator`, `AudioExporter`).
- **Đầu vào / Đầu ra (khái niệm):**
  - Đầu vào: `SpeechRequest(text, voiceId, emotion/style, speed, pitch, pauseAfterMs)` cho cả phát trực tiếp (`play/stream`), đệm trước (`prefetch`), và xuất file (`synthesizeAudio`).
  - Đầu ra: luồng audio PCM/buffer đã giải mã, danh sách giọng khả dụng kèm năng lực (`supportsEmotion`, `supportsPitch`, `requiresNetwork`).
- **Vì sao cần tách:** Xóa bỏ toàn bộ chỗ hardcode 2 engine (`GoogleTTSEngine`/`SherpaOnnxEngine`) trong `TTSManager` và `AudioExporter`; mở đường cắm VieNeu/F5-TTS/CosyVoice/Edge-TTS/VPS mà không sửa luồng playback.

### 3.9. `SecretVault` & `BackupSyncPort`
- **Bên cung cấp:** Tầng 6 — Infrastructure.
- **Bên sử dụng:** Tầng 6 (LLM/TTS/VPS/WebDAV clients) và Tầng 5 (Data Layer).
- **Đầu vào / Đầu ra (khái niệm):**
  - `SecretVault`: lưu/đọc/xóa bí mật (API key, VPS token, WebDAV password) bằng AndroidKeyStore, tách biệt hoàn toàn khỏi Backup/Sync.
  - `BackupSyncPort`: xuất/nhập gói dữ liệu theo dạng streaming (metadata Room + file Disk chọn lọc) và đồng bộ trạng thái đa thiết bị.
- **Vì sao cần tách:** Chấm dứt tình trạng lưu AI API key dạng plaintext trong `translation.xml` và loại bỏ rủi ro OOM của `BackupManager`.

---

## 4. Phân ranh giới Lưu trữ Lai: Room vs. Disk (Nguyên tắc 4 & 5)

| Nhóm dữ liệu | Nơi lưu | Lý do & lưu ý tích hợp |
|---|---|---|
| Metadata truyện, mục lục chương, tiến độ đọc, bookmark, highlight, thống kê, hàng đợi tải | **Room** | Truy vấn nhanh, lọc/sắp xếp, giao dịch nguyên tử, dung lượng nhỏ. |
| `Site Profile`, `Book AI Profile` (`System Prompt`, `Genre Prompt`, `Reading Profile`), `Glossary`, `Text Replacements`, `Pronunciation` | **Room** | Dữ liệu có cấu trúc, cần truy vấn theo `novelId` / `domain`. |
| `Novel Memory` (Nhân vật, Alias, Quan hệ, Sự kiện, Bối cảnh, Tóm tắt chương) | **Room** | Cần truy vấn lọc theo `sourceChapter <= progress` (chống spoiler) và cho phép người dùng chỉnh sửa từng mục. |
| Metadata phiên bản chương (ID phiên bản, loại, đường dẫn file, hash, model/prompt tạo ra, thời gian) & Metadata Audio Cache | **Room** | Giữ tính nhất quán, tra cứu tức thời mà không nạp nội dung nặng vào `CursorWindow`. |
| **Nội dung văn bản chương dài** (`Original`, `Translated`, `Rewritten`) & **Kịch bản `Speech Script`** | **Disk** (file riêng theo truyện/chương, có thể nén) | Tránh đẩy SQLite vượt trần `DatabaseCompactor` (256 MB) với truyện 2.000–5.000 chương × nhiều phiên bản; tránh lỗi `CursorWindow` 2 MB; dễ dọn dẹp độc lập theo phiên bản. |
| **Audio Cache** (đoạn audio từ Remote/Local TTS) & **Ảnh EPUB / Bìa truyện** | **Disk** (`cacheDir` / `filesDir` có giới hạn dung lượng LRU) | Không bao giờ đưa binary audio vào SQLite; loại trừ khỏi Backup/Sync. |
| **Chỉ mục tìm kiếm toàn văn (FTS)** | **Room** (chỉ mục FTS trên phiên bản được chọn lập chỉ mục) | **Điểm cần chốt khi thiết kế GĐ2:** khi text rời khỏi cột `chapters.content`, `chapters_fts` (hiện là `contentEntity = ChapterEntity`) sẽ phải chuyển sang bảng FTS quản lý nội dung độc lập hoặc đồng bộ theo bản active. |

---

## 5. Thứ tự triển khai đề xuất (Roadmap 7 giai đoạn)

| Giai đoạn | Mục tiêu chính | Dependency đầu vào | Rủi ro nếu làm sai thứ tự |
|---|---|---|---|
| **GĐ 1: Làm sạch & Ổn định nền tảng** | Thiết lập DI chuẩn; xóa mã chết (`NovelFullProvider`, `EfremnetProvider`, `TTSControls`); vá bug nền (`GoogleTTSEngine` bỏ lọc `en`, `AudioFocusHelper` ducking, `TTSForegroundService` WakeLock, `ReaderText.fromHtml()` NBSP/`<br>+<p>`, rò rỉ 4 bảng khi xóa truyện); thống nhất `SecretVault` (chuyển AI key khỏi plaintext); bật `exportSchema = true` và `networkSecurityConfig`. | Không (bắt đầu từ v2.12.0). | Nếu bỏ qua DI và dọn nợ kỹ thuật trước, các GĐ sau sẽ tiếp tục nhồi code vào `NovelReaderApplication`, `NovelRepository` và `ReaderViewModel` khiến codebase phình không kiểm soát. |
| **GĐ 2: Content Storage đa phiên bản (Room + Disk)** | Xây `ChapterVersionStore` (metadata ở Room, text dài ở Disk); tách bản `Original` bất biến; cập nhật Reader, DownloadManager, LocalBookArchive, Highlight, Formatting, FTS4, EpubExporter đọc qua `ChapterVersionStore`. | **GĐ 1** (DI + `exportSchema`). | **Rủi ro lớn nhất dự án:** nếu làm AI dịch/biên tập/Speech Script trước GĐ2, mọi tính năng sẽ bám vào `chapters.content` + `chapter_originals` cũ và phải đập đi viết lại toàn bộ về sau. |
| **GĐ 3: Browser + Content Ingestion + AI Site Analyzer** | Xây In-App Browser (WebView + cookie + nâng cấp mẫu `ChallengeWebView`), `Site Profile` + `DOM Extraction Engine`, `AI Site Analyzer` (qua `LlmGateway` tối thiểu), hỗ trợ nhập URL chương → truyện, và bọc `JsPlugin` thành `JsPlugin Adapter`. Bổ sung tách chương Trung/Việt cho `TextDocumentParser`. | **GĐ 2** (nơi lưu bản `Original` trên Disk) + khung `LlmGateway` tối thiểu từ Tầng 6. | Nếu làm trước GĐ2, dữ liệu cào về vẫn ghi vào bảng cũ. Nếu không tách rõ `AI Site Analyzer` (theo domain) với `DOM Extraction` (theo rule), chi phí LLM và tốc độ tải chương sẽ không dùng được thực tế. |
| **GĐ 4: AI Core (Orchestrator, Model Router, Translation, Genre, Rewrite)** | Hoàn thiện `LlmGateway` / `Model Router` (nhiều API + VPS + retry `429` + theo dõi chi phí); xây `Book AI Profile` (`System Prompt`, `Genre Prompt`, `Reading Profile`); tái cấu trúc `Translation Engine` (ghi bản `Translated`, không đè `Original`); xây `Genre Analysis` & `Rewrite Engine` (ghi bản `Rewritten`). | **GĐ 2** (đa phiên bản) + **GĐ 1** (`SecretVault`, HTTP client hỗ trợ `POST` retry). | Nếu không có `Model Router` và theo dõi chi phí ngay từ GĐ4, việc chạy dịch + biên tập hàng loạt dễ vỡ hạn mức API và khó chuyển sang Docker VPS sau này. |
| **GĐ 5: Novel Memory & AI Chat (Q&A)** | Xây `Novel Memory Engine` (nhân vật, alias, quan hệ có ngữ nghĩa, sự kiện, bối cảnh, tóm tắt chương có `sourceChapter` và tách `FACT`/`AI_INFERENCE`), UI chỉnh sửa Memory, nối Memory vào pipeline Translation/Rewrite, và xây AI Chat đa lượt chống spoiler. | **GĐ 4** (Orchestrator, Model Router, bản dịch/tóm tắt chương ổn định). | Nếu làm Novel Memory trước khi chuẩn hóa pipeline dịch & tóm tắt chương (GĐ4), Memory sẽ phải trích xuất từ văn bản chưa chuẩn hóa (nhất là tiếng Trung gốc) và thiếu ngữ cảnh thống nhất. |
| **GĐ 6: Speech Script & TTS nâng cao (Remote/VPS + Biểu cảm)** | Mở rộng `TTSEngine` (`SpeechRequest`, `prefetch`, `synthesizePcm`, `setLiveVolume`); xây `Speech Script Generator` (speaker, emotion, voice, pause); nối `Voice Casting` với `Novel Memory`; thêm `Remote/VPS TTS Provider` + `Audio Cache Store` (Disk); thống nhất `AudioPlayer` và `AudioExporter`. | **GĐ 2** (phiên bản `Rewritten`/`Speech Script`) + **GĐ 5** (danh sách nhân vật/giới tính từ `Novel Memory`) + **GĐ 1** (vá bug `TTSForegroundService`/`AudioFocusHelper`). | Nếu làm TTS nâng cao trước GĐ2 và GĐ5, TTS sẽ không có bản biên tập tối ưu cho nghe để đọc và không có danh sách nhân vật chuẩn để phân vai. |
| **GĐ 7: Hoàn thiện Backup, Sync, Offline & Tối ưu** | Chuyển `BackupManager` sang Streaming ZIP (Room + Disk versions + Memory + Profiles, sửa lỗi thiếu `highlights`/`categories`); mở rộng `SyncEngine` (WebDAV / VPS sync) cho `BookProfile`, `NovelMemory`, `Glossary`; tối ưu bộ nhớ, pin và release build (`R8/ProGuard`). | **GĐ 2–GĐ 6** (dữ liệu và file trên Disk đã ổn định). | Làm Backup/Sync sớm khi cấu trúc dữ liệu các tầng AI/Memory/Disk còn đang biến động sẽ phải sửa đi sửa lại định dạng gói backup và `SyncKind` nhiều lần. |

---

## 6. Mục `UNKNOWN / NEED VERIFICATION` (Cần kiểm tra nếu chạm tới)

Các thành phần sau chưa được đọc chi tiết từng dòng trong các đợt audit trước; nếu quyết định sửa hoặc tích hợp sâu thì cần đọc mã nguồn trước:
1. `app/.../ui/screens/HomeScreen.kt`, `Browsescreen.kt`, `SearchScreen.kt` (luồng UI khám phá nguồn cũ nếu muốn chuyển đổi hoặc ẩn).
2. `app/.../data/StarDict.kt`, `StarDictManager.kt`, `DictionaryRepository.kt`, `Vocabulary.kt`, `ui/screens/VocabularyScreen.kt` (hệ thống từ điển offline & từ vựng).
3. `app/.../data/YearInReview.kt`, `Onboarding.kt`, `ui/components/QuoteCard.kt`, `Statssharecard.kt`, `widget/*` (các tính năng trải nghiệm phụ trợ và Glance Widget).
4. Hành vi live của các site mục tiêu như `biquge.tw` (charset HTTP header thực tế, loại WAF/Cloudflare, cấu trúc DOM phân trang).
5. Yêu cầu kỹ thuật cụ thể của các backend TTS trên Docker VPS dự kiến (giao thức REST/WebSocket, định dạng PCM/WAV/MP3/Opus, định dạng tham số cảm xúc/ngữ điệu).
