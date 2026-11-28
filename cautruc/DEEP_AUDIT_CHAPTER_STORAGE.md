# DEEP AUDIT 1: CHAPTER STORAGE VÀ MULTI-VERSION (NOVELFORGE v2.12.0)

- **Phạm vi:** Truy vết đến từng file, class, function và số dòng trong codebase `AbhinavXT/NovelForge` v2.12.0 (Room DB v31, `exportSchema = false`, không dùng `fallbackToDestructiveMigration()`).
- **Quy ước phân loại bằng chứng:**
  - **[Đã xác minh trong code]**: Đọc trực tiếp từ mã nguồn.
  - **[Suy luận kỹ thuật]**: Phân tích tác động kiến trúc từ mã nguồn đã xác minh.
  - **[Chưa xác minh]**: Hành vi runtime trên thiết bị thật / dữ liệu cực lớn chưa đo benchmark thực tế.
- **Ràng buộc:** Không thiết kế schema cuối cùng, không sửa code, không viết migration.

---

## 1. Bản đồ phụ thuộc đầy đủ vào `chapters.content` và `chapters.title`

### 1.1. Entity & DAO — **[Đã xác minh trong code]**
- `app/src/main/java/com/abhinavxt/novelforge/data/database/Entities.kt`
  - `ChapterEntity` (L112–L122, bảng `chapters`, index `novelId`): chứa `id` (PK), `novelId`, `number`, `title`, `url`, `isDownloaded`, `content: String?`, `downloadedAt: Long?`.
- `app/src/main/java/com/abhinavxt/novelforge/data/database/Daos.kt`:
  - `NovelDao.getAllChaptersOnce()` (L46–L47): `SELECT * FROM chapters` (dùng cho Backup).
  - `NovelDao.insertChapterReplace()` (L52–L53): `REPLACE` toàn bộ dòng `chapters`.
  - `ChapterDao.getDownloadedLengths()` (L291–L296): tính `SUM(LENGTH(content))` để ước lượng thời gian đọc còn lại.
  - `ChapterDao.getStoredTexts()` (L300–L301): đọc hàng loạt `(number, content)` trong khoảng chương (dùng cho `Recap`, `ReaderAssistant`, `RoomSyncStore.backfillFingerprints`).
  - `ChapterDao.getChaptersForNovel()` / `getChaptersForNovelOnce()` (L303–L307, L359–L363): projection `ChapterListItem` (lấy `title`, bỏ `content` để tránh vượt giới hạn `CursorWindow` 2 MB).
  - `ChapterDao.getChapterById()` (L309–L310): `SELECT * FROM chapters`.
  - `ChapterDao.insertChapter()` / `insertChapters()` (L323–L327): `OnConflictStrategy.REPLACE` (**ghi đè `content` nếu trùng ID**).
  - `ChapterDao.insertChaptersIfAbsent()` (L330–L331): `IGNORE` (giữ nguyên `content` đã có).
  - `ChapterDao.markChapterDownloaded()` (L333–L334) & `updateDownloadStatus()` (L342–L348): ghi `content` và `isDownloaded = 1`.
  - `ChapterDao.deleteAllDownloadsForNovel()` (L353–L354) & `deleteDownload()` (L356–L357): đặt `isDownloaded = 0, content = NULL, downloadedAt = NULL`.
  - `ChapterDao.getDownloadAggregates()` (L378–L387): `SUM(LENGTH(content))` để thống kê dung lượng tải.
  - `ChapterDao.searchChapterContent()` (L410–L426): `JOIN chapters_fts` trên `rowid`, trả `c.id, c.novelId, c.number, c.title, c.url`.
  - `CodexDao.getMentions()` (L485–L503) & `getMentionChapterNumbers()` (L508–L520): `JOIN chapters_fts` với `chapters c` trên `rowid`.
  - `TranslationDao.getStoredChapterIds()` (L1011–L1012), `getContent()` (L1014–L1015), `getTitle()` (L1017–L1018), `setTitle()` (L1020–L1021), `setContent()` (L1024–L1025).

### 1.2. Repository & tất cả tầng tiêu thụ — **[Đã xác minh trong code]**
| Thành phần | File & Function | Đọc / Ghi gì trên `chapters` |
|---|---|---|
| **Reader tải chương** | `NovelRepository.getChapterContent()` (L900–L916) → `ReaderViewModel.loadChapter()` (L530–L657) & `requestStitchNext()` (L1063–L1123) | Đọc `chapters.content` → qua `readable()` dịch nếu bật → `ParagraphSplitter.split()` → load formatting → `statsTracker.startSession()`. |
| **Prefetcher RAM** | `ChapterPrefetcher.prefetchAround()` (L80–L136) | Cache LRU 5 chương (`chapterId -> String`), chỉ cache text thô từ mạng khi `!isChapterDownloaded`. |
| **Download Offline** | `DownloadManager.kt`: `DownloadQueue.attempt()` (L132–L144), `ReadChapterCleanup.clean()` (L188–L203) | Ghi qua `markChapterDownloaded()`; xóa nội dung chương đã đọc qua `deleteDownload()` (nhưng bỏ qua nếu có `chapter_originals` / highlight / bookmark). |
| **Translation** | `TranslationManager.translateChapter()` (L63–L92), `restoreBook()` (L106–L117) | Ghi đè trực tiếp `chapters.content` (`setContent`, bật `isDownloaded = 1`) và `chapters.title` (`setTitle`). |
| **TTS nền** | `TTSManager.advanceToNextChapter()` (L792–L835) | Đọc trực tiếp `repo.getDownloadedChapterContent(it.id)` (L808) và `next.title` — **không đi qua `TranslationManager`**. |
| **Character Codex** | `CodexEngine.scan()` (L55–L142), `CodexViewModel.resolveParagraphIndex()` (L226–L230), `CodexGraphViewModel.resolveParagraphIndex()` (L233–L242) | Đọc trực tiếp `repo.getDownloadedChapterContent(chapter.id)` → `ParagraphSplitter.split()`. |
| **AI ReaderAssistant & Recap** | `ReaderAssistant.storySoFar()` (L36–L44), `askAboutCharacter()` (L46–L63), `NovelRepository.buildRecap()` (L646–L668) | Đọc trực tiếp `chapterDao.getStoredTexts()` → `ParagraphSplitter.split()`. |
| **Full-text Search** | `TextSearchViewModel.observeQuery()` (L76–L104), `resolveParagraphIndex()` (L135–L143) | Tìm qua `chapters_fts`, nhảy đoạn bằng `getDownloadedChapterContent()`. |
| **Novel Detail & Audio Export** | `NovelDetailViewModel.loadOnlineNovel()` (L200–L206), `refreshChapterTitles()` (L280–L288), `export*Audio()` (L501–L661), `calculateEstimatedTime()` (L680–L719) | Overlay tiêu đề dịch từ `chapter_originals`; đọc `getChapterContent()` + `chapter.title` cho `AudioExporter`; ước lượng thời gian từ `LENGTH(content)`. |
| **EPUB / Web Importer & Update Worker** | `EpubImporter.kt` (L305–L322), `Webpageimporter.kt` (L99–L113), `Updatecheckerworker.kt` (L87–L126) | Ghi `ChapterEntity` mới (và auto-download gọi `markChapterDownloaded`). |
| **EPUB Export** | `EpubExporter.exportAndShare()` (L48–L142) | Đọc `getChaptersOnce()` (`title`) + `getDownloadedChapterContent()` (`content`) từng chương. |
| **WebDAV Sync Fingerprint** | `RoomSyncStore.backfillFingerprints()` (L583–L592) | Đọc `chapters.getStoredTexts()` để tính `LocalBookArchive.fingerprint()`. |
| **Migrate Source** | `NovelRepository.migrateNovel()` (L723–L795) | Xóa `chapters` cũ, chèn `chapters` mới (`content = null`) — **lỗi hiện có: không xóa `chapter_originals` cũ**. |

---

## 2. Truy vết `chapter_originals` và `translatedHash`

### Đã xác minh trong code
- **Entity (`Entities.kt` L486–L498):** `ChapterOriginalEntity(chapterId [PK], novelId [indexed], original, translatedHash: Int, engine: String, translatedAt: Long, originalTitle: String?)`.
- **Cơ chế hoạt động (`TranslationManager.kt` L54–L117):**
  - Khi dịch xong: `dao.setContent(chapterId, translated)` ghi đè `chapters.content`; `dao.setTitle(chapterId, translatedTitle)` ghi đè `chapters.title`; lưu bản gốc + `translatedHash = translated.hashCode()` (32-bit Kotlin `String.hashCode()`) vào `chapter_originals`.
  - Kiểm tra đã dịch: `isTranslated(chapterId, content)` (L54–L55) so sánh `dao.getOriginal(chapterId)?.translatedHash == content.hashCode()`.
  - Khôi phục: `restoreBook(novelId)` (L106–L117) chỉ hoàn trả `original` / `originalTitle` nếu `dao.getContent(id)?.hashCode() == original.translatedHash`, sau đó luôn xóa dòng `chapter_originals`.
- **Các nơi khác đọc `chapter_originals`:**
  - `NovelRepository.getChapterFormatting()` (L140–L144): nếu `content.hashCode() == original.translatedHash` → trả về `null` (tắt toàn bộ EPUB formatting).
  - `DownloadManager.kt` → `ReadChapterCleanup.clean()` (L196): kiểm tra `translationDao.hasOriginal(chapterId)` (**chỉ kiểm tra tồn tại dòng, không kiểm tra `translatedHash`**).
  - `NovelRepository.removeRowsFromLibrary()` (L181–L182): xóa `chapter_originals` khi xóa truyện.
  - `BackupManager.kt` (L369–L371, L573–L585): sao lưu và khôi phục `chapter_originals` (chỉ khi `includeDownloads == true`).

### Suy luận kỹ thuật
- Vì `chapterId` là khóa chính duy nhất của `chapter_originals`, kiến trúc hiện tại là **mô hình 1-1 nhị phân** (tối đa 1 bản gốc + 1 bản dịch đang đè trong `chapters.content`).
- Không thể lưu song song: (a) Bản gốc tiếng Trung, (b) Bản dịch Trung→Việt, (c) Bản biên tập lại theo thể loại, (d) Kịch bản phân vai TTS. Nếu ghi đè bản biên tập lên `chapters.content`, `translatedHash` lập tức sai lệch và coi như chương "chưa dịch".

---

## 3. Truy vết `chapters_fts`, `HighlightEntity`, `ChapterFormattingEntity`

### 3.1. `chapters_fts` — **[Đã xác minh trong code]**
- `Entities.kt` (L351–L355): `@Fts4(contentEntity = ChapterEntity::class)` — bảng ảo external-content gắn chặt theo `chapters.rowid`.
- `AppDatabase.kt` (L245–L256): tạo trigger tự động đồng bộ `AFTER INSERT/UPDATE/DELETE` từ `chapters`.
- `DatabaseCompactor.kt` (L70): chạy cứng `INSERT INTO chapters_fts(chapters_fts) VALUES('optimize')`.
- **Hệ quả ([Suy luận kỹ thuật]):** `chapters_fts` chỉ lập chỉ mục đúng chuỗi đang nằm trong `chapters.content`. Nếu giữ `chapters.content` làm "bản chiếu đang hoạt động" (active projection), toàn bộ tìm kiếm và Codex FTS vẫn chạy không cần sửa; nếu bỏ `chapters.content`, phải viết lại toàn bộ FTS4 + trigger + 3 câu query FTS + `DatabaseCompactor`.

### 3.2. `HighlightEntity` offsets — **[Đã xác minh trong code]**
- `Entities.kt` (L242–L271): lưu `(chapterId, paragraphIndex, startOffset, endOffset, selectedText, note, color)` — **không có `versionId` hay hash nội dung**.
- Tạo highlight (`ReaderContent.kt` L1024–L1031): tìm `paragraph.indexOf(selectedText)`, ánh xạ ngược qua `TextReplacements.Mapped.toOriginal()` để ra offset ký tự trong `ParagraphSplitter.split(chapters.content)[paragraphIndex]`.
- Hiển thị (`ReaderContent.kt` L1310–L1331): cắt `[startOffset, endOffset)` trên `stored` (clamp vào `0..stored.length`) và tô màu — **không kiểm tra chuỗi tại `[startOffset, endOffset)` có khớp `selectedText` hay không**.
- Đồng bộ WebDAV (`RoomSyncStore.kt` L169–L196, L330–L337, L470–L493): dùng chính `(bookKey, chapterNumber, paragraphIndex, startOffset, endOffset)` làm **khóa định danh bản ghi sync**.
- `Pagedreadercontent.kt`: hiện **chưa vẽ highlight**.
- `BackupManager.kt`: hiện **bỏ sót không sao lưu `highlights`** (dù `NovelRepository` đã có hàm `getAllHighlightsForBackup()` ở L502).
- **Hệ quả ([Suy luận kỹ thuật]):** Khi chuyển giữa Bản gốc ↔ Bản dịch ↔ Bản biên tập, highlight nếu không gắn `versionId` (hoặc không kiểm tra khớp `selectedText`) sẽ tô sai chữ vô nghĩa. Việc thay đổi khóa sync của highlight cũng cần tương thích ngược với thiết bị cũ.

### 3.3. `ChapterFormattingEntity` offsets — **[Đã xác minh trong code]**
- `Entities.kt` (L416–L422): khóa chính `chapterId`, lưu JSON `ChapterFormatting` (`EpubFormatting.kt` L13–L40):
  - `StyleSpan(paragraph, start, end, style)` & `Footnote(paragraph, start, end, text)`: phụ thuộc tuyệt đối vào offset ký tự của văn bản EPUB gốc.
  - `BlockMark(paragraph, style)` & `ChapterImage(beforeParagraph, path, alt)`: phụ thuộc vào chỉ số đoạn (`paragraphIndex`), ảnh lưu tại `filesDir/book_images/<novelId>/`.
- `NovelRepository.getChapterFormatting()` (L140–L144): tắt sạch toàn bộ formatting (gồm cả ảnh và heading) ngay khi phát hiện chương đã dịch.
- **Hệ quả ([Suy luận kỹ thuật]):** `StyleSpan`/`Footnote` chỉ hợp lệ với phiên bản `ORIGINAL` (EPUB gốc). Với bản dịch/biên tập giữ nguyên số đoạn 1:1, về lý thuyết vẫn có thể giữ lại `ChapterImage` và `BlockMark`, nhưng nếu AI biên tập gộp/tách đoạn thì cả `beforeParagraph` cũng lệch.

---

## 4. Truy vết `LocalBookArchive`, `BackupManager` và Exporters

### 4.1. `LocalBookArchive.kt` — **[Đã xác minh trong code]**
- `archive(novelId)` (L93–L142): parse lại file EPUB/TXT gốc, kiểm tra `matchingChars()` (L110–L124) đòi hỏi **mọi chương trong `chapters.content` phải giống hệt từng ký tự** với file nguồn. Nếu bất kỳ chương nào đã bị `TranslationManager` ghi đè `chapters.content` → trả `ArchiveResult.FileChanged` và **từ chối archive**.
- `restore(novelId, ...)` (L153–L243): kiểm tra `novel.textFingerprint` rồi ghi đè lại `chapters.content` bằng `markChapterDownloaded()` → **âm thầm vô hiệu hóa bản dịch** (lệch `translatedHash`), bỏ lại dòng `chapter_originals` mồ côi, và không hoàn trả `chapters.title` gốc.
- `RoomSyncStore.backfillFingerprints()` (L583–L592): tính `fingerprint` từ `chapters.getStoredTexts()` — nếu truyện đã dịch in-place thì tính sai fingerprint của bản gốc, làm lệch nhận diện sách giữa các thiết bị.

### 4.2. `BackupManager.kt` — **[Đã xác minh trong code]**
- `createBackup()` (L232–L399): tải toàn bộ `SELECT * FROM chapters` + `chapter_originals` vào RAM và serialize 1 chuỗi JSON duy nhất (`BACKUP_VERSION = 2`). Không sao lưu `highlights`, `chapter_formatting`, `book_toc`, `categories`, `codex`.
- **[Chưa xác minh]:** Ngưỡng dung lượng thực tế (số chương / MB) gây `OutOfMemoryError` trên các máy RAM 4–6 GB khi lưu nhiều phiên bản nội dung chương.

### 4.3. Exporters — **[Đã xác minh trong code]**
- `EpubExporter.kt` (L48–L142): xuất đúng nội dung/tiêu đề đang nằm trong `chapters.content` / `chapters.title` (không có chọn phiên bản).
- `AnnotationExporter.kt` (L31–L138): chỉ đọc `HighlightEntity` và `BookmarkEntity` (không đụng `chapters.content`).
- `AudioExporter.kt` + `NovelDetailViewModel.kt` (L501–L661): đọc `repository.getChapterContent()` + `chapter.title`. **Điểm nhạy cảm:** `AudioExporter.isChapterExported()` (L196) và `getExportedChapterIds()` (L224) nhận diện file đã xuất theo `<sanitizedChapterTitle>_<sanitizedVoiceName>.{wav,m4a}`. Nếu đổi phiên bản làm thay đổi `chapter.title`, app sẽ mất dấu file audio đã xuất trước đó.

---

## 5. Đánh giá phương án bổ sung `chapter_versions` & Chiến lược Migration an toàn

### 5.1. So sánh 2 hướng tiếp cận — **[Suy luận kỹ thuật]**

| Tiêu chí | Hướng A: `chapter_versions` song song + giữ `chapters.content` làm Active Projection | Hướng B: Xóa cột `chapters.content`, đọc 100% từ `chapter_versions` |
|---|---|---|
| **Mức độ phá vỡ Reader hiện tại** | **Rất thấp.** Toàn bộ ~25 luồng đọc (`ReaderViewModel`, `CodexEngine`, `ReaderAssistant`, `Recap`, `TTSManager`, `EpubExporter`, `TextSearch`, `DownloadAggregates`) tiếp tục chạy ngay. | **Rất cao.** Phải sửa toàn bộ DAO, `ChapterEntity`, `ChapterFtsEntity`, `DatabaseCompactor`, `BackupManager`, `LocalBookArchive`, `RoomSyncStore`, `EpubImporter`, `UpdateCheckerWorker`. |
| **FTS4 (`chapters_fts`)** | Tự động đồng bộ theo phiên bản đang kích hoạt nhờ trigger Room hiện có. | Phải xây lại FTS4 + trigger thủ công + lọc bản ghi trùng lặp nếu nhiều version. |
| **Dung lượng lưu trữ** | Nếu chương chỉ có 1 bản (chưa dịch/biên tập) thì **không nhân đôi** (lưu ngầm trong `chapters.content`, chỉ tạo bản ghi `chapter_versions` khi có từ 2 bản trở lên). Nếu chương có bản dịch/biên tập: bản đang hiển thị bị nhân đôi (hoặc chỉ giữ bản không hoạt động trong `chapter_versions`). | 1× dung lượng mỗi phiên bản (không trùng bản active). |
| **Rủi ro lệch dữ liệu (drift)** | Trung bình: mọi nơi ghi (`DownloadQueue`, `TranslationManager`, `LocalBookArchive`, `EpubImporter`, `BackupManager`) bắt buộc phải đi qua 1 cổng ghi tập trung trong transaction. | Thấp (1 nguồn sự thật duy nhất). |
| **Tương thích `LocalBookArchive` & Sync** | Giải quyết dứt điểm lỗi archive/fingerprint khi cho `LocalBookArchive` và `RoomSyncStore` luôn đọc phiên bản `ORIGINAL`. | Tương tự. |
| **Độ an toàn Migration & Rollback** | **Cực cao:** chỉ thêm bảng/cột (additive), không sửa bảng `chapters` cũ. | **Rủi ro cao:** SQLite phải rebuild bảng `chapters` kèm FTS4 — tốn gấp đôi dung lượng trống khi migrate. |

### 5.2. Chiến lược Migration an toàn có Rollback — **[Suy luận kỹ thuật]**
1. **Migration chỉ thêm mới (Additive-only):** Thêm bảng `chapter_versions` mới ở bước migration kế tiếp mà **không xóa `chapters.content` và không đụng `chapters_fts`**.
2. **Không copy hàng loạt `chapters.content` trong `Migration.migrate()`:** Tránh ANR / `SQLITE_FULL` với thư viện hàng trăm MB. Quy ước: chương nào chưa có dòng trong `chapter_versions` thì `chapters.content` hiện tại chính là phiên bản `ORIGINAL` ngầm định; chỉ materialize vào `chapter_versions` theo kiểu lazy khi phát sinh phiên bản thứ 2 (dịch / biên tập / kịch bản TTS), hoặc chỉ migrate các dòng vốn đã nhỏ từ `chapter_originals`.
3. **Gom toàn bộ điểm ghi về 1 cổng duy nhất (`ChapterContentStore` / `ChapterVersionManager`)** chạy trong `database.withTransaction`: mọi cập nhật đều đồng bộ nguyên tử giữa `chapter_versions` và projection `chapters.content`/`chapters.title`.
4. **Khả năng Rollback:** Vì `chapters.content`, `chapters.title` và `chapters_fts` luôn giữ nguyên bản active hợp lệ, nếu cần rollback code về bản cũ thì toàn bộ thư viện vẫn đọc và tìm kiếm bình thường mà không mất dữ liệu (chỉ bỏ qua bảng mới).
5. **Tách biệt `LocalBookArchive` & `RoomSyncStore`:** Luôn kiểm tra `matchingChars()` / `fingerprint()` trên phiên bản `ORIGINAL`, nhờ đó archive/restore file local không phá bản dịch/biên tập AI trả phí.

---

## 6. Các quyết định kiến trúc cần chủ dự án lựa chọn

1. **Mô hình lưu trữ:** Chọn **Hướng A** (`chapter_versions` song song + giữ `chapters.content` làm active projection, lưu lazy để không nhân đôi chương chưa có AI) hay **Hướng B** (bỏ hẳn `chapters.content`, chuẩn hóa hoàn toàn)?
2. **Phạm vi các loại phiên bản:** Mỗi chương cần hỗ trợ đồng thời những loại nào (`ORIGINAL`, `TRANSLATED`, `REWRITTEN`, `TTS_SCRIPT`)? Có cho phép lưu nhiều bản dịch/biên tập khác nhau cho cùng 1 chương (theo model/prompt/thể loại khác nhau) hay mỗi loại chỉ giữ 1 bản mới nhất?
3. **Cấp độ chọn phiên bản đang đọc:** Chọn phiên bản mặc định theo **từng cuốn truyện** (ví dụ: ưu tiên `REWRITTEN` → fallback `TRANSLATED` → fallback `ORIGINAL`) kèm ghi đè theo từng chương, hay chỉ chọn từng chương?
4. **Hành vi FTS & Codex:** `chapters_fts` và `Codex` chỉ lập chỉ mục **phiên bản đang hiển thị** (đơn giản, khớp vị trí nhảy đoạn) hay tìm kiếm trên **mọi phiên bản**?
5. **Highlight & Formatting theo phiên bản:**
   - `HighlightEntity` nên gắn chặt theo `versionId` (chỉ tô màu khi xem đúng phiên bản đó) hay hiển thị chéo phiên bản kèm kiểm tra khớp `selectedText`?
   - Với EPUB đã dịch/biên tập, giữ nguyên cơ chế tắt toàn bộ `ChapterFormatting`, hay giữ lại ảnh (`ChapterImage`) & tiêu đề (`BlockMark`) khi số đoạn khớp 1:1?
6. **Chính sách Archive, Delete-after-reading & Audio Export:**
   - Khi archive sách local, chỉ xóa bản `ORIGINAL` (giữ lại bản dịch/biên tập AI) hay xóa hết?
   - Khi đổi phiên bản làm đổi `chapter.title`, có tách tên file xuất của `AudioExporter` khỏi `chapter.title` (đổi sang định danh theo `chapterId`/`number` + `version`) để tránh mất dấu file đã xuất không?
7. **Giới hạn dung lượng SQLite (`DatabaseCompactor` 256 MB) & Backup:** Với truyện Trung dài 2.000–5.000 chương lưu 3–4 phiên bản, có chấp nhận phình SQLite hay sẽ tách nội dung văn bản lớn / backup sang file nén streaming (ZIP/GZIP) trên disk?
