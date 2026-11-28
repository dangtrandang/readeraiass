# BÁO CÁO AUDIT TOÀN DIỆN NOVELFORGE v2.12.0

- **Repository đã audit:** `https://github.com/dangtrandang/readeraiass` (fork của `AbhinavXT/NovelForge`, commit `3f567cd`, release `2.12.0`).
- **Phạm vi:** Truy vết trực tiếp mã nguồn từ UI → ViewModel → Repository / Manager → Service / Worker → Room DB / File System. **Không chỉnh sửa bất kỳ file nào trong repo.**

---

## 1. Tổng hợp nhanh theo 7 mục tiêu Audit

### 1.1. Những gì đã có & đang hoạt động thực tế
- **Ứng dụng đọc sách Android native hoàn chỉnh** (Kotlin + Jetpack Compose + Material 3, Single-Activity, 27 màn hình, E-Ink mode, Bionic Reading, Drop Cap, per-book visual preset, bookmarks, highlights, vocabulary, StarDict offline, reading stats, Year in Review, Glance widget, App Lock sinh trắc học).
- **Nhập file local (`EPUB`, `TXT`, `Markdown`)**: parser hoàn chỉnh, tách chương tự động, tách ảnh/formatting/TOC, hỗ trợ archive/restore tiết kiệm dung lượng Room (từ chối PDF có thông báo rõ).
- **Hệ thống Source Plugin bằng JavaScript (Mozilla Rhino 1.7.15)**: tải/cập nhật/sideload `.js` từ `index.json` (tương thích cấu trúc LNReader), sandbox không cho gọi Java trực tiếp, có `CloudflareInterceptor` (WebView ẩn), `SourceHealthWorker`, OPDS client, Web Article Importer, Anna's Archive client.
- **Dịch thuật AI & On-Device (hoạt động thật)**:
  - AI: Anthropic Claude SDK (`claude-opus-5-5` + fallback header), và 5 provider OpenAI-compatible (`OpenAI`, `Gemini`, `DeepSeek`, `OpenRouter`, `Custom URL`).
  - On-Device: Google ML Kit Translate + Language ID.
  - Có batching 4.000 ký tự, đệ quy chia đôi batch khi vượt `max_tokens` hoặc lỗi JSON, per-book `glossary_terms` tự sinh từ `new_terms`, lưu bản gốc vào `chapter_originals` để khôi phục.
- **ReaderAssistant & Recap (hoạt động thật, phạm vi hẹp)**:
  - `Recap`: tóm tắt ngoại tuyến bằng heuristic (3 chương gần nhất, đoạn đang dừng, top 6 nhân vật, 3 highlight) khi quay lại sau ≥ 7 ngày.
  - `ReaderAssistant`: 2 tác vụ AI không lưu trạng thái (`storySoFar` trong ngân sách 24.000 ký tự / tối đa 30 chương; `askAboutCharacter` dựa trên đoạn khớp FTS trong 24.000 ký tự).
- **Character Codex & Relationship Graph (hoạt động thật nhưng thuần heuristic/regex)**:
  - Quét tăng dần theo chương bằng quy tắc viết hoa + 51 động từ hội thoại tiếng Anh (`NameExtractor`), chống spoiler theo `firstChapterNumber`, tra cứu đoạn xuất hiện qua SQLite FTS4, vẽ biểu đồ đồng xuất hiện (co-occurrence) top 25 thực thể.
- **TTS & Audio Engine (rất trưởng thành ở mức nền tảng)**:
  - 2 engine: `GoogleTTSEngine` (Android TTS) và `SherpaOnnxEngine` (Piper VITS, Kokoro, Kitten, Matcha — 53 model tải về, có sẵn **1 model tiếng Việt** `vits-piper-vi_VN-vais1000-medium`).
  - Có lookahead 3 câu (chỉ Sherpa), ForegroundService + MediaSession + điều khiển tai nghe/Bluetooth + WakeLock + Sleep Timer + tự chuyển chương nền.
  - Có **Voice Casting đa nhân vật** (3 chế độ: Sherpa multi-speaker, nhiều model Piper cùng ngôn ngữ, nhiều giọng Google TTS) và **xuất audiobook WAV / AAC (.m4a) / M4B có chapter marker**.
- **Storage, Download, Backup, WebDAV Sync**:
  - Hàng đợi tải offline bền vững trong Room (`ChapterDownloadWorker`), prefetch 2 chương kế tiếp trong RAM, nén DB (`DatabaseCompactor`), tự động sao lưu JSON qua SAF (`AutoBackupWorker`), đồng bộ đa thiết bị qua WebDAV dùng Hybrid Logical Clock + shadow table (`SyncEngine`) và mã hóa mật khẩu bằng Android Keystore (`KeystoreSecretStore`).

### 1.2. Những gì còn dang dở, thử nghiệm, bị ẩn hoặc là mã chết
- **Built-in Kotlin source providers**: [NovelFullProvider.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/source/providers/NovelFullProvider.kt) và [EfremnetProvider.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/source/providers/EfremnetProvider.kt) bị comment 100% (mã chết sau khi chuyển sang JS plugin).
- **Composable thừa**: [TTSControls.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/ui/components/TTSControls.kt) không còn nơi nào gọi (đã bị thay bằng [ReaderTtsPanel.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/ui/screens/ReaderTtsPanel.kt)).
- **Trình phát file audio đã xuất ([Audioplayerviewmodel.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/ui/viewmodel/Audioplayerviewmodel.kt))**: chỉ dùng `MediaPlayer` trực tiếp trong ViewModel — **không có ForegroundService, MediaSession, AudioFocus hay WakeLock** (thoát màn hình là dừng).
- **Sao lưu JSON ([BackupManager.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/BackupManager.kt))**: bỏ sót `highlights` (dù DAO đã viết sẵn hàm), bỏ sót `categories`, `codex`, `book_toc`, `chapter_formatting`, và chỉ lưu 4 trường cũ của `ReaderSettings`.
- **Ducking AudioFocus ([Audiofocushelper.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/tts/Audiofocushelper.kt))**: khi bị duck (thông báo đến), gọi `ttsManager.setVolume(0.2f)` rồi `setVolume(1.0f)` → ghi đè âm lượng của user vào SharedPreferences và **phát lại câu hiện tại từ đầu**.
- **Google TTS cho tiếng Việt**: [GoogleTTSEngine.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/tts/GoogleTTSEngine.kt) hardcode `Locale.US` và lọc danh sách giọng `locale.language == "en"`, khiến giọng tiếng Việt của Android/Google TTS bị ẩn hoàn toàn.
- **Release build**: `isMinifyEnabled = false`; Sherpa-ONNX nằm dưới dạng `libs/*.aar` không có version/checksum; `abiFilters` bỏ `armeabi-v7a` dù `minSdk = 24`.

### 1.3. Những gì CHƯA CÓ so với định hướng sản phẩm của bạn
1. **Per-book AI Profile**: Chưa có `System Prompt`, `Genre Prompt`, `Reading Profile` (giọng văn/ngôi kể/quy tắc xưng hô) riêng theo từng cuốn truyện.
2. **AI tóm tắt từng chương có lưu trữ & phân tầng**: Chưa có bảng `chapter_summaries`, chưa có pipeline tóm tắt nền sau khi đọc/dịch.
3. **AI biên tập / viết lại chương theo thể loại** (nâng văn phong, tối ưu cho nghe TTS): Hoàn toàn chưa có; hiện chỉ có dịch thô 1:1 theo đoạn.
4. **Đa phiên bản nội dung chương (Multi-version Chapter)**: Chưa lưu song song được `bản gốc` + `bản dịch` + `bản biên tập` + `kịch bản TTS`. Hiện chỉ có 1 cột `chapters.content` + 1 bảng `chapter_originals`.
5. **Novel Memory thực thụ**: Codex hiện tại **không có AI extraction**, không lưu quan hệ ngữ nghĩa (sư đồ, thù địch, gia tộc), không lưu sự kiện/timeline/bối cảnh, không cho người dùng sửa/gộp alias, và **vô dụng trên văn bản tiếng Trung gốc** (vì dựa vào chữ viết hoa Latin).
6. **TTS tiếng Việt có ngữ điệu, cảm xúc, phân vai thông minh**:
   - Không có trường `emotion` / `style` / `instruct` / `pauseAfterMs` trên từng câu/đoạn.
   - Bộ tách hội thoại & nhận diện người nói (`Dialogue.kt`) dùng 100% động từ tiếng Anh (`said`, `asked`...).
   - Không có remote TTS engine (HTTP/WebSocket/SSE tới Docker VPS chạy VieNeu/F5-TTS/CosyVoice/Edge-TTS/OpenAI-TTS).
   - Chỉ có 1 model Piper tiếng Việt duy nhất (không đủ 2 giọng để dùng chế độ phân vai Piper).
7. **Hỗ trợ nguồn web Trung Quốc / Việt Nam tối ưu**: Thiếu xử lý charset GBK/GB18030 khi thiếu HTTP header, thiếu WebView hiển thị trực tiếp cho CAPTCHA tương tác, thiếu quản lý Cookie/Login VIP, thiếu `usesCleartextTraffic` / `networkSecurityConfig` cho VPS/LAN HTTP nội bộ.
8. **AI Local trên điện thoại (on-device LLM)**: Chưa có `llama.cpp` / `MediaPipe LLM` / `MLC LLM`; on-device hiện chỉ là Google ML Kit Translate.

---

## 2. Chi tiết Audit theo 7 khu vực (A – G)

### A. Android Architecture

| Hạng mục | Chi tiết thực tế trong code | Trạng thái |
|---|---|---|
| **Modules** | 2 module Gradle ([settings.gradle.kts](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/settings.gradle.kts)): `:app` (`minSdk=24`, `compileSdk=36`, `targetSdk=36`) và `:source-api` (interface `Source`, `BrowseSource`, `SourceHttp`, model `Novel`). | Hoạt động |
| **UI & Navigation** | Single-Activity ([MainActivity.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/MainActivity.kt)) + Jetpack Compose + Material 3 + `NavHost` string-based với 27 routes trong [Navigation.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/ui/Navigation.kt). Feature flag biên dịch `AppConfig.ONLINE_SOURCES_ENABLED`. | Hoạt động |
| **Dependency Injection** | **Không dùng Hilt/Koin/Dagger.** Dùng Service Locator thủ công trong [NovelReaderApplication.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/NovelReaderApplication.kt) (>20 singleton `by lazy`) + prop-drilling xuống `NavigationHost` → Screen → `ViewModelProvider.Factory`. Một số liên kết vòng được gán `var` sau khởi tạo trong `onCreate()`. | Hoạt động (nợ kỹ thuật lớn) |
| **Repository / ViewModel / UseCase** | **Không có tầng UseCase.** [NovelRepository.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/NovelRepository.kt) dài ~1.166 dòng (God Repository ôm 11+ DAO + network). [ReaderViewModel.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/ui/viewmodel/ReaderViewModel.kt) dài ~1.285 dòng, nhận **13 tham số constructor**. | Hoạt động (khó mở rộng) |
| **State & Async** | `MutableStateFlow`/`StateFlow` + sealed `ReaderUiState` (`Loading`, `Success`, `Error`, `Restoring`, `Translating`, `NeedsBookFile`); one-shot event qua `Channel.BUFFERED` và `MutableSharedFlow`. Coroutines với `appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)`, `viewModelScope`, `WorkManager` (`CoroutineWorker`). | Hoạt động tốt |
| **Dependency chính** | Xem [libs.versions.toml](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/gradle/libs.versions.toml): Kotlin `2.0.21`, AGP `8.12.3`, Compose BOM `2024.09.00` (pin UI `1.9.2`), Room `2.6.1` (KSP), WorkManager `2.9.0`, OkHttp `4.12.0`, Jsoup `1.17.2`, Coil `2.5.0`, Gson `2.13.2`, Anthropic Java SDK `3.2.0`, ML Kit Translate `17.0.3`, Rhino `1.7.15`, Sherpa-ONNX local `.aar` + `.so`. | Hoạt động |

---

### B. Database và Data Model

- **Cấu trúc Room** ([AppDatabase.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/database/AppDatabase.kt), [Entities.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/database/Entities.kt), [Daos.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/database/Daos.kt)):
  - **Version 31**, `exportSchema = false`, **22 entities**, **17 DAOs**.
  - **Migration**: 24 migration viết tay liên tục (`MIGRATION_7_8` → `MIGRATION_30_31`), **cố tình bỏ `fallbackToDestructiveMigration()`** để tránh mất dữ liệu người dùng.
  - **Quan hệ**: **Không có bất kỳ `@ForeignKey` nào** — toàn bộ liên kết đều là logic (`novelId`, `chapterId`). Xóa dữ liệu được làm thủ công trong `NovelRepository.removeRowsFromLibrary()`, và hiện **bị rò rỉ dữ liệu mồ côi** ở 4 bảng: `codex_names`, `codex_scan_info`, `text_replacements`, `download_queue` không bị xóa khi xóa truyện.
- **Mô hình thực thể chính**:
  - `NovelEntity` (`novels`): metadata + `sourceUri`, `contentHash` (SHA-256), `textFingerprint`, `archivedAt`, `readingStatus`, `readerSettingsJson` (`BookLook` JSON), `language`, `translate`.
  - `ChapterEntity` (`chapters`): `id`, `novelId`, `number`, `title`, `url`, `isDownloaded`, `content: String?`, `downloadedAt`. Truy vấn danh sách dùng projection `ChapterListItem` (bỏ `content`) để tránh giới hạn `CursorWindow` 2 MB của Android SQLite.
  - `ChapterFtsEntity` (`chapters_fts`): `@Fts4(contentEntity = ChapterEntity::class)` dùng tokenizer `simple` mặc định (yếu với tiếng Trung/CJK).
  - `ReadingProgressEntity`, `ReadingStatEvent`, `BookmarkEntity`, `HighlightEntity`, `GlossaryTermEntity`, `TextReplacementEntity`, `PronunciationEntry`, `CodexNameEntity`, `CodexScanInfoEntity`, `ChapterFormattingEntity`, `TocEntryEntity`, `DownloadQueueEntity`, `SyncRecordEntity`.
- **Cách lưu nội dung gốc vs nội dung đã dịch**:
  - Dùng cơ chế **tráo chỗ trực tiếp (in-place swap)**: bản dịch ghi đè thẳng vào `chapters.content` và `chapters.title` (để Reader, FTS4, TTS, Highlight, Export dùng luôn không cần sửa), còn bản gốc được đẩy sang bảng `chapter_originals` kèm `translatedHash = translated.hashCode()` (32-bit hash).
  - **Hệ quả kiến trúc**: Mô hình nhị phân 1-1 này **không thể mở rộng** để lưu đồng thời bản gốc + bản dịch + bản biên tập theo thể loại + kịch bản TTS, vì ghi đè `chapters.content` sẽ làm sai lệch `translatedHash`, hỏng kiểm tra `LocalBookArchive.archive()`, và lệch toàn bộ `startOffset`/`endOffset` của `HighlightEntity` và `ChapterFormattingEntity`.
- **Hỗ trợ file local ([EpubImporter.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/epub/EpubImporter.kt), [EpubParser.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/epub/EpubParser.kt), [Textdocumentparser.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/epub/Textdocumentparser.kt))**:
  - Hỗ trợ `EPUB`, `TXT`, `Markdown`. Đọc toàn bộ file vào RAM khi parse (nguy cơ tốn RAM với file TXT/EPUB Trung Quốc rất lớn ~50–100+ MB). Chưa có regex nhận diện tiêu đề chương tiếng Trung (`第...章`, `第...回`) hay tiếng Việt (`Chương ...`, `Quyển ...`) trong `TextDocumentParser.CHAPTER_LINE` (chỉ có tiếng Anh: `Chapter/Part/Book/Vol/Prologue/Epilogue`).

---

### C. Source Plugin và Content Extraction

- **Cơ chế đăng ký nguồn ([SourceManager.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/source/SourceManager.kt), [PluginManager.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/source/plugin/PluginManager.kt))**:
  - Toàn bộ nguồn web hoạt động 100% qua **JS Plugin** (`JsPluginSource : BrowseSource : Source`). Đóng gói sẵn 4 plugin trong `assets/plugins/` (`royalroad`, `primordialtranslation`, `wtrlab`, `wuxiaclick`) và tải thêm từ repo `index.json` (mặc định GitHub `AbhinavXT/NovelForge-plugins`, hỗ trợ thêm repo tùy chỉnh và sideload file `.js`).
  - Ngoài ra có 3 nguồn độc lập không implement `Source`: OPDS ([OpdsClient.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/opds/OpdsClient.kt)), Web Article Importer ([Articleextractor.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/web/Articleextractor.kt)), Anna's Archive ([AnnasArchiveClient.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/annas/AnnasArchiveClient.kt)).
- **Kiến trúc Plugin ([JsPlugin.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/source/plugin/JsPlugin.kt), [JsPluginSource.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/source/plugin/JsPluginSource.kt))**:
  - **Không phải JSON-selector**, mà là **JavaScript chạy đồng bộ trên Mozilla Rhino 1.7.15** (chế độ interpreted ES6, không có `async/await`/Promise).
  - Cung cấp sẵn bridge: `fetch`, `fetchText`, `fetchHtml`, `parseHtml` (bọc Jsoup thành `JsNode` an toàn), `encodeForm`, `aesGcmDecrypt`, `rateLimitMs`.
  - Sandbox chặn truy cập Java (`setClassShutter { false }`), có giới hạn stack, thời gian chạy (10s load / 90s call), kích thước body (10 MB), số node (250k). *Lỗ hổng nhỏ*: regex trong Rhino không chịu instruction observer (ReDoS) và `fetch()` không giới hạn domain.
- **Lấy chương, chống trùng & xử lý lỗi**:
  - Chống trùng chương theo URL (`distinctBy`), tạo ID ổn định `<novelId>_c<sha1(url)[0..9]>`, hỗ trợ phân trang danh sách chương ngay trong script (ví dụ `wtrlab.js` gọi API từng batch 250 chương + giải mã AES-GCM).
  - `CreditStripper.kt` tự cắt dòng credit dịch giả/nhóm dịch tiếng Anh.
  - **Điểm yếu xử lý lỗi**: `JsPluginSource.guarded()` nuốt mọi exception và trả `emptyList()`/`null`, không báo chẩn đoán lỗi selector lên UI. `SourceHealthWorker` chỉ kiểm tra HTTP status của trang chủ, nên website đổi DOM (vẫn trả HTTP 200) vẫn hiện `UP`.
  - `Source.search(query)` chưa có tham số `page` (luôn hardcode trang 1).
- **Khả năng thêm nguồn Trung/Việt không sửa core**: **Có thể làm ngay bằng file `.js`**, nhưng gặp 5 rào cản với site Trung/Việt:
  1. `OkHttpPluginHttp` đọc `response.body.string()` — site Trung cổ dùng `GBK/GB18030` khai báo trong `<meta>` thay vì HTTP header sẽ bị lỗi font (mojibake).
  2. `CloudflareInterceptor` ([Cloudflare.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/source/net/Cloudflare.kt)) chỉ dùng WebView ẩn (không có chế độ hiện lên cho user giải Turnstile/CAPTCHA tương tác).
  3. Không có UI đăng nhập / lưu `CookieJar` cho chương VIP (Qidian, JJWXC, Metruyenchu...).
  4. [Novelurlresolver.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/source/Novelurlresolver.kt) hardcode 7 tên miền tiếng Anh cũ — share link truyện Trung/Việt từ trình duyệt sẽ không mở đúng plugin.
  5. Không thực thi được SPA yêu cầu render JS đầy đủ nếu không có API ẩn.

---

### D. AI và Translation

- **Luồng thực tế**: `TranslationSettingsSection` / `TranslationSheet` → `ReaderViewModel.readable()` → [TranslationManager.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/translation/TranslationManager.kt) → [Translators.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/translation/Translators.kt) / [AiCompletions.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/translation/AiCompletions.kt) → Room (`chapters`, `chapter_originals`, `glossary_terms`).
- **Provider hỗ trợ ([TranslationSettings.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/translation/TranslationSettings.kt))**:
  - `CLAUDE` (Anthropic Java SDK, `maxTokens=16000`, beta fallback header).
  - `OPENAI`, `GEMINI` (OpenAI-compat endpoint), `DEEPSEEK`, `OPENROUTER`, `CUSTOM` (URL tùy chỉnh qua `OpenAiCompatibleCompletion`, OkHttp timeout đọc 5 phút).
  - `ON_DEVICE` (Google ML Kit Translate).
- **Bảo mật & cấu hình**: API key lưu **dạng plaintext** trong `SharedPreferences` (`translation.xml`), chỉ loại trừ khỏi Android Auto Backup chứ **chưa mã hóa bằng `KeystoreSecretStore`**.
- **Prompt & Pipeline dịch ([TranslationText.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/translation/TranslationText.kt))**:
  - Prompt cứng (global, không tùy biến theo truyện/thể loại), yêu cầu trả JSON `{"paragraphs": [...], "new_terms": [{"source","target","note"}]}` giữ nguyên số lượng đoạn 1:1.
  - Chia batch 4.000 ký tự, lọc glossary liên quan cho từng batch, đệ quy chia đôi batch khi bị cắt cụt hoặc sai số đoạn, cập nhật `new_terms` ngay cho batch tiếp theo.
- **Giới hạn lớn cho định hướng của bạn**:
  - **Không kết nối được VPS/LAN qua `http://` thuần** vì `AndroidManifest.xml` không có `networkSecurityConfig` cho cleartext (chỉ chạy được qua `https://`).
  - Không có `temperature`, `max_tokens` (bên OpenAI-compat), `response_format`, custom header, streaming (SSE), hay retry/backoff khi gặp HTTP 429 (dịch hàng loạt dừng ngay ở lỗi đầu tiên).
  - Không truyền ngữ cảnh chương trước (rolling summary / Novel Memory) vào prompt dịch.
  - Không có chế độ biên tập lại theo thể loại / văn phong nghe.

---

### E. Character Codex và Memory

- **Nhận diện nhân vật ([NameExtractor.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/codex/NameExtractor.kt), [CodexEngine.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/codex/CodexEngine.kt))**:
  - **100% heuristic/regex dựa trên chữ viết hoa và động từ hội thoại tiếng Anh**, quét tăng dần theo chương nhưng phải bấm tay (`CodexScreen`), không tự quét khi tải/dịch chương.
  - Phân loại đọc-lúc-hiển-thị thành `PERSON`, `FACTION`, `PLACE`, `UNKNOWN`.
  - **Hạn chế chí mạng**: Hoàn toàn **không nhận diện được tên tiếng Trung gốc** (không có chữ viết hoa), và trên tiếng Việt dễ nhầm từ viết hoa đầu câu hoặc bỏ sót cụm tên/xưng hô nếu không tùy chỉnh stopword & động từ hội thoại tiếng Việt.
- **Lưu quan hệ ([Codexgraphviewmodel.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/ui/viewmodel/Codexgraphviewmodel.kt))**:
  - **Không lưu trong DB.** Tính động tại thời điểm mở màn hình bằng cách đếm số chương xuất hiện cùng nhau (co-occurrence) qua FTS4 cho top 25 thực thể. Không có loại quan hệ ngữ nghĩa (sư đồ, kẻ thù, vợ chồng...) hay diễn biến theo thời gian.
- **Nguồn gốc (Provenance) & Phân biệt Thực tế vs Suy luận AI**:
  - **Làm rất tốt nguyên tắc chống spoiler và tách biệt dữ liệu**: `codex_names` giữ `firstChapterNumber` / `lastChapterNumber`, tra cứu trích đoạn trực tiếp từ FTS4 theo chương; câu trả lời từ `ReaderAssistant.askAboutCharacter()` ([ReaderAssistant.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/ai/ReaderAssistant.kt)) bị khóa trần ở tiến độ đọc thật và **không bao giờ ghi ngược vào Codex**.
- **Chỉnh sửa & Truy xuất**:
  - **Chỉ đọc (Read-only)**: người dùng **không thể** thêm/sửa/xóa thực thể, gộp alias (`Hàn Lập` / `Hàn sư huynh` / `Hàn tiền bối`), hay viết ghi chú nhân vật.
  - Nếu dịch lại truyện sau khi quét Codex, dữ liệu Codex bị cũ cho đến khi bấm "Rebuild from scratch".

---

### F. TTS và Audio Engine

- **Engine hiện có ([TTSEngine.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/tts/TTSEngine.kt), [GoogleTTSEngine.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/tts/GoogleTTSEngine.kt), [SherpaOnnxEngine.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/tts/SherpaOnnxEngine.kt), [TTSModelManager.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/tts/TTSModelManager.kt))**:
  - `GoogleTTSEngine` (Android TTS): đang bị lọc cứng tiếng Anh (`Locale.US` + `language == "en"`).
  - `SherpaOnnxEngine`: chạy ONNX cục bộ (Piper VITS, Kokoro, Kitten, Matcha). Danh mục có 53 model, trong đó **có 1 model tiếng Việt** (`vits-piper-vi_VN-vais1000-medium`, 64 MB, 1 giọng).
- **Tiền xử lý, Chunking & Queue ([TTSManager.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/TTSManager.kt), [Pronunciationrules.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/Pronunciationrules.kt))**:
  - Pipeline đọc trực tiếp: `TextReplacementManager` → `PronunciationManager` (regex biên dịch 1 lần, sắp xếp từ dài trước). *Thiếu sót*: `AudioExporter` bỏ qua cả 2 bộ quy tắc này.
  - Tách câu bằng `(?<=[.!?])\s+`, có khoảng nghỉ tùy chỉnh giữa câu/đoạn.
  - Bộ đệm đọc trước (**lookahead 3 câu**, cache 5 câu) hiện **ép kiểu cứng cho `SherpaOnnxEngine`** (`activeEngine as? SherpaOnnxEngine`).
- **Phát nền, MediaSession & Chuyển chương ([Ttsforegroundservice.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/Ttsforegroundservice.kt))**:
  - Đã có ForegroundService (`mediaPlayback`), `MediaSession` + nút tai nghe/Bluetooth, `PARTIAL_WAKE_LOCK` (2h timeout), Sleep Timer, tự chuyển sang chương tiếp theo đã tải ngay cả khi đóng Activity (hoặc hand-off về UI nếu cần tải online).
  - Có lỗi nhỏ: ducking trong `AudioFocusHelper` làm đọc lại câu hiện tại và ghi đè âm lượng; `onPlay/onPause` từ `MediaSession` không gọi `acquireWakeLock`/`releaseWakeLock`.
- **Phân vai nhân vật & Ngữ điệu ([Dialogue.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/tts/Dialogue.kt), [VoiceCasting.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/tts/VoiceCasting.kt))**:
  - Đã có khung tách lời thoại (`“”`, `「」`, `『』`, `""`) và ánh xạ giọng cho nhân vật (lấy từ Codex + giới tính từ Glossary).
  - **Không có ngữ điệu/cảm xúc/nhịp đọc theo đoạn**: `TTSEngine.speak()` chỉ nhận `(text, utteranceId, speed, pitch, volume)`, không có `voiceId`, `emotion`, `style`, `instruct` hay `pauseAfterMs`.
  - Nhận diện người nói và giới tính dùng **100% từ khóa tiếng Anh** (`SPEECH_VERBS`, `male/female/he/she`).
- **Khả năng tích hợp TTS qua Docker VPS / API ngoài**:
  - `TTSManager` và `AudioExporter` đang **hardcode đúng 2 engine** (`googleEngine` và `sherpaEngine`) ở nhiều vị trí; `TTSEngine` chưa có hàm `prefetch()` và `synthesizeToPcm()`/`synthesizeToAudio()`.
  - Muốn tích hợp VieNeu-TTS / F5-TTS / CosyVoice / Edge-TTS / OpenAI-TTS qua Docker VPS, cần nâng cấp `TTSEngine` sang nhận `SpeechRequest(text, voiceId, speed, pitch, volume, emotion, instruct, pauseAfterMs)`, chuẩn hóa cơ chế prefetch chung (cực quan trọng cho độ trễ mạng), và thêm bộ giải mã stream PCM/MP3/Opus vào `AudioTrack`.

---

### G. Storage và Network

- **Cache & Prefetch**: [ChapterPrefetcher.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/ChapterPrefetcher.kt) (LRU 5 chương trong RAM, prefetch trước 2 chương).
- **Download Offline**: [DownloadManager.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/DownloadManager.kt) + [ChapterDownloadWorker.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/worker/ChapterDownloadWorker.kt) (queue trong Room, foreground service, pause/resume/cancel, retry 3 lần, Wi-Fi only, tự xóa chương đã đọc nhưng bảo vệ bản dịch/bookmark/highlight). **Hoạt động rất tốt.**
- **Backup / Restore**: [BackupManager.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/BackupManager.kt) + [AutoBackupWorker.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/worker/AutoBackupWorker.kt). Serialize toàn bộ thư viện + nội dung chương thành 1 chuỗi JSON trong RAM (nguy cơ OOM khi thư viện + dữ liệu AI lớn) và bị thiếu `highlights`, `categories`, `codex`.
- **Network Layer**: Phân mảnh thành **5 cấu hình `OkHttpClient` riêng biệt** ([SourceHttp.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/source-api/src/main/java/com/abhinavxt/novelforge/data/source/SourceHttp.kt), [SyncHttp.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/sync/SyncHttp.kt), `SourceHealthWorker`, Coil, `WebDavProber`). `RetryInterceptor` dùng `Thread.sleep()` chặn luồng và **không retry `POST`** (tất cả API LLM/TTS đều là `POST`), không xử lý `429 Retry-After` hay SSE streaming.
- **Sync đa thiết bị**: [SyncEngine.kt](file:///c:/Users/Dang/Desktop/antigravity/ReaderAIass/app/src/main/java/com/abhinavxt/novelforge/data/sync/SyncEngine.kt) (WebDAV + gzip + ETag + Hybrid Logical Clock + shadow table) thiết kế rất bài bản, có `SyncKind` mở rộng được, nhưng hiện chưa đồng bộ `glossary`, `chapter_originals` hay dữ liệu AI.

---

## 3. Phân loại: Tái sử dụng vs. Cần sửa / Thay thế

### Tái sử dụng trực tiếp (Nền tảng rất mạnh)
1. **Toàn bộ Reader UI & UX** (Compose reader, paged/scroll, E-Ink, font, bookmark, highlight, stats, widget, App Lock).
2. **Hệ thống Download Queue & WorkManager** (`DownloadManager`, `ChapterDownloadWorker`, `ChapterPrefetcher`, `LibraryStorage`, `DatabaseCompactor`).
3. **Engine JS Plugin (Mozilla Rhino)** (`JsPlugin`, `JsPluginSource`, `PluginManager`) — đã có sandbox, rate limit, `aesGcmDecrypt`, và tương thích định dạng catalog `index.json`.
4. **Hạ tầng phát nền TTS & Export M4B** (`TTSForegroundService`, `MediaSession`, `M4BAudiobookBuilder`, `ExportForegroundService`, `PronunciationRules`, `TextReplacementManager`).
5. **Khung đồng bộ WebDAV & `KeystoreSecretStore`** (`data/sync/*`) — có thể tái sử dụng `KeystoreSecretStore` ngay cho mọi API key / VPS token.
6. **Thuật toán dịch chia batch & đệ quy chia đôi** (`TranslationText.batches()`, `AiTranslator.translateBatch()`) — rất hiệu quả để chống lỗi cắt cụt JSON.

### Cần sửa hoặc thay thế trước khi mở rộng
| Thành phần | Mức độ | Lý do & hướng xử lý |
|---|---|---|
| **Mô hình lưu chương (`chapters` + `chapter_originals`)** | **Thay thế / Mở rộng bắt buộc** | Tách sang mô hình **multi-version** (`chapter_versions`: `ORIGINAL`, `TRANSLATED`, `REWRITTEN`, `TTS_SCRIPT`) để không phá vỡ highlight, archive và hash khi có cả dịch lẫn biên tập. |
| **DI thủ công & God classes (`NovelReaderApplication`, `NovelRepository`, `ReaderViewModel`)** | **Tái cấu trúc ưu tiên** | Chuyển sang Hilt (hoặc Koin) + tách tầng UseCase/Service cho AI Pipeline, Novel Memory, TTS Orchestrator để tránh `ReaderViewModel` phình vượt kiểm soát. |
| **AI Gateway (`AiCompletions`, `TranslationSettings`)** | **Nâng cấp lớn** | Mã hóa API key/VPS token qua `KeystoreSecretStore`; thêm `networkSecurityConfig` cho VPS/LAN; hỗ trợ per-book `System Prompt`/`Genre Prompt`/`Reading Profile`, streaming SSE, retry `429`, và tầng `AiProvider` trừu tượng cho cả Cloud / Docker VPS / Local LLM. |
| **Character Codex → Novel Memory** | **Xây mới song song (giữ nguyên tắc chống spoiler)** | `NameExtractor` regex không dùng được cho tiếng Trung/Việt và không lưu được quan hệ ngữ nghĩa hay sự kiện. Cần DB schema mới cho **Novel Memory** (Entities + Aliases + Typed Relations + Chapter Events + World/State Facts + Chapter Summaries) có gắn `sourceChapterNumber` và tách rõ `FACT` vs `AI_INFERENCE`, cho phép user chỉnh sửa. |
| **TTS Engine Abstraction & Dialogue Parser** | **Nâng cấp lớn** | Mở rộng `TTSEngine` thành đa hình (đăng ký động), thêm `SpeechRequest` (có `voiceId`, `emotion`, `instruct`, `pauseAfterMs`), chuẩn hóa prefetch/streaming PCM cho Remote/VPS TTS; sửa lỗi lọc `en` ở `GoogleTTSEngine`, sửa bug ducking ở `AudioFocusHelper`, và nâng cấp `Dialogue.kt` hỗ trợ tiếng Việt hoặc nhận kịch bản phân vai/cảm xúc từ AI. |
| **Source Plugin cho site Trung/Việt & TXT Parser** | **Sửa mục tiêu** | Thêm phát hiện charset `GBK/GB18030` trong `OkHttpPluginHttp`, thêm tùy chọn WebView tương tác cho CAPTCHA, thêm regex chương Trung/Việt trong `TextDocumentParser`, và mở rộng `NovelUrlResolver` đọc mẫu URL từ plugin thay vì hardcode 7 domain. |
| **BackupManager** | **Sửa** | Chuyển sang streaming JSON/ZIP để tránh OOM và bổ sung các bảng bị thiếu (`highlights`, `categories`, `codex`, và các bảng AI mới). |

---

## 4. Các giới hạn kiến trúc có thể cản trở việc mở rộng

1. **Giới hạn 1-phiên-bản của `chapters.content` + `chapters_fts`**: Mọi tính năng (Reader, Search FTS4, Highlight offset, TTS, LocalBookArchive) đều đang bám chặt vào giả định chỉ có 1 chuỗi văn bản duy nhất trong `chapters.content`. Nếu thêm bước "AI biên tập theo thể loại" và "Tối ưu cho nghe", cần quyết định sớm kiến trúc **Multi-Version Chapter** trước khi viết code tính năng.
2. **Không có Foreign Key & `exportSchema = false` ở Room**: Với 22 bảng hiện tại và sắp thêm ~6–10 bảng AI/Memory mới, việc xóa/migrate truyện thủ công rất dễ gây dữ liệu rác (như 4 bảng đang bị rò rỉ hiện nay). Cần bật `exportSchema = true` và chuẩn hóa cleanup theo `novelId`.
3. **Nút thắt `DatabaseCompactor` (256 MB) & `CursorWindow` (2 MB)**: Khi lưu thêm bản dịch + bản biên tập + tóm tắt chương + Novel Memory + kịch bản TTS cho các bộ truyện Trung Quốc dài 2.000–5.000 chương, SQLite sẽ vượt 256 MB rất nhanh. Cần cân nhắc lưu nội dung chương dài hoặc audio cache ra file nén trên disk (hoặc chỉ giữ metadata + summary/memory trong Room).
4. **Hardcode 2 TTS Engine & thiếu lớp Network AI tập trung**: Hiện không có một HTTP client hỗ trợ retry `POST`, `429 Retry-After`, auth token refresh, và SSE streaming cho cả AI LLM lẫn Remote TTS trên Docker VPS.
5. **Thiếu nền tảng đa ngôn ngữ (i18n/NLP) cho Trung–Việt**: Toàn bộ heuristic trong app (`NameExtractor`, `Dialogue.SPEECH_VERBS`, `VoiceCasting` gender keywords, `TextDocumentParser.CHAPTER_LINE`, `GoogleTTSEngine` voice filter, `CreditStripper`, FTS4 `simple` tokenizer) đều đang giả định **tiếng Anh**.

---

> [!TIP]
> **Kết luận chiến lược:** NovelForge v2.12.0 là một **nền móng Android Reader + Plugin + TTS Foreground cực kỳ tốt** (tiết kiệm được nhiều tháng làm UI đọc sách, EPUB/TXT, download queue, WebDAV sync, M4B export và JS plugin sandbox). Tuy nhiên, phần **AI, Codex và TTS casting** của nó mới ở mức cơ bản và thiên về tiếng Anh — bạn nên giữ nguyên phần lõi Reader/Storage/Plugin, sau đó **thiết kế lại sạch 3 trụ cột**: (1) Multi-Version Chapter + Per-Book AI Profile, (2) Novel Memory + Chapter Pipeline (Dịch → Tóm tắt → Biên tập → Cập nhật Memory), và (3) Pluggable TTS Engine hỗ trợ Remote/VPS + cảm xúc/phân vai tiếng Việt.
