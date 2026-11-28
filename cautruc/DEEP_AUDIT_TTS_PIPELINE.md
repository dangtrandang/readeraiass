# DEEP AUDIT 2: TTS PIPELINE (NOVELFORGE v2.12.0)

- **Phạm vi:** Truy vết toàn tuyến từ `ReaderScreen` / `ReaderContent` / `ReaderTtsPanel` / `ReaderViewModel` → `TTSManager` → `TTSEngine` (`GoogleTTSEngine` / `SherpaOnnxEngine`) → `AudioTrack` / `MediaSession` → `TTSForegroundService` → `AudioFocusHelper`.
- **Quy ước phân loại bằng chứng:**
  - **[Đã xác minh trong code]**: Đọc trực tiếp từ mã nguồn.
  - **[Suy luận kỹ thuật]**: Phân tích tác động kiến trúc từ mã nguồn đã xác minh.
  - **[Chưa xác minh]**: Hành vi runtime trên các thiết bị/OEM Android cụ thể hoặc độ trễ mạng thực tế tới Docker VPS.
- **Ràng buộc:** Không sửa code, không refactor, không tạo schema chính thức.

---

## 1. Chuỗi gọi End-to-End — **[Đã xác minh trong code]**

```
ReaderScreen.kt (L118–L122, L183–L228)
  ├─ LaunchedEffect(nowPlaying) [L184–L192] → viewModel.goToChapter(playing.chapterId, playing.chapterUrl)
  ├─ LaunchedEffect(uiState) [L198–L228] → ttsManager.autoContinueIfNeeded(text = state.chapter.content, ...)
  └─ ReaderContent.kt [L148]
        ├─ BookmarkableParagraph [L963–L1039, L1226–L1359]
        │    ├─ Auto-scroll LaunchedEffect(currentTTSParagraph, ttsState) [L450–L460]
        │    └─ Highlight câu bằng sentenceRange(stored, ttsSentence) + shown.rangeToDisplay() [L1290–L1321]
        └─ TTSControlsPanel (ReaderTtsPanel.kt:79, gọi tại ReaderContent.kt:1135–L1159)
              └─ Play [L306–L328] → ttsManager.speakText(text = activeSegment.content, ...)
                    ▼
TTSManager.kt (singleton trong NovelReaderApplication.kt:111, L210–L212)
  ├─ speakText() [L517–L599]
  │    ├─ stopPlaybackOnly() [L542, L910–L928]
  │    ├─ parseTextIntoSegments(text, cast) [L499–L513] → Dialogue.pieces() [Dialogue.kt:31–L84]
  │    ├─ TTSForegroundService.start(...) [L591–L596]
  │    └─ speakCurrentSentence() [L598, L636–L705]
  │          ├─ spokenText(segment.text) [L164–L167]: TextReplacementManager → PronunciationManager
  │          ├─ Ép kiểu gán giọng theo từng engine [L654–L665]
  │          └─ activeEngine.speak(...) [L667–L704]
  │                ├─ onStart [L673–L696] → _state = PLAYING, updateNotification(), pregenerateNextSentences() [L712–L728]
  │                └─ onDone  [L697–L699] → onUtteranceDone() [L730–L774] → persistProgress() → pauseRunnable / câu tiếp / advanceToNextChapter() [L792–L835]
  ▼
TTSEngine.kt [L14–L82]
  ├─ GoogleTTSEngine.kt [L20–L485] → android.speech.tts.TextToSpeech.speak(..., QUEUE_FLUSH) [L124]
  └─ SherpaOnnxEngine.kt [L44–L791] → audioCache.remove() / OfflineTts.generate() [L388–L400] → AudioTrack (MODE_STREAM, PCM_16BIT MONO) [L699–L790]
  ▼
Ttsforegroundservice.kt [L33–L594] (foregroundServiceType="mediaPlayback")
  ├─ setupMediaSession() [L397–L480] + setupAudioFocus() [L283–L290] + acquireWakeLock() [L256–L269]
  └─ AudioFocusHelper (data/tts/Audiofocushelper.kt:57–L230)
```

---

## 2. TTS lấy nội dung từ đâu? Có thể nhận nội dung độc lập / bản biên tập không?

### 2.1. Cơ chế lai 2 nguồn — **[Đã xác minh trong code]**
1. **Bắt đầu thủ công & fallback tải mạng (UI đẩy vào):**
   - `ReaderContent.kt` (L1135–L1159) truyền `activeSegment.content` vào `TTSControlsPanel` → `ReaderTtsPanel.kt` (L312–L325) gọi `ttsManager.speakText(text = chapterContent, ...)`.
   - `TTSManager.speakText()` (L517–L599) nhận chuỗi `text: String` bất kỳ và **không tự đọc `chapters.content`**.
   - Lưu ý nhỏ: `ReaderTtsPanel.kt` (L312) không truyền `chapterUrl` (để mặc định `null` → `session.chapterUrl = ""`).
2. **Tự động chuyển chương khi chạy nền (TTS tự kéo từ Room):**
   - `TTSManager.advanceToNextChapter()` (L792–L835) gọi `repo.getChaptersOnce(current.novelId)` (L802) rồi đọc trực tiếp **`repo.getDownloadedChapterContent(it.id)`** (L808 → `NovelRepository.kt:1081–1083` → `chapterDao.getChapterById(chapterId)?.content`).
   - Nếu chương tiếp chưa tải xuống, `handOffToUi()` (L842–L854) bật `_shouldAutoContinue = true` và gọi `onChapterComplete` để `ReaderScreen` tải online rồi gọi `ttsManager.autoContinueIfNeeded(text = state.chapter.content, ...)` (`ReaderScreen.kt:198–L228`).

### 2.2. Có phát được bản đã biên tập mà KHÔNG ghi đè `chapters.content` không?
- **Với 1 chương đang mở ở foreground:** **[Đã xác minh trong code]** **CÓ.** `speakText()` nhận bất kỳ chuỗi `text` nào; tô sáng câu trên `ReaderContent.kt` (L1290–L1321) vẫn khớp hoàn toàn miễn là chuỗi đưa vào `speakText()` trùng khớp chuỗi `ReaderSegment.paragraphs` đang hiển thị (vì `ParagraphSplitter.split()` và `Dialogue.pieces()` dùng cùng quy tắc tách `\n\n+|\n` và `(?<=[.!?])\s+`). `TextReplacementManager` + `PronunciationManager` chạy trong bộ nhớ tại `TTSManager.spokenText()` (L164–L167), không sửa DB.
- **Với chuyển chương nền (`advanceToNextChapter()`):** **[Đã xác minh trong code — Rào cản cứng]** **KHÔNG.** `TTSManager.kt:808` đọc cứng `chapterDao.getChapterById()?.content` và `PlaybackSession` (`TTSManager.kt:221–226`) không có trường `versionId` / `ContentResolver`.
  - **[Suy luận kỹ thuật]:** Nếu bản biên tập nằm ở bảng riêng (không ghi đè `chapters.content`), khi chạy hết chương N ở nền, `advanceToNextChapter()` sẽ âm thầm đọc bản thô `chapters.content` của chương N+1, trong khi `ReaderScreen` có thể đang hiển thị bản biên tập → lệch hoàn toàn highlight và vị trí đọc.
- **Chế độ Paged (`Pagedreadercontent.kt`):** **[Đã xác minh trong code]** Hoàn toàn chưa hỗ trợ highlight TTS, chưa tự lật trang theo TTS, và `ReaderContent.kt:1148–1151` luôn truyền `startFromParagraph = 0` ở chế độ paged.

---

## 3. Lưu/Khôi phục vị trí phát và xử lý Queue khi đổi chương hoặc đổi phiên bản

### 3.1. Cơ chế theo dõi & lưu vị trí — **[Đã xác minh trong code]**
- `TTSManager` giữ `segments: List<TextSegment>` (L276), `currentIndex` (L277), và phát 3 `StateFlow` riêng biệt: `currentSentenceIndex` (L191), `currentParagraphIndex` (L194), `currentSentenceInParagraph` (L197) — lưu ý: `TTSState` (L27–L33) chỉ là enum `{ IDLE, PLAYING, PAUSED, LOADING, ERROR }`.
- Khi đọc xong mỗi đoạn (`onUtteranceDone`, L730–L740), `persistProgress(nextSegment.paragraphIndex)` (L864–L879) ghi tiến độ vào `ReadingProgressEntity.paragraphIndex` (chỉ mức đoạn, không có câu/offset/versionId) theo kiểu chỉ tiến tới (`saveReadingProgressForward`, `NovelRepository.kt:327–L341`).
- Khôi phục khi mở chương: `ReaderViewModel.loadChapter()` (L571–L586) lấy `progress.paragraphIndex.coerceIn(0, paragraphs.size - 1)` (*lỗi tiềm ẩn ở L580*: nếu `paragraphs` rỗng sẽ ném `IllegalArgumentException`).

### 3.2. Tác động khi đổi phiên bản nội dung giữa chương — **[Suy luận kỹ thuật]**
- Nếu đổi bản hiển thị mà **không** khởi động lại TTS: `TTSManager.segments` vẫn giữ văn bản & tọa độ bản cũ, `ReaderContent` vẽ bản mới → highlight sai đoạn/sai câu và `persistProgress()` ghi nhầm `paragraphIndex` bản cũ vào DB.
- Nếu khởi động lại bằng `speakText(newText, startFromParagraph = currentTTSParagraph)`: nếu bản mới có ít đoạn hơn (ví dụ AI biên tập gộp 50 đoạn thành 30 đoạn) và đang ở đoạn 40, `segments.indexOfFirst { it.paragraphIndex >= 40 }` trả `-1` → **`?: 0` nhảy ngược về đầu chương** (`TTSManager.kt:564`).

### 3.3. Hành vi Queue, Cache, Jobs & các bug hiện có — **[Đã xác minh trong code]**
- `speakText()` gọi `stopPlaybackOnly()` (`TTSManager.kt:910–L928`): hủy `pauseRunnable`, gọi `activeEngine.stop()` (hủy `synthesisJob`, giải phóng `AudioTrack`, hủy `pregenerateJob`, xóa sạch `SherpaOnnxEngine.audioCache` tối đa 5 mục), xóa `segments`, rồi gọi `TTSForegroundService.stop()` ngay trước `TTSForegroundService.start()`.
- **4 lỗi / điểm yếu thực tế phát hiện trong code:**
  1. **Lãng phí cache khi bấm Next/Prev (`TTSManager.kt:954, 969`):** `skipToNext()` / `skipToPrevious()` gọi `activeEngine.stop()` → gọi `clearCache()` (`SherpaOnnxEngine.kt:447`), **xóa sạch toàn bộ câu đã pre-generate trước đó** ngay cả khi chỉ chuyển sang câu kế tiếp đã nằm sẵn trong cache.
  2. **Race condition ở `advanceToNextChapter()` (`TTSManager.kt:799–L834`):** Chạy coroutine trên `managerScope` rồi `handler.post { speakText(...) }` **không có `Job` hủy hay generation token**. Nếu người dùng bấm `stop()` hoặc đổi chương/đổi bản trong lúc truy vấn DB đang chạy, callback cũ vẫn bắn và cướp quyền phát.
  3. **`stop()` không xóa `session` và `_nowPlaying` (`TTSManager.kt:930–L949`):** Chỉ `stopPlaybackOnly()` mới đặt `session = null` và `_nowPlaying.value = null`; bấm Stop hoàn toàn vẫn để lại `_nowPlaying` cũ.
  4. **Bật/tắt `TTSForegroundService` liên tục mỗi lần chuyển chương (`TTSManager.kt:927` → `L591`):** Phá hủy rồi tạo lại `MediaSession`, `AudioFocusHelper`, `WakeLock` tại mỗi ranh giới chương.
- **Lỗi `AudioFocusHelper` & `TTSForegroundService` cần vá trước khi mở rộng:**
  - `AudioFocusHelper` (`Audiofocushelper.kt:102–105, 145–148`): khi duck (`AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK`), gọi `ttsManager.setVolume(0.2f)` rồi `setVolume(1.0f)` → **lưu `0.2f`/`1.0f` đè lên âm lượng của user trong SharedPreferences** và **dừng/đọc lại câu hiện tại từ đầu** (do `TTSManager.setVolume()` ở L1035–L1043 gọi `activeEngine.stop(); speakCurrentSentence()`).
  - `TTSForegroundService` (`Ttsforegroundservice.kt:400–416`): `MediaSession.onPause()` không gọi `releaseWakeLock()`; `MediaSession.onPlay()` không gọi `acquireWakeLock()`; thao tác `pause()`/`resume()` từ UI (`ReaderTtsPanel.kt:309–310`) không cập nhật `TTSForegroundService` / `MediaSession` / `WakeLock`; `WakeLock` 2 giờ (`L256–269`) không được gia hạn khi nghe liên tục quá 2 giờ.

---

## 4. Khả năng nhận `SpeechSegment(speaker, emotion, voiceId, speed, pitch, pauseAfterMs)`

### Đã xác minh trong code
- `Dialogue.Piece` (`Dialogue.kt:14–24`): chỉ có `(text, paragraph, sentence, paragraphEnd, quoted, speaker)`. Bộ nhận diện `speaker` dùng 51 động từ tiếng Anh (`NameExtractor.SPEECH_VERBS`), không hỗ trợ tiếng Việt, không có `emotion` hay nhịp đọc.
- `TTSManager.TextSegment` (`TTSManager.kt:75–82`): `private data class` chỉ có `(text, paragraphIndex, sentenceIndexInParagraph, isParagraphEnd, voice)`.
- `TTSManager.speakCurrentSentence()` (`TTSManager.kt:653–672`): dùng `speed`/`pitch`/`volume` toàn cục từ `_settings.value`; gán giọng bằng cách ép kiểu cứng `when (activeEngine)` gọi `SherpaOnnxEngine.setSpeakerId()`/`setCastModel()` hoặc `GoogleTTSEngine.useVoiceForNextUtterance()` **trước** khi gọi `speak()`.
- `TTSManager.onUtteranceDone()` (`TTSManager.kt:743–751`): khoảng nghỉ chỉ phụ thuộc `isParagraphEnd` / cùng câu hay không — không có `pauseAfterMs` riêng từng segment.
- `TTSEngine.speak()` (`TTSEngine.kt:50–59`): chữ ký chỉ có `(text, utteranceId, speed, pitch, volume, onStart, onDone, onError)` — **không có `voiceId`, `speaker`, `emotion`/`style`/`instruct`**. `SherpaOnnxEngine` bỏ qua hoàn toàn `pitch`.

### Suy luận kỹ thuật
Để hỗ trợ kịch bản TTS giàu cảm xúc & phân vai (do AI sinh ra hoặc từ parser tiếng Việt), cần:
1. Nâng `private data class TextSegment` thành model công khai `SpeechSegment` (giữ `paragraphIndex`, `sentenceIndexInParagraph`, `isParagraphEnd` cho highlight/progress; bổ sung `speaker`, `emotion`, `voiceId`, `speedMultiplier`, `pitchMultiplier`, `pauseAfterMs`).
2. Thêm entry point `TTSManager.speakSegments(segments: List<SpeechSegment>, ...)` bên cạnh `speakText()` (để `speakText()` trở thành adapter gọi `Dialogue.pieces()` → `speakSegments()`).
3. Đưa `voiceId` và `emotion` (cùng hiệu chỉnh `speed`/`pitch`) vào tham số `SpeechRequest` của `TTSEngine.speak()`, xóa bỏ cơ chế mutate trạng thái giọng bên ngoài hàm `speak()`, và đưa `(voiceId, emotion, speed, pitch)` vào khóa cache pre-generation.

---

## 5. Các Interface & Class cần thay đổi cho Remote TTS (Docker VPS / API ngoài)

### Đã xác minh trong code + Suy luận kỹ thuật
1. **`TTSEngine` (`data/tts/TTSEngine.kt`)**:
   - Đổi/mở rộng `speak(...)` nhận `SpeechRequest(text, utteranceId, voiceId, emotion, speed, pitch, volume)`.
   - Tổng quát hóa **look-ahead prefetch** lên interface (`pregenerateBatchAsync(requests)` + `getLookAheadCount()`), bỏ ép kiểu cứng `activeEngine as? SherpaOnnxEngine` ở `TTSManager.kt:713`. (Với Remote TTS, prefetch 2–4 câu trước là bắt buộc để không bị khựng chờ mạng giữa các câu.)
   - Thêm `suspend fun synthesizePcm(request: SpeechRequest): SynthesizedAudio?` để `AudioExporter` dùng chung qua đa hình thay vì hardcode `useSherpa`/`useGoogle` (`AudioExporter.kt:277–292`).
   - Thêm `setLiveVolume(volume: Float)` (sửa bug ducking) và `stop(clearCache: Boolean)` (tránh xóa cache khi skip câu).
   - Bổ sung metadata năng lực (`supportsPitch`, `supportsEmotion`, `requiresNetwork`) và `suspend fun refreshVoices()`.
2. **`TTSManager` (`data/TTSManager.kt`)**:
   - Thay 2 biến cứng `googleEngine`/`sherpaEngine` (hardcode tại 8 chỗ: `init`, `switchEngine`, `refreshVoiceList`, `getAvailableEngines`, `castVoices`, `speakCurrentSentence`, `pregenerateNextSentences`, `shutdown`) bằng registry engine linh hoạt.
   - Bổ sung `ChapterContentResolver` (hoặc `versionId` trong `PlaybackSession`) cho `advanceToNextChapter()` + hủy `advanceJob` khi stop/đổi chương.
   - Tách `setDuckingMultiplier()` khỏi `setVolume()`; sửa `stop()` để xóa `session`/`_nowPlaying`.
3. **`VoiceCasting` (`data/tts/VoiceCasting.kt`)**:
   - Thêm `REMOTE_VOICE` vào `enum class CastKind` (`L18`) và `remoteKey()` (`L174–175`). `VoiceCast` đã lưu `voiceId` dưới dạng `String` nên tái sử dụng được ngay.
4. **`AudioExporter` (`data/tts/AudioExporter.kt`)**:
   - Chuyển sang gọi `TTSEngine.synthesizePcm()`, hỗ trợ nhận `List<SpeechSegment>`, và áp dụng `TextReplacementManager` + `PronunciationManager` (hiện đang bị thiếu ở `AudioExporter.kt:594–596`).
5. **`TTSForegroundService` (`data/Ttsforegroundservice.kt`) & `AudioFocusHelper`**:
   - Cho Service quan sát `ttsManager.state` trực tiếp để đồng bộ `MediaSession`, notification, `WakeLock` và `AudioFocus` từ mọi nguồn (UI, tai nghe, focus loss).
   - Sửa lỗi không gia hạn WakeLock 2 giờ, sửa lỗi stop/start service mỗi lần chuyển chương, và cân nhắc thêm `WifiLock` + trạng thái `PlaybackState.STATE_BUFFERING` cho `TTSState.LOADING` khi stream từ VPS.
6. **`GoogleTTSEngine` (`data/tts/GoogleTTSEngine.kt:77, 335`)**:
   - Bỏ hardcode `Locale.US` và bộ lọc `locale.language == "en"` để mở lại giọng Google/Android TTS tiếng Việt.

### Chưa xác minh
- Hiệu năng giải mã MP3/Opus streaming bằng `MediaCodec` so với nhận PCM/WAV trực tiếp trên các máy Android tầm trung khi chạy nền trong `TTSForegroundService`.
- Chính sách tiết kiệm pin (Doze mode / OEM aggressive kill) khi giữ kết nối HTTP dài tới Docker VPS.

---

## 6. Các quyết định kiến trúc cần chủ dự án lựa chọn

1. **Giao thức & định dạng audio từ Docker VPS TTS:** VPS sẽ trả về **WAV/PCM thô** (phát thẳng qua `AudioTrack`, độ trễ thấp nhất) hay **MP3/Opus nén** (tiết kiệm băng thông 4G/5G nhưng cần decoder `MediaCodec` hoặc chuyển sang Media3/ExoPlayer)? Dùng REST theo từng segment hay WebSocket/HTTP chunked streaming?
2. **Engine phát audio cho Remote TTS:** Giữ `AudioTrack` thuần (tái sử dụng mẫu `SherpaOnnxEngine`, kiểm soát `setVolume` trực tiếp) hay tích hợp **AndroidX Media3 / ExoPlayer** (xử lý sẵn buffer HTTP, giải mã MP3/Opus, MediaSession, AudioFocus)?
3. **Nguồn nội dung khi TTS chuyển chương nền:** Khi chương N+1 chưa có bản biên tập/kịch bản TTS, `advanceToNextChapter()` nên: (a) tự fallback về bản dịch/bản gốc, (b) tự kích hoạt AI biên tập on-the-fly rồi mới đọc, hay (c) tạm dừng báo người dùng?
4. **Hành vi khi đổi phiên bản nội dung giữa chương đang nghe:** (a) Dừng TTS, (b) Ánh xạ vị trí theo tỷ lệ đoạn `(currentPara / oldTotal) * newTotal` rồi đọc tiếp, hay (c) Lưu bảng ánh xạ đoạn khi AI biên tập?
5. **Lưu trữ `SpeechSegment` có cảm xúc/phân vai:** Có lưu bền vững kịch bản `SpeechSegment` theo từng chương trong DB/file (để phát nền và `AudioExporter` đều dùng lại được không cần gọi LLM lại), hay chỉ phân tích tức thời khi mở Reader?
6. **Chính sách mất mạng giữa chừng với Remote TTS:** Khi VPS mất kết nối (đi thang máy/hầm), tạm dừng ở `LOADING`/`ERROR` và tự retry, hay tự động fallback sang `SherpaOnnxEngine` (Piper tiếng Việt) / `GoogleTTSEngine`?
7. **Cache audio từ Remote TTS:** Chỉ đệm tạm trong RAM (như `audioCache` 5 câu hiện tại) hay lưu cache ra đĩa theo `(chapterId, versionId, segmentHash, voiceId, emotion, speed)` để nghe lại/tua lại không phải gọi VPS lại?
8. **Chế độ Paged:** Có cần bổ sung highlight + bắt đầu đúng đoạn cho TTS ở chế độ lật trang (`PagedReaderContent`) trong giai đoạn tới không?
