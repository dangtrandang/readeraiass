# KẾ HOẠCH TRIỂN KHAI MVP — AI NOVEL READER (TRÊN NỀN NOVELFORGE v2.12.0)

- **Cơ sở lập kế hoạch:** `cautruc/TARGET_ARCHITECTURE_MAP.md`, `novelforge_audit_report.md`, `cautruc/DEEP_AUDIT_CHAPTER_STORAGE.md`, `cautruc/DEEP_AUDIT_TTS_PIPELINE.md`, `cautruc/DEEP_AUDIT_SOURCE_IMPORT.md`.
- **Trạng thái:** **Đã cập nhật theo 5 quyết định chốt & 5 điểm hiệu chỉnh kiến trúc.** Chưa chỉnh sửa source code, chưa viết migration, chưa chốt schema DDL cuối cùng.
- **Quy trình triển khai:** **Chỉ triển khai từng milestone một.** Sau khi hoàn thành mỗi milestone, kiểm tra diff + test và nghiệm thu xong mới giao lệnh milestone tiếp theo (bắt đầu từ **M0**).
- **Nguyên tắc ràng buộc:**
  - Giữ nguyên 2 module Gradle hiện có (`:app`, `:source-api`); phân tách bằng package sạch trong `:app`.
  - Không bắt buộc chuyển toàn bộ sang Hilt/Koin ở MVP; tách DI nhẹ bằng các Container theo tầng.
  - Không tạo God Repository mới thay `NovelRepository`; không đưa AI logic vào `ReaderViewModel` hay `NovelRepository`.
  - Giữ `JsPlugin` làm adapter tương thích; không gọi LLM cho từng chương khi cào web; không sửa UI/UX nếu không cần thiết.
  - Mục chưa kiểm chứng trực tiếp trong mã nguồn hoặc runtime ghi rõ `UNKNOWN / NEED VERIFICATION`.

---

## 1. Năm quyết định kiến trúc đã chốt cho MVP

| # | Vấn đề | Quyết định đã chốt | Nguyên tắc áp dụng |
|---|---|---|---|
| 1 | **Định dạng file chương trên Disk** | **`.txt.gz`** | Nén gzip UTF-8 để tiết kiệm dung lượng cho truyện dài. Đóng gói hoàn toàn chi tiết nén/giải nén bên trong `DiskChapterStorage`; Reader và mọi consumer không biết định dạng file. |
| 2 | **Chiến lược FTS** | **Phương án A (FTS độc lập)** | Tách bảng FTS độc lập khỏi `chapters.content`; **chỉ lập chỉ mục phiên bản active** (không index mọi phiên bản). Khi đổi phiên bản active phải cập nhật FTS đồng bộ (hoặc có cơ chế phục hồi nếu lỗi). |
| 3 | **Đổi phiên bản khi đang TTS** | **Dừng sạch, yêu cầu phát lại** | Không ánh xạ tỷ lệ đoạn ở MVP để tránh đọc lặp hoặc sót nội dung. Gọi `stop()` sạch sẽ khi đổi phiên bản đang đọc. |
| 4 | **Dán URL chương** | **Mở mục lục + giữ nút nhảy tới chương đích** | Lần ngược về trang truyện, mở `NovelDetailScreen` để người dùng kiểm tra truyện/mục lục trước, đồng thời lưu/hiển thị nút mở nhanh đúng chương vừa dán. |
| 5 | **`BackupManager` ở MVP** | **Giữ JSON v2/v3, sửa tương thích** | Chưa làm Streaming ZIP ở MVP; nhưng bản backup **phải lưu được cả `Original` lẫn `Translated`**, không chỉ nội dung active. |

---

## 2. Phạm vi MVP & Ranh giới "Không làm ở MVP"

### Trong phạm vi MVP
1. Giữ nguyên trải nghiệm đọc truyện, thư viện, tiến độ, bookmark, highlight, thống kê và tìm kiếm hiện tại của NovelForge.
2. Nhập truyện từ file local (`EPUB`, `TXT`, `Markdown` — bổ sung nhận diện chương Trung/Việt) và từ website bằng URL (dán URL hoặc Android Share Intent, hỗ trợ cả URL trang truyện lẫn URL chương).
3. In-App Browser (WebView) tải trang, trích xuất DOM và sinh/lưu cấu trúc website thành `Site Profile` (phân tách rule theo loại trang, qua `AI Site Analyzer`).
4. Tải danh sách chương và nội dung chương hàng loạt thuần bằng `Site Profile` (không gọi LLM cho từng chương), song song duy trì `JsPlugin Adapter` cho các nguồn cũ.
5. Lưu trữ đa phiên bản lai **Room (metadata/index/tiến độ) + Disk (`.txt.gz`)** đảm bảo bản `Original` bất biến, đọc thống nhất qua `ChapterContentResolver` và ghi qua các API chuyên biệt theo mục đích.
6. Di chuyển an toàn dữ liệu người dùng hiện có (không phụ thuộc tuyệt đối vào `translatedHash` 32-bit, không xóa dữ liệu legacy ở M1–M2, đối chiếu SHA-256 ở M5, có rollback).
7. TTS hiện tại (`GoogleTTSEngine`, `SherpaOnnxEngine`, `TTSForegroundService`, `AudioExporter`) hoạt động ổn định trên hệ thống lưu trữ mới (và mở lại được giọng tiếng Việt trên `GoogleTTSEngine`).

### Ngoài phạm vi MVP (để dành cho giai đoạn sau MVP)
- Novel Memory Engine, AI Chat đa lượt, Genre Analysis Engine, Rewrite Engine nâng cao.
- Speech Script Generator (emotion/speaker/pause AI), Remote/Docker VPS TTS Provider.
- Streaming ZIP Backup và mở rộng `SyncEngine` cho dữ liệu AI mới.

---

## 3. Thiết kế Lưu trữ Lai, Hợp đồng Đọc/Ghi & Chiến lược Migration

### 3.1. Cổng đọc thống nhất & API ghi chuyên biệt (Nguyên tắc giữ chặt giữa M1 & M2)

```
Reader / TTS / Export / Search / Codex / Recap / AI
                       │
                       ▼
           ChapterContentResolver          (Cổng đọc duy nhất)
                 ┌─────┴─────┐
                 ▼           ▼
               Room        Disk
      (Metadata, versionId, (filesDir/chapter_store/*.txt.gz:
       activeVersion, FTS)   Original, Translated, Rewritten...)
```

- **Quy tắc đọc bắt buộc:** Mọi consumer (`ReaderViewModel`, `TTSManager`, `EpubExporter`, `AudioExporter`, `TextSearchViewModel`, `CodexEngine`, `Recap`, `ReaderAssistant`, `LocalBookArchive`) **tuyệt đối không tự quyết định** đọc `chapters.content`, `chapter_originals` hay file Disk. Mọi truy xuất nội dung đi qua `ChapterContentResolver` / `ChapterVersionStore`.
- **Quy tắc ghi chuyên biệt (cấm hàm `saveContent()` chung chung):**
  - Tải chương / Import EPUB / Import Web → `saveOriginal(chapterId, title, text, provenance)` (không bao giờ ghi đè bằng bản dịch/biên tập).
  - Dịch thuật → `saveTranslated(chapterId, title, text, translationMeta)` (tạo/cập nhật phiên bản `TRANSLATED`, không đụng `ORIGINAL`).
  - Biên tập / Sửa thủ công (chuẩn bị cho sau MVP) → `saveEditedVersion(chapterId, kind, title, text, meta)`.
  - Chuyển phiên bản active → `setActiveVersion(chapterId, versionId)` (thực hiện đồng bộ FTS theo chuỗi nguyên tử/phục hồi ở Mục 3.3).

### 3.2. Phân ranh giới Room vs. Disk, Ghi nguyên tử & Phục hồi Crash
- **Room (metadata, trạng thái, index, tiến độ):**
  - Metadata truyện, danh sách chương, tiến độ đọc, bookmark, **highlight (bổ sung `versionId` cho highlight mới; highlight cũ xem là `legacy anchor`)**, formatting metadata, `Site Profile` (kèm `profileVersion` và trạng thái xác minh), metadata phiên bản chương (`versionId`, `chapterId`, `novelId`, `kind`, `relativePath`, `sha256`, `charCount`, `title`, `isActive`, `provenance`, `migrationState`, `createdAt`), trạng thái migration, và metadata Audio Cache.
- **Disk — Nội dung chương (`filesDir/chapter_store/`):**
  - Đường dẫn an toàn hệ thống file: `filesDir/chapter_store/<novelDir>/<chapterDir>/<versionId>.txt.gz` với `novelDir = sha256(novelId).take(16)`, `chapterDir = sha256(chapterId).take(16)`.
  - Chi tiết nén `.txt.gz` bị ẩn hoàn toàn trong `DiskChapterStorage`.
- **Disk — Audio Cache (`cacheDir/audio_cache/`):**
  - Đường dẫn: `cacheDir/audio_cache/<novelDir>/<chapterDir>/<segmentHash>.<ext>`, áp dụng trần dung lượng LRU (VD: mặc định 200 MB), loại trừ khỏi Backup/Sync.
- **Ghi nguyên tử & Phục hồi sau crash:**
  1. Ghi luồng nén vào `<target>.tmp.<uuid8>`, tính đồng thời `sha256` (trên UTF-8 chưa nén) và `charCount`.
  2. `flush()` + `fd.sync()`.
  3. Đổi tên nguyên tử `tmpFile.renameTo(targetFile)` trên cùng phân vùng `filesDir`.
  4. Ghi metadata vào Room trong `withTransaction`; nếu Room lỗi → xóa `targetFile`.
  5. Khi khởi động nền: xóa mọi `*.tmp.*` cũ hơn 10 phút; quét Mark-and-Sweep dọn file mồ côi trên Disk chưa có trong Room và gắn cờ `MISSING_FILE` cho bản ghi Room mất file đĩa.

### 3.3. Nguyên tắc FTS Phương án A (Chỉ lập chỉ mục phiên bản active)
- Bảng FTS mới độc lập với cột `chapters.content` (không dùng `@Fts4(contentEntity = ChapterEntity::class)` trỏ vào `chapters.content`), **chỉ lưu chỉ mục cho đúng 1 phiên bản đang active của mỗi chương**.
- **Trình tự bắt buộc khi chuyển phiên bản active (VD: `Original` → `Translated`):**
  1. Đọc nội dung phiên bản đích từ `DiskChapterStorage`.
  2. Cập nhật bản ghi tương ứng trong bảng FTS độc lập (trong cùng transaction Room với bước 3 nếu dùng bảng FTS trong cùng DB, hoặc kèm cờ `ftsDirty = true` để tự động đồng bộ lại khi khởi động nếu có bước lỗi).
  3. Chỉ xác nhận đổi `activeVersionId` sau khi bước 1–2 thành công.
- **Toàn bộ truy vấn FTS bắt buộc phải kiểm tra & cập nhật đồng bộ (không chỉ `ChapterDao.searchChapterContent()`):**
  - `ChapterDao.searchChapterContent()` (`Daos.kt:410–426`)
  - `CodexDao.getMentions()` (`Daos.kt:485–503`)
  - `CodexDao.getMentionChapterNumbers()` (`Daos.kt:508–520`)
  - `TextSearchViewModel.resolveParagraphIndex()` (`Textsearchviewmodel.kt:135–143`)
  - `CodexViewModel.resolveParagraphIndex()` (`Codexviewmodel.kt:226–230`)
  - `CodexGraphViewModel.resolveParagraphIndex()` (`Codexgraphviewmodel.kt:233–242`)
  - `DatabaseCompactor.kt` (`L70`: đổi lệnh `optimize` sang bảng FTS mới).

### 3.4. Chiến lược Migration dữ liệu cũ (Không phụ thuộc tuyệt đối vào `translatedHash`)
- **Nguyên tắc nhận diện:** `String.hashCode()` chỉ dài 32-bit (có thể trùng va chạm), nên `chapters.content.hashCode() == chapter_originals.translatedHash` **chỉ là bằng chứng nhận diện theo logic cũ**, không phải bằng chứng toàn vẹn tuyệt đối. Đồng thời, **không tự suy đoán chắc chắn** một chương là `Original` thuần túy chỉ vì nó vắng mặt trong `chapter_originals` — luôn ghi nhận rõ `provenance` (nguồn gốc dữ liệu legacy) và `migrationState`.

| Trạng thái trong Room v31 | Cách phân loại & Ghi nhận provenance | Bảo toàn dữ liệu cũ |
|---|---|---|
| **Case 1:** `chapters.content != null`, không có `chapter_originals` | Ghi ra đĩa thành phiên bản `ORIGINAL` (`isActive = true`), gắn `provenance = LEGACY_CHAPTER_CONTENT` (phân biệt với `FRESH_INGESTION`). | Giữ nguyên `chapters.content` qua M1–M2. |
| **Case 2:** `chapters.content != null`, có `chapter_originals`, `hashCode == translatedHash` | Ghi `chapter_originals.original` (+ `originalTitle ?: chapters.title`) thành `ORIGINAL` (`provenance = LEGACY_CHAPTER_ORIGINALS`); ghi `chapters.content` (+ `chapters.title`) thành `TRANSLATED` (`isActive = true`, `provenance = LEGACY_HASH_MATCHED`). | Giữ nguyên cả `chapters.content` và `chapter_originals` qua M1–M2. |
| **Case 3:** `chapters.content != null`, có `chapter_originals`, `hashCode != translatedHash` | **Không gán đè `chapters.content` làm `ORIGINAL`.** Ghi `chapter_originals.original` thành `ORIGINAL` (`provenance = LEGACY_CHAPTER_ORIGINALS`); ghi `chapters.content` thành phiên bản riêng `UNVERIFIED_ACTIVE` (`isActive = true`, `provenance = LEGACY_HASH_MISMATCH`) kèm log cảnh báo. | Giữ nguyên cả hai bảng để kiểm chứng/khôi phục. |
| **Case 4:** `chapters.content == null` | Không tạo file Disk. Nếu có `chapter_originals` mồ côi → giữ nguyên, đánh dấu kiểm tra. | Không xóa. |

- **Thực thi, Kiểm chứng & Rollback:**
  - Chạy bằng **background Migration Runner** theo lô 20–50 chương có checkpoint (không chạy copy dữ liệu trong `Room.Migration.migrate()`).
  - **Không xóa `chapter_originals` và không đặt `chapters.content = NULL` trong M1 hoặc M2.**
  - Ở **M5**: chạy bước xác minh **đối chiếu SHA-256** giữa dữ liệu nguồn (Room legacy) và nội dung đọc lại từ file `.txt.gz` trên Disk cho 100% chương đã migrate.
  - **Rollback:** Tắt cờ bật `ChapterVersionStore` → app đọc lại `chapters.content` + `chapter_originals` còn nguyên vẹn và xóa thư mục `filesDir/chapter_store/`.

---

## 4. Kế hoạch chi tiết 6 Milestone (M0 – M5)

---

### Milestone M0: Chuẩn bị Codebase, Ranh giới DI nhẹ & Ổn định Nền

> **Tách rõ 2 nhóm trong M0** để tránh ôm đồm và dễ kiểm soát diff:
> - **M0a (Bắt buộc — nền tảng kỹ thuật):** `exportSchema = true`, kiểm tra chuỗi migration Room hiện có, chạy baseline unit test, tạo `AppContainers` phân nhóm DI nhẹ.
> - **M0b (Phụ trợ — dọn lỗi nền đã xác minh):** Chuyển AI API key sang `SecretVault`, vá các bug đã xác minh (`ReaderText.fromHtml()`, `GoogleTTSEngine` tiếng Việt, `AudioFocusHelper` ducking, `TTSManager.stop()`, `removeRowsFromLibrary()` rò rỉ 4 bảng), và chỉ xóa mã chết sau khi xác minh không còn tham chiếu gián tiếp.
> - **Lưu ý bắt buộc:** **KHÔNG xóa `chapter_originals` trong `migrateNovel()` ở M0** — giữ nguyên cho đến khi migration đa phiên bản hoàn tất và được xác minh.

- **Phụ thuộc:** Không (điểm bắt đầu từ v2.12.0).
- **Kết quả cần đạt:**
  - Baseline test xanh, Room xuất schema JSON đầy đủ, DI được gom nhóm theo tầng trong `AppContainers`.
  - Các lỗi nền cản trở trực tiếp MVP đã được vá gọn, AI API key không còn lưu plaintext.
- **File / Class hiện có bị ảnh hưởng:**
  - *Nhóm M0a:*
    - `app/build.gradle.kts` (thêm `ksp { arg("room.schemaLocation", ...) }`).
    - `app/.../data/database/AppDatabase.kt` (bật `exportSchema = true`).
    - `app/.../NovelReaderApplication.kt` (gom 20+ singleton phẳng vào `AppContainers`, giữ getter tương thích tạm cho Workers nếu cần).
  - *Nhóm M0b:*
    - `app/src/main/AndroidManifest.xml` (tham chiếu `networkSecurityConfig` nếu cần cho VPS/LAN).
    - `app/.../data/sync/SecretStore.kt` & `app/.../data/translation/TranslationSettings.kt` (di chuyển AI API key từ plaintext `translation.xml` sang `KeystoreSecretStore`).
    - `app/.../util/ReaderText.kt` (`fromHtml()` L11–31: vá bug mất thân `<br>` khi dính thẻ `<p>` lẻ + trim `\u00A0`).
    - `app/.../data/tts/GoogleTTSEngine.kt` (L77, L335: bỏ lọc cứng `Locale.US` / `en`).
    - `app/.../data/tts/Audiofocushelper.kt` (L102–105, L145–148) & `app/.../data/TTSManager.kt` (`setVolume` L1035–1043, `stop` L930–949).
    - `app/.../data/NovelRepository.kt` (`removeRowsFromLibrary()` — chỉ bổ sung xóa 4 bảng mồ côi `codex_names`, `codex_scan_info`, `text_replacements`, `download_queue`; **không đụng `migrateNovel()` / `chapter_originals`**).
    - Kiểm tra tham chiếu gián tiếp trước khi xóa 3 file mã chết: `NovelFullProvider.kt`, `EfremnetProvider.kt`, `TTSControls.kt`.
- **File / Class cần tạo mới:**
  - `app/.../di/AppContainers.kt` (`StorageContainer`, `IngestionContainer`, `AiContainer`, `SpeechContainer`).
  - `app/src/main/res/xml/network_security_config.xml`.
- **Interface cần có:**
  - `SecretVault` (giao diện lưu/đọc bí mật dùng chung từ `KeystoreSecretStore`).
- **Các bước triển khai theo thứ tự:**
  1. *(M0a)* Chạy `./gradlew testDebugUnitTest` làm baseline; bật `exportSchema = true`; xác minh chuỗi migration v7→v31.
  2. *(M0a)* Tạo `AppContainers` và sắp xếp lại wiring trong `NovelReaderApplication`.
  3. *(M0b)* Tạo `SecretVault`, di chuyển key trong `TranslationSettings` (đọc key cũ 1 lần → ghi mã hóa → xóa plaintext).
  4. *(M0b)* Vá `ReaderText.fromHtml()`, `GoogleTTSEngine`, `AudioFocusHelper` + `TTSManager.stop()`, `removeRowsFromLibrary()`.
  5. *(M0b)* Grep kiểm tra 0 tham chiếu trực tiếp & gián tiếp tới 3 file mã chết rồi mới xóa.
- **Rủi ro & Cách kiểm thử:**
  - *Rủi ro:* Keystore lỗi trên máy Android 7–8 cũ (`UNKNOWN / NEED VERIFICATION`).
  - *Kiểm thử:* Pass 100% unit test hiện có + unit test mới cho `ReaderText.fromHtml()` (HTML tiếng Trung `<br>+<p>+&nbsp;`), di chuyển key `TranslationSettings`, và `AudioFocusHelper` ducking.
- **Acceptance Criteria (Điểm nghiệm thu trước khi duyệt M1):**
  - `./gradlew testDebugUnitTest` pass 100%, sinh được file schema JSON của Room v31.
  - Diff rõ ràng, không chạm logic đọc/ghi `chapters.content` hay `chapter_originals`.
  - AI API key không còn lưu plaintext; `GoogleTTSEngine` mở khóa được giọng tiếng Việt.

---

### Milestone M1: Chapter Version Store (Room Metadata + Disk `.txt.gz`) & Migration Runner

- **Phụ thuộc:** M0 (đã nghiệm thu).
- **Kết quả cần đạt:**
  - Có `DiskChapterStorage` (`.txt.gz`, ghi nguyên tử, SHA-256, phục hồi crash, dọn file mồ côi), `ChapterVersionStore` (API ghi chuyên biệt), `ChapterContentResolver` (cổng đọc thống nhất có dual-read fallback), `AudioCacheStore` (Disk + LRU), và `ChapterStorageMigrator` (xử lý 4 case có `provenance`, không xóa dữ liệu cũ).
- **File / Class hiện có bị ảnh hưởng:**
  - `app/.../data/database/AppDatabase.kt` (thêm migration additive tạo bảng metadata phiên bản, bảng FTS độc lập mới, trạng thái migration; **không sửa/xóa `chapters.content` hay `chapter_originals`**).
  - `app/.../data/LibraryStorage.kt` (tích hợp dọn `.tmp.*` và file mồ côi).
  - `app/.../di/AppContainers.kt` (đăng ký các thành phần lưu trữ mới).
- **File / Class cần tạo mới:**
  - `app/.../data/storage/DiskChapterStorage.kt` (đóng gói hoàn toàn nén `.txt.gz`, đường dẫn hash, atomic write `.tmp → sync → rename`, SHA-256, orphan GC).
  - `app/.../data/storage/ChapterVersionEntities.kt` & `ChapterVersionDao.kt` (metadata phiên bản + bảng FTS độc lập phương án A).
  - `app/.../data/storage/ChapterVersionStore.kt` (cài đặt API ghi chuyên biệt `saveOriginal`, `saveTranslated`, `saveEditedVersion`, `setActiveVersion` đồng bộ FTS theo trình tự an toàn).
  - `app/.../data/storage/ChapterContentResolver.kt` (cổng đọc duy nhất cho mọi consumer, hỗ trợ dual-read fallback cho chương chưa migrate).
  - `app/.../data/storage/ChapterStorageMigrator.kt` (chạy nền theo lô 20–50 chương có checkpoint, phân loại 4 case có `provenance`, không xóa dữ liệu cũ).
  - `app/.../data/storage/AudioCacheStore.kt` (`cacheDir/audio_cache/` + giới hạn dung lượng LRU).
- **Interface cần có:**
  - `ChapterContentResolver`: `resolveActive(chapterId)`, `resolveVersion(chapterId, kind)`, `listVersions(chapterId)`.
  - `ChapterVersionWriter` (hoặc trên `ChapterVersionStore`): `saveOriginal(...)`, `saveTranslated(...)`, `saveEditedVersion(...)`, `setActiveVersion(...)`, `deleteNovelVersions(novelId)`.
- **Các bước triển khai theo thứ tự:**
  1. Xây `DiskChapterStorage` (`.txt.gz`, atomic write, SHA-256, orphan GC) + unit test.
  2. Thêm Room metadata entities/DAO + bảng FTS độc lập (Phương án A) + migration additive.
  3. Xây `ChapterVersionStore` (API ghi chuyên biệt + quy trình đổi active cập nhật FTS nguyên tử/phục hồi) & `ChapterContentResolver`.
  4. Xây `ChapterStorageMigrator` (4 case + checkpoint + provenance).
  5. Xây `AudioCacheStore` (LRU cap).
- **Rủi ro & Cách kiểm thử:**
  - *Rủi ro:* Ghi đồng thời cùng 1 chương → dùng `Mutex` theo `chapterId`.
  - *Rủi ro:* Lỗi giữa bước đổi active và cập nhật FTS → dùng transaction / cờ `ftsDirty` để tự đồng bộ lại.
  - *Kiểm thử:* Unit test cho cả 4 case migration (xác nhận không gán nhầm bản dịch thành `ORIGINAL`, ghi đúng `provenance`), test crash recovery `.tmp.*`, test đồng bộ FTS khi đổi active `Original ↔ Translated`, test rollback.
- **Acceptance Criteria (Điểm nghiệm thu trước khi duyệt M2):**
  - Ghi/đọc/chuyển phiên bản `.txt.gz` hoạt động ổn định, bản `Original` bất biến tuyệt đối.
  - `ChapterStorageMigrator` chạy đúng cả 4 case trên DB mẫu v31; dữ liệu legacy (`chapters.content`, `chapter_originals`) còn nguyên 100%.

---

### Milestone M2: Chuyển Toàn Bộ Consumer sang `ChapterContentResolver` & `ChapterVersionStore`

- **Phụ thuộc:** M1 (đã nghiệm thu).
- **Kết quả cần đạt:**
  - Không còn consumer nào đọc trực tiếp `chapters.content` hay `chapter_originals`; toàn bộ đi qua `ChapterContentResolver` (đọc) và API ghi chuyên biệt của `ChapterVersionStore` (ghi).
  - FTS Phương án A hoạt động đầy đủ cho Tìm kiếm toàn văn, Codex và nhảy đoạn.
  - Highlight mới gắn `versionId` (highlight cũ là `legacy anchor`), không tô nhầm khi đổi phiên bản.
  - Đổi phiên bản khi đang nghe TTS → dừng sạch TTS.
- **File / Class hiện có bị ảnh hưởng (chỉ rõ điểm gọi cụ thể):**
  1. **Reader & Highlights & Formatting:**
     - `ReaderViewModel.kt`: `loadChapter()` (L530–657) và `requestStitchNext()` (L1063–1123) chuyển sang `ChapterContentResolver.resolveActive()`; `readable()` (L142–161) gọi `TranslationManager` lưu bản `TRANSLATED` rồi reload từ resolver; `loadFormatting()` (L513–524) chỉ áp dụng `ChapterFormatting` khi `versionKind == ORIGINAL`; `addHighlight()` (L992–1023) gắn `versionId` của phiên bản đang xem.
     - `Entities.kt` (`HighlightEntity` L242–271) & `AppDatabase.kt`: bổ sung cột nullable `versionId: String? = null` (null = `legacy anchor`).
     - `ReaderContent.kt` (L1310–1331): chỉ hiển thị highlight khi `hl.versionId == currentVersionId` (hoặc với `legacy anchor` thì chỉ hiển thị ở `ORIGINAL` kèm kiểm tra khớp `selectedText`; tuyệt đối không áp dụng vị trí cũ sang bản dịch).
     - `ReaderChrome.kt` / `ReaderScreen.kt`: thêm nút chuyển phiên bản gọn nhẹ; khi đổi phiên bản đang mở mà TTS đang chạy → gọi `ttsManager.stop()` sạch sẽ.
  2. **Translation:**
     - `TranslationManager.kt` (`translateChapter` L63–92, `restoreBook` L106–117, `isTranslated` L54–55, `untranslatedChapters` L95–98): đọc `ORIGINAL` qua `ChapterContentResolver`, ghi bản dịch qua `saveTranslated()`, bỏ ghi đè `chapters.content`/`title`; `restoreBook()` gọi `setActiveVersion` về `ORIGINAL`.
  3. **Download, Prefetch & Local Importers:**
     - `DownloadManager.kt` (`DownloadQueue.attempt` L132–144, `ReadChapterCleanup.clean` L188–203), `NovelRepository.downloadChapter()` (L248–265), `UpdateCheckerWorker.kt` (L87–126): ghi qua `saveOriginal()`; `ReadChapterCleanup` kiểm tra phiên bản tồn tại qua `ChapterVersionStore`.
     - `ChapterPrefetcher.kt` (L45–136): đổi khóa LRU sang `(chapterId, versionId)`.
     - `EpubImporter.kt` (L305–322) & `Webpageimporter.kt` (L99–113): ghi qua `saveOriginal()`; bổ sung regex chương Trung/Việt vào `TextDocumentParser.kt`.
  4. **LocalBookArchive & Sync Fingerprint:**
     - `LocalBookArchive.kt` (`archive` L93–142, `restore` L153–243) & `RoomSyncStore.backfillFingerprints()` (L583–592): luôn đối chiếu/tính fingerprint/xóa/khôi phục trên phiên bản **`ORIGINAL`** qua `ChapterContentResolver` / `ChapterVersionStore`.
  5. **Toàn bộ chuỗi FTS Phương án A & Codex & Recap & Assistant:**
     - Chuyển toàn bộ 7 điểm phụ thuộc `chapters_fts` sang bảng FTS độc lập mới: `ChapterDao.searchChapterContent()` (`Daos.kt:410–426`), `CodexDao.getMentions()` (`L485–503`), `CodexDao.getMentionChapterNumbers()` (`L508–520`), `TextSearchViewModel.resolveParagraphIndex()` (`L135–143`), `CodexViewModel.resolveParagraphIndex()` (`L226–230`), `CodexGraphViewModel.resolveParagraphIndex()` (`L233–242`), `DatabaseCompactor.kt` (`L70`).
     - `CodexEngine.kt` (L78), `NovelRepository.buildRecap()` (L646–668), `ReaderAssistant.kt` (L36–63): đổi sang `ChapterContentResolver`.
  6. **TTS & Exporters:**
     - `TTSManager.kt`: `PlaybackSession` (L221–226) lưu `versionId`; `advanceToNextChapter()` (L792–835) đọc chương kế qua `ChapterContentResolver.resolveActive()`; thêm hủy `advanceJob` trong `stop()`/`stopPlaybackOnly()` để vá race condition.
     - `EpubExporter.kt` (L58–96) & `NovelDetailViewModel.kt` (`export*Audio` L501–661, `calculateEstimatedTime` L680–719): đọc qua `ChapterContentResolver` và dùng `charCount` từ metadata Room.
- **Các bước triển khai theo thứ tự:**
  1. Chuyển toàn bộ điểm ghi (`EpubImporter`, `WebpageImporter`, `DownloadQueue`, `UpdateCheckerWorker`, `TranslationManager`).
  2. Chuyển Reader (`ChapterPrefetcher`, `ReaderViewModel`, `ReaderContent` với `HighlightEntity.versionId`, `loadFormatting`).
  3. Chuyển toàn bộ 7 điểm FTS Phương án A + `CodexEngine`, `Recap`, `ReaderAssistant`.
  4. Chuyển `LocalBookArchive`, `RoomSyncStore.backfillFingerprints`, `TTSManager.advanceToNextChapter`, `EpubExporter`, `AudioExporter` callers.
- **Rủi ro & Cách kiểm thử:**
  - *Rủi ro:* Sót call site đọc trực tiếp `chapters.content` hoặc quên cập nhật truy vấn FTS của Codex → kiểm tra bằng grep toàn repo sau khi hoàn tất M2.
  - *Kiểm thử:* Test chuyển `Original ↔ Translated`: FTS tìm đúng từ của bản đang active (không lẫn từ bản cũ); highlight chỉ hiện đúng phiên bản tạo ra; TTS đang chạy thì tự dừng sạch khi đổi phiên bản; chuyển chương nền TTS đọc đúng bản đang active; archive EPUB đã dịch thành công.
- **Acceptance Criteria (Điểm nghiệm thu trước khi duyệt M3):**
  - 0 consumer nào ngoài `ChapterVersionStore`/`ChapterStorageMigrator` đọc trực tiếp `chapters.content` hay `chapter_originals`.
  - FTS Phương án A chạy đúng trên cả Tìm kiếm toàn văn, Codex Mentions, Codex Graph và nhảy đoạn.
  - Highlight mới có `versionId`; highlight cũ không hiển thị sai trên bản dịch.

---

### Milestone M3: Browser & Content Ingestion (WebView + DOM Extraction + JsPlugin Adapter)

- **Phụ thuộc:** M1 & M2 (ghi bản `Original` qua `saveOriginal()`), M0 (`ReaderText.fromHtml()` đã vá).
- **Kết quả cần đạt:**
  - In-App Browser (WebView thật) hỗ trợ cookie, đăng nhập, CAPTCHA (tái sử dụng mẫu `ChallengeWebView`), và nút nhập truyện.
  - `Site Profile` có **nhóm rule tách biệt theo loại trang** (trang thông tin truyện, trang mục lục, trang nội dung chương, quy tắc phân trang mục lục/chương) + `profileVersion` + `verificationStatus`.
  - `DomExtractionEngine` tải danh sách chương và nội dung chương hàng loạt thuần bằng `Site Profile` (**0 lần gọi LLM**).
  - Dán URL chương → lần về trang truyện, mở `NovelDetailScreen` kèm nút/tùy chọn mở nhanh đúng chương vừa dán.
  - `JsPlugin` được bọc thành `JsPluginAdapter` giữ nguyên tương thích mọi plugin cũ.
- **File / Class hiện có bị ảnh hưởng:**
  - `app/.../MainActivity.kt` (`handleDeepLink()` L374–384) & `app/.../ui/Navigation.kt` (thêm route `BrowserScreen`, truyền optional `highlightChapterUrl` sang `NovelDetailScreen`).
  - `app/.../ui/screens/Importfromurlscreen.kt` & `Importfromurlviewmodel.kt` (gọi `IngestionCoordinator`, vá race condition `confirmAdd()` L172–181, giữ lại `targetChapterUrl` khi mở `NovelDetailScreen`).
  - `app/.../ui/screens/NovelDetailScreen.kt` / `NovelDetailViewModel.kt`: hiển thị banner/nút nhỏ "Đọc chương vừa dán" nếu mở từ URL chương.
  - `app/.../data/source/SourceManager.kt`, `JsPluginSource.kt`: bọc trong `JsPluginAdapter`.
  - `app/.../data/source/net/Cloudflare.kt` & `data/annas/ChallengeWebView.kt`: tái sử dụng mẫu hidden-first → visible WebView (`Result.NeedsPerson`).
  - `app/.../data/DownloadManager.kt` & `worker/Updatecheckerworker.kt`: tải chương qua `IngestionCoordinator` (chạy cho cả `SiteProfile` lẫn `JsPluginAdapter`).
- **File / Class cần tạo mới:**
  - `app/.../data/ingestion/SiteProfile.kt` & `SiteProfileStore.kt` (Room): lưu rule tách riêng theo 4 nhóm (`novelInfoRules`, `tocRules`, `chapterContentRules`, `paginationRules`) + `profileVersion`, `verificationStatus`, `charsetMode`, `requiresWebView`.
  - `app/.../data/ingestion/DomExtractionEngine.kt`: thực thi rule theo từng loại trang (HTTP charset-aware hoặc WebView DOM, chuẩn hóa qua `ReaderText.fromHtml()`, **0 lần gọi LLM**).
  - `app/.../data/ingestion/WebViewExtractor.kt`: bọc WebView dùng chung `CookieManager`, hỗ trợ chế độ ngầm và chế độ hiện khi cần tương tác.
  - `app/.../data/ingestion/JsPluginAdapter.kt`: bọc `SourceManager`/`JsPluginSource` vào interface `IngestionSource`.
  - `app/.../data/ingestion/IngestionCoordinator.kt`: chọn nguồn theo ưu tiên (`SiteProfile` khớp domain → `JsPluginAdapter` → mở `BrowserScreen` / `WebPageImporter`).
  - `app/.../ui/screens/BrowserScreen.kt` & `ui/viewmodel/BrowserViewModel.kt`.
- **Interface cần có:**
  - `IngestionSource`: `canHandle(url)`, `resolveUrl(url)` (trả `canonicalNovelUrl` + `targetChapterUrl?`), `fetchNovelDetails(canonicalUrl)`, `fetchChapterContent(chapterUrl)`.
  - `BrowserDomProvider`: cung cấp `(finalUrl, renderedHtml)` từ WebView.
- **Các bước triển khai theo thứ tự:**
  1. Xây `SiteProfile` (4 nhóm rule + version + verificationStatus) & `SiteProfileStore`.
  2. Xây `DomExtractionEngine` (hỗ trợ `<meta charset>`/GBK, phân trang mục lục, gộp chương nhiều trang, lọc quảng cáo).
  3. Xây `WebViewExtractor` + `BrowserScreen` / `BrowserViewModel`.
  4. Xây `JsPluginAdapter` + `IngestionCoordinator`, nối `ImportFromUrlViewModel`, `NovelDetailScreen` (giữ chương đích), `DownloadManager`, `UpdateCheckerWorker`.
- **Rủi ro & Cách kiểm thử:**
  - *Rủi ro:* Rò rỉ bộ nhớ WebView khi tải hàng loạt → dùng HTTP kèm `CookieManager` cho tải hàng loạt khi `requiresWebView == false`, và tái sử dụng 1 WebView offscreen có timeout khi `requiresWebView == true`.
  - *Kiểm thử:* Unit test `DomExtractionEngine` trên HTML fixture (UTF-8, GBK, `<br>+<p>`, phân trang, URL chương → URL truyện); test hồi quy 4 `JsPlugin` đóng gói sẵn; test dán URL chương mở `NovelDetailScreen` có nút nhảy đúng chương.
- **Acceptance Criteria (Điểm nghiệm thu trước khi duyệt M4):**
  - Domain có `Site Profile` nhập được truyện từ cả URL truyện lẫn URL chương, tải 20+ chương liên tiếp với **0 lần gọi LLM**.
  - 4 plugin `JsPlugin` đóng gói sẵn vẫn hoạt động không lỗi qua `JsPluginAdapter`.
  - Race condition `ImportFromUrlScreen.confirmAdd()` đã được xử lý.

---

### Milestone M4: AI Site Analyzer & Tự động sinh/xác minh Site Profile

- **Phụ thuộc:** M3 (`BrowserScreen`, `SiteProfileStore`, `DomExtractionEngine`), M0 (`SecretVault`).
- **Kết quả cần đạt:**
  - Mở website mới trong `BrowserScreen` → `AI Site Analyzer` phân tích DOM rút gọn **theo loại trang cần phân tích** (VD: tối đa 1 lần cho trang truyện/mục lục + 1 lần cho trang chương, chỉ gọi lại khi `Site Profile` bị đánh dấu vỡ DOM; **tuyệt đối không gọi khi tải từng chương**).
  - Tự động chạy `SiteProfileValidator` kiểm chứng `SiteProfileDraft` ngay trên DOM thật trước khi lưu (chỉ lưu khi đạt ngưỡng hợp lệ và user xác nhận bản xem trước).
- **File / Class hiện có bị ảnh hưởng:**
  - `app/.../data/translation/AiCompletions.kt`, `Translators.kt`: tách lớp gọi HTTP/SDK provider xuống `LlmGateway` trong `data/infra/llm/` (dùng chung cho cả `TranslationManager` và `AiSiteAnalyzer`).
  - `app/.../ui/viewmodel/BrowserViewModel.kt` & `BrowserScreen.kt`: thêm luồng "Phân tích trang truyện / Phân tích trang chương bằng AI" → hiển thị bản xem trước (tiêu đề, số chương mẫu, đoạn trích mẫu) → xác nhận lưu `Site Profile`.
  - `app/.../data/ingestion/IngestionCoordinator.kt`: khi `DomExtractionEngine` thất bại liên tiếp → đặt `verificationStatus = INVALIDATED` và gợi ý user phân tích lại (không tự động spam LLM ngầm).
- **File / Class cần tạo mới:**
  - `app/.../data/infra/llm/LlmGateway.kt` (độc lập nhà cung cấp, bọc Claude + OpenAI-compatible, `POST` retry/backoff `429`, đọc key từ `SecretVault`).
  - `app/.../data/ai/siteanalyzer/DomSnapshotSanitizer.kt` (lọc `<script>`/`<style>`/`<svg>`/comment, rút gọn danh sách lặp để giữ prompt gọn nhẹ).
  - `app/.../data/ai/siteanalyzer/AiSiteAnalyzer.kt` (implement `SiteAnalyzerPort`, tách rõ `analyzeNovelAndTocPage()` và `analyzeChapterPage()`).
  - `app/.../data/ingestion/SiteProfileValidator.kt` (kiểm chứng từng nhóm rule trên DOM thực tế, giới hạn tối đa 2 vòng tự sửa nếu selector chưa khớp).
- **Interface cần có:**
  - `LlmGateway`: `complete(request: LlmRequest): LlmResponse`.
  - `SiteAnalyzerPort`: `analyzeNovelAndTocPage(...)`, `analyzeChapterPage(...)`.
- **Các bước triển khai theo thứ tự:**
  1. Tách `LlmGateway` đọc key từ `SecretVault` (không làm hỏng `TranslationManager`).
  2. Xây `DomSnapshotSanitizer` + unit test giảm kích thước DOM 500 KB xuống ~10–25 KB mà vẫn giữ đủ cấu trúc selector.
  3. Xây `AiSiteAnalyzer` + `SiteProfileValidator` (tách riêng phân tích trang truyện/mục lục và trang chương).
  4. Nối UI xác nhận xem trước trong `BrowserScreen` / `BrowserViewModel`.
  5. Kiểm thử thực tế trên tối thiểu 3 website (gồm 1 site tiếng Trung như `biquge.tw` — `UNKNOWN / NEED VERIFICATION` về cấu trúc HTML/WAF live cho tới khi chạy thử).
- **Rủi ro & Cách kiểm thử:**
  - *Rủi ro:* LLM sinh selector quá rộng dính quảng cáo → chặn bằng `SiteProfileValidator` + màn hình xem trước cho user duyệt.
  - *Kiểm thử:* Unit test mock `LlmGateway` cho cả 2 loại trang; test đếm số lần gọi `LlmGateway` khi tải 20 chương sau khi lưu `Site Profile` phải bằng **0**.
- **Acceptance Criteria (Điểm nghiệm thu trước khi duyệt M5):**
  - Sinh và xác minh được `Site Profile` cho website mới qua tối đa 1 lần gọi LLM/loại trang (giới hạn thử lại ≤ 2 vòng nếu lỗi).
  - Tải 20+ chương liên tiếp từ website mới với **0 lần gọi LLM**.

---

### Milestone M5: Kiểm thử Tích hợp, Đối chiếu Migration SHA-256, Backup tương thích & Ổn định TTS

- **Phụ thuộc:** M0, M1, M2, M3, M4 (đã nghiệm thu).
- **Kết quả cần đạt:**
  - Xác minh toàn vẹn migration dữ liệu cũ bằng **đối chiếu SHA-256** giữa dữ liệu legacy và file `.txt.gz` trên Disk cho 100% chương.
  - `BackupManager` (JSON v2/v3) backup và restore được **cả `Original` lẫn `Translated`** qua `ChapterVersionStore` (chưa làm Streaming ZIP ở MVP).
  - `TTSForegroundService` và `TTSManager` hoạt động ổn định hoàn toàn trên hệ thống mới (vá nốt đồng bộ `MediaSession`/`WakeLock` khi pause từ UI hoặc chuyển chương).
- **File / Class hiện có bị ảnh hưởng:**
  - `app/.../data/BackupManager.kt`: đọc từ `ChapterVersionStore` để xuất đầy đủ cả `Original` và `Translated` vào JSON v2/v3; khi restore thì ghi qua `saveOriginal()` và `saveTranslated()` (không ghi đè gốc). *(`UNKNOWN / NEED VERIFICATION`: ngưỡng dung lượng RAM gây OOM với JSON trên máy 4 GB RAM.)*
  - `app/.../data/Ttsforegroundservice.kt`: quan sát `ttsManager.state` để đồng bộ `MediaSession` / notification / `WakeLock` từ mọi nguồn; gia hạn `WakeLock` 2h thay vì stop/start service mỗi lần chuyển chương.
  - `app/.../data/storage/ChapterStorageMigrator.kt`: bổ sung bước kiểm toán đối chiếu SHA-256 giữa dữ liệu nguồn và file `.txt.gz` trên Disk; **chỉ cho phép dọn dữ liệu legacy (`chapter_originals` / `chapters.content`) sau khi bước kiểm toán SHA-256 đạt 100% và được chủ dự án xác nhận**.
- **File / Class cần tạo mới:**
  - Bộ test tích hợp: `ChapterStorageMigrationTest.kt`, `MultiVersionReaderFtsTest.kt`, `MultiVersionTtsTest.kt`, `SiteProfileIngestionTest.kt`, `BackupMultiVersionCompatTest.kt`.
- **Các bước triển khai theo thứ tự:**
  1. Chạy bộ test nâng cấp từ DB v31 mẫu (đủ 4 case migration + EPUB local + archived + highlights + bookmarks) và đối chiếu SHA-256 đạt 100%.
  2. Chạy test rollback (mô phỏng lỗi giữa chừng → tắt cờ → xác nhận dữ liệu cũ nguyên vẹn).
  3. Cập nhật & test hồi quy `BackupManager` (xác nhận giữ đủ cả `Original` và `Translated` sau chu trình Backup → Wipe → Restore).
  4. Đồng bộ `TTSForegroundService` và chạy kiểm thử hồi quy toàn tuyến TTS (foreground, background chuyển chương đọc từ `.txt.gz`, đổi phiên bản giữa chương → dừng sạch, ducking không lặp câu, nút tai nghe, xuất WAV/M4A/M4B, giọng Google TTS tiếng Việt + Sherpa `vais1000`).
  5. Smoke test end-to-end 7 tiêu chí MVP trên thiết bị thật (`UNKNOWN / NEED VERIFICATION`: độ trễ giải nén `.txt.gz` và hành vi Doze/OEM kill khi nghe nền trên thiết bị thật).
- **Acceptance Criteria (Go/No-Go cho MVP):**
  - 100% unit test + integration test pass; 0 crash khi nâng cấp từ DB v31.
  - Đối chiếu SHA-256 migration khớp 100%; không có bản dịch nào bị gán nhầm làm `Original`.
  - Backup & Restore bảo toàn đầy đủ cả `Original` và `Translated`.
  - 7/7 mục tiêu MVP chạy ổn định trên thiết bị thật.

---

## 5. Điểm bắt đầu tiếp theo

Kế hoạch đã khóa xong 5 quyết định kiến trúc và các ranh giới M0–M5. Bước tiếp theo theo đúng quy trình là **chỉ giao triển khai Milestone M0** (M0a bắt buộc + M0b phụ trợ), sau đó kiểm tra diff và test rồi mới duyệt sang M1.
