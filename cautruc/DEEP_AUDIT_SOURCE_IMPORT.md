# DEEP AUDIT 3: SOURCE PLUGIN VÀ URL IMPORT (NOVELFORGE v2.12.0)

- **Phạm vi:** Truy vết đầy đủ luồng Android Share Intent, `NovelUrlResolver`, `SourceManager`, `PluginManager`, `JsPlugin` / `JsPluginSource`, `OkHttpPluginHttp`, `CloudflareInterceptor`, `ReaderText`, khả năng nhập URL chương và khả năng bổ sung `biquge.tw` qua JS plugin.
- **Quy ước phân loại bằng chứng:**
  - **[Đã xác minh trong code]**: Đọc trực tiếp từ mã nguồn.
  - **[Suy luận kỹ thuật]**: Phân tích tác động kiến trúc từ mã nguồn đã xác minh.
  - **[Chưa xác minh]**: Hành vi thực tế tại thời điểm hiện tại của website `biquge.tw` (HTML, charset header, loại WAF/Cloudflare, cơ chế phân trang live).
- **Ràng buộc:** Không sửa code, không refactor, không tạo schema chính thức.

---

## 1. Luồng tiếp nhận URL từ Android Share Intent và dán URL thủ công

### Đã xác minh trong code
1. **Manifest (`app/src/main/AndroidManifest.xml` L36–L60):**
   - `MainActivity` (`exported="true"`, không đặt `launchMode` → mặc định `standard`) chỉ đăng ký `ACTION_SEND` với `mimeType="text/plain"` (L55–L59).
   - **Không có `ACTION_VIEW`** (không bắt được hành động "Mở bằng NovelForge" cho link `http`/`https` từ trình duyệt).
2. **Activity & Router (`MainActivity.kt`):**
   - Cold start (`L436–L438`) và warm launch (`onNewIntent`, `L313–L317`, `L440–L446`) đều đi qua `handleDeepLink()` (`L341–L387`).
   - Tại `L374–L384`: kiểm tra `intent.action == Intent.ACTION_SEND && intent.type == "text/plain"`, rút URL đầu tiên bằng `NovelUrlResolver.extractFirstUrl(text)`, điều hướng tới `Screen.ImportFromUrl.createRoute(sharedUrl)` (`URLEncoder.encode`), rồi xóa extras của Intent để tránh chạy lại khi xoay màn hình.
3. **Dán URL thủ công (`LibraryScreen.kt` L1603–L1651):**
   - `SaveWebPageDialog` tự điền từ clipboard nếu `looksLikeUrl()` → điều hướng cùng route `Screen.ImportFromUrl` (`Navigation.kt:446–L448`).
4. **Màn hình Import (`Importfromurlviewmodel.kt` & `Importfromurlscreen.kt`):**
   - `ImportFromUrlViewModel.run(url)` (`L101–L152`):
     1. Gọi `val resolved = NovelUrlResolver.resolve(url)` (`L106`).
     2. Gọi `val source = resolved?.let { SourceManager.getSource(it.sourceId) }` (`L107`).
     3. Nếu `resolved == null || source == null` → rơi xuống `runWebArticle(url)` (`L112–L115`) → `WebPageImporter` (`WebPageFetcher` → `ArticleExtractor`) lưu thành **1 cuốn sách local 1 chương duy nhất** (`source = "local"`, `novelId = "local_<uuid8>"`, `Webpageimporter.kt:78–L115`).
     4. Nếu khớp → `repository.fetchNovelDetails(resolved.novelId, resolved.canonicalUrl)` (`L121`) → `UiState.Ready`.
   - **Lỗi race condition hiện có (`Importfromurlscreen.kt:172–181` & `Importfromurlviewmodel.kt:211–230`):** Khi user bấm thêm truyện ở `UiState.Ready`, UI gọi `viewModel.confirmAdd()` **và chuyển ngay sang `Screen.Detail` mà không chờ**; trong khi `confirmAdd()` lại chạy coroutine gọi mạng `fetchNovelDetails()` lần thứ 2 (vì `JsPluginSource` không có response cache).
   - `Navigation.kt` (`L799–L806`) luôn mở `Screen.Detail`, **không bao giờ điều hướng thẳng sang `Screen.Reader`**.

---

## 2. `NovelUrlResolver`, `SourceManager`, `PluginManager` và khớp Domain → Plugin

### 2.1. `NovelUrlResolver.kt` — **[Đã xác minh trong code]**
- `ResolvedNovel(sourceId, novelId, canonicalUrl)` (`L23–L27`): **không có trường `chapterUrl` / `chapterId`**.
- `resolve(url)` (`L33–L46`) chỉ có **7 regex hardcode** (`L123–L224`):
  1. `royalroad.com/fiction/(\d+)` → `royalroad`
  2. `readnovelfull.com/([^/?#]+?)\.html` → `rnf` *(không khớp `www.`)*
  3. `freewebnovel.com/novel/([^/?#]+)` → `fwn` *(không khớp `www.`)*
  4. `libread.com/libread/([^/?#]+)` → `lr`
  5. `novelfull.net/([^/?#]+?)\.html` → `nfn`
  6. `pawread.com/(.+?)(?:[?#]|$)` → `pr`
  7. `primodialtranslation.com/series/([^/?#]+)` → `pt`
- **Thiếu ngay cả nguồn đóng gói sẵn:** `wtr-lab.com` (`wtr`), `wuxia.click` (`qwclick`), toàn bộ 14 plugin còn lại trong `OFFICIAL_ONLY`, và **100% plugin bên thứ 3 (`js-*`)** đều không được nhận diện.

### 2.2. `SourceManager.kt` & `PluginManager.kt` — **[Đã xác minh trong code]**
- `SourceManager` (`SourceManager.kt:20–L101`):
  - Giữ `LinkedHashMap<String, Source>` + `revision: StateFlow<Int>`.
  - Chỉ tra cứu theo `sourceId` (`getSource(id)`) hoặc theo tiền tố của `novelId` (`getSourceFromNovelId(novelId)`). **Không có hàm tra cứu theo domain/host.**
  - `constructNovelUrl(novelId)` (`L66–L101`) hardcode 8 tiền tố legacy (`rr_`, `rnf_`, `fwn_`, `lr_`, `nfn_`, `pr_`, `pt_`, `wtr_`), còn các plugin `js-*` giải mã base64url từ `<sourceId>_<base64url(novelUrl)>` (`JsPluginSource.kt:132–L137`).
- `PluginManager` (`PluginManager.kt`):
  - Lưu script tại `filesDir/plugins/<sourceId>.js` và metadata tại `filesDir/plugins/installed.json`.
  - Khi khởi động (`NovelReaderApplication.kt:194–198` → `PluginManager.init`, `L183–L198`): đồng bộ 4 plugin đóng gói sẵn từ `assets/plugins/index.json`, đăng ký tất cả vào `SourceManager`, sau đó `warmUp()` biên dịch Rhino ở nền và `autoUpdateFirstParty()` mỗi 12 giờ từ `OFFICIAL_REPO`.
  - Plugin bên thứ 3 được đặt ID `"js-" + sanitizedId` (`L212–L213`), hỗ trợ cài từ custom repo `index.json` hoặc sideload file `.js` (`installFromScript`, giới hạn 2 MB, chặn trùng ID first-party).

### 2.3. Cách xác định plugin phù hợp với domain — **[Đã xác minh trong code]**
- **HOÀN TOÀN KHÔNG CÓ cơ chế khớp domain động.**
- Truy vết mọi nơi đọc `PluginInfo.site` và `Source.baseUrl` trên toàn bộ codebase: chỉ dùng để hiển thị nhãn UI (`Pluginsscreen.kt`, `Sourcepickersheet.kt`, `Onboarding.kt`), giải URL tương đối (`JsPluginSource.kt:160`), lưu metadata (`PluginManager.kt:358, 478`), và ping kiểm tra sống/chết (`Sourcehealthworker.kt:64`).
- **Hệ quả ([Suy luận kỹ thuật]):** Mọi plugin mới bạn viết (kể cả `js-biquge`) sẽ hoạt động trong màn hình Browse/Search, nhưng **hoàn toàn vô hình với Share Intent và Dán URL** — URL dán vào sẽ luôn rơi xuống `WebPageImporter` thành bài báo 1 chương.

---

## 3. Khả năng tải truyện khi người dùng chỉ dán URL chương

### Đã xác minh trong code
| Trường hợp URL chương dán vào | Kết quả thực tế trong code hiện tại |
|---|---|
| **Host không nằm trong 7 regex** (mọi plugin `js-*`, `biquge.tw`, `wtr-lab.com`, `wuxia.click`) | `NovelUrlResolver.resolve()` trả `null` → rơi xuống `WebPageImporter` → lưu thành **sách local 1 chương**, không có mục lục, không gắn với plugin nguồn. |
| **Host có URL chương chứa tiền tố truyện** (`royalroad.com/fiction/{id}/.../chapter/...`, `freewebnovel.com/novel/{slug}/chapter-1`, `libread.com/...`, `primodialtranslation.com/...`) | Regex không neo cuối (`Regex.find`) khớp phần đầu, **bỏ qua phần chương**, trả `canonicalUrl` là trang giới thiệu truyện → mở `NovelDetailScreen` (không nhảy tới chương đã dán). |
| **`readnovelfull.com/{slug}/chapter-1.html` và `novelfull.net/{slug}/chapter-1.html`** | Regex `([^/?#]+?)\.html` thất bại vì có dấu `/` trước tên chương → trả `null` → rơi xuống `WebPageImporter` (1 chương local). |
| **`pawread.com/.../chapter-...`** | `tryPawRead` (`(.+?)(?:[?#]|$)`) nuốt cả đường dẫn chương làm `canonicalUrl` → gọi `parseNovel` với URL chương → lỗi `UiState.Error`. |

### Rào cản kiến trúc khi muốn hỗ trợ URL chương — **[Đã xác minh trong code + Suy luận kỹ thuật]**
1. `Source` (`Source.kt:9–30`) và `JsPlugin.REQUIRED_FUNCTIONS` (`JsPlugin.kt:147`) chỉ có 4 hàm (`popularNovels`, `searchNovels`, `parseNovel`, `parseChapter`) — **chưa có hook `resolveUrl(url)` / `canHandleUrl(url)`**.
2. **Nút thắt quan trọng ở `JsPluginSource.getNovelDetails(novelUrl)` (`JsPluginSource.kt:220–221`):** `novelId` được băm/base64url trực tiếp từ **tham số đầu vào `novelUrl`**, không đọc URL chuẩn hóa từ kết quả `parseNovel` trả về. Vì vậy dù plugin có tự lần ngược từ trang chương về trang giới thiệu truyện, `novelId` vẫn bị gắn vào URL chương, làm hỏng `UpdateCheckerWorker` và `constructNovelUrl()` về sau trừ khi sửa `JsPluginSource` chấp nhận `canonicalUrl` trả về từ plugin.

---

## 4. Khả năng bổ sung `biquge.tw` qua JS Plugin và các trở ngại thực tế

### 4.1. Đánh giá tổng thể
- **[Đã xác minh trong code]:** Có thể thêm một plugin `biquge.js` (`lang: "zh"`) qua custom repo hoặc sideload mà **không cần sửa core Kotlin**, với các công cụ có sẵn trong `JsPlugin.kt`: `fetch`, `fetchHtml`, `parseHtml` (Jsoup), `paragraphsToHtml`, `aesGcmDecrypt`, `rateLimitMs`.
- **[Chưa xác minh]:** Cấu trúc HTML hiện tại, HTTP `Content-Type` charset, cơ chế chống bot/WAF, và phân trang chương thực tế của domain `biquge.tw` (chưa gửi request live tới site).

### 4.2. Phân tích 5 trở ngại kỹ thuật thực tế (từ code đã xác minh)

#### A. Charset (GBK / GB18030) — **Rủi ro CAO**
- **[Đã xác minh trong code]:** `OkHttpPluginHttp.execute()` (`PluginManager.kt:610`) đọc body bằng `readLimited(body, MAX_BODY_BYTES)` (`L575–L579`) → gọi thẳng **`body.string()`**.
- OkHttp `ResponseBody.string()` chỉ nhìn header HTTP `Content-Type: ...; charset=...`, nếu thiếu sẽ **mặc định UTF-8** (khác với `WebPageFetcher.kt:84–L88` có truyền `ByteArrayInputStream` vào Jsoup để đánh hơi `<meta charset>`).
- `PluginRequest` (`JsPlugin.kt:48–53`) không có tùy chọn `charset`, và `encodeForm()` (`JsPlugin.kt:557–565`) chỉ mã hóa UTF-8 (`encodeURIComponent`).
- **[Suy luận kỹ thuật]:** Nếu `biquge.tw` (hoặc bất kỳ site Biquge/Trung Quốc nào) dùng UTF-8 hoặc gửi đúng `Content-Type: text/html; charset=gbk` thì chạy được ngay. Ngược lại, nếu site dùng GBK/GB2312 chỉ khai báo trong `<meta charset="gbk">` (rất phổ biến ở các bản clone Biquge) hoặc form tìm kiếm yêu cầu encode GBK, chữ Hán sẽ bị hỏng thành `` (`U+FFFD`) trước khi JS nhận được và **không thể cứu trong script JS**.

#### B. Cookie & Phiên làm việc — **Rủi ro TRUNG BÌNH**
- **[Đã xác minh trong code]:** Cả `SourceHttp.client` (`SourceHttp.kt:23–28`) và `OkHttpPluginHttp.client` (`PluginManager.kt:588–590`) đều **không có `CookieJar`**.
- `CloudflareInterceptor` (`Cloudflare.kt:141–161`) chỉ đọc cookie từ `android.webkit.CookieManager`.
- `OkHttpPluginHttp.execute()` (`PluginManager.kt:615–617`) gộp nhiều header cùng tên bằng `.joinToString(", ")` — làm hỏng việc tự tách nhiều `Set-Cookie` bằng tay trong JS (vì thuộc tính `Expires=Wed, 21 Oct ...` chứa dấu phẩy).
- **[Suy luận kỹ thuật]:** Các site cần cookie phiên tìm kiếm (`PHPSESSID`, chống spam search 30s) hoặc đăng nhập đọc chương VIP sẽ không tự giữ cookie giữa các lần `fetch()`.

#### C. Cloudflare & Chống bot — **Rủi ro TRUNG BÌNH / CAO**
- **[Đã xác minh trong code]:** `CloudflareInterceptor` (`Cloudflare.kt:58–163`) kích hoạt khi có header `cf-mitigated: challenge` hoặc HTTP `403/503` + `Server: cloudflare` + dấu hiệu challenge trong 64 KB đầu.
- Chỉ dùng **WebView ẩn** (`solve()`, `L79–L118`), chờ `cf_clearance` tối đa **30 giây** (`solveTimeoutMs = 30_000L`).
- **Không hỗ trợ Turnstile / CAPTCHA tương tác** (hết 30 giây trả nguyên trang challenge) và không kích hoạt với các WAF không phải Cloudflare (Baidu/Aliyun/JS cookie wall nội địa Trung Quốc).
- *Điểm sáng đã có sẵn trong repo*: `data/annas/ChallengeWebView.kt` (`L30–L141`) đã cài đặt sẵn mẫu **WebView ẩn trước → nếu cần người bấm thì bật WebView hiện (`Result.NeedsPerson`)**, nhưng hiện bị khóa `internal` trong package `data/annas`.

#### D. Phân trang (Danh sách chương, Chương chia nhiều trang, Tìm kiếm) — **Ổn ở mục lục/chương, hạn chế ở tìm kiếm**
- **[Đã xác minh trong code]:**
  - Phân trang mục lục trong `parseNovel()` và gộp chương chia nhiều trang (ví dụ `12345_1.html`, `12345_2.html`) trong `parseChapter()` đều **hỗ trợ được** bằng vòng lặp `fetchHtml()` đồng bộ (như `wtrlab.js:420–437`), trong giới hạn `DEFAULT_CALL_TIMEOUT_MS = 90_000L` (`JsPlugin.kt:150`) và `MAX_RESULT_NODES = 250_000` (`JsPlugin.kt:518`, đủ cho ~10.000+ chương).
  - **Hạn chế ở Search:** `Source.search(query)` (`Source.kt:20`) không có tham số `page`, và `JsPluginSource.search()` (`L197–L198`) gọi cứng `call("searchNovels", query, 1)` (plugin chỉ lách được bằng cách tự lặp vài trang bên trong như `royalroad.js:202`).

#### E. Cạm bẫy `ReaderText.fromHtml()` với HTML tiếng Trung — **Rủi ro CAO (nếu không né trong plugin)**
- **[Đã xác minh trong code]:** `ReaderText.fromHtml(html)` (`app/src/main/java/com/abhinavxt/novelforge/util/ReaderText.kt:11–31`):
  - **Cạm bẫy `<br>` + `<p>`:** Nếu thân chương tiếng Trung phân đoạn bằng `<br>` nhưng trong cùng khối có **dù chỉ 1 thẻ `<p>`** (ví dụ dòng quảng cáo/nhắc tên miền `<p>请记住本书首发域名...</p>`), `ReaderText.kt:15–20` thấy `document.select("p")` không rỗng sẽ **vứt bỏ toàn bộ nội dung chương và chỉ trả về mỗi thẻ `<p>` quảng cáo đó!**
  - **Rò rỉ `&nbsp;` (`\u00A0`):** `ReaderText.kt:16, 28` chỉ dùng `.trim()`, không xóa `\u00A0` (trong khi các site Biquge hay thụt đầu dòng bằng 4 `&nbsp;`).
  - **Cách né ngay trong plugin JS:** Plugin có thể tự làm sạch `\u00A0`, tách đoạn bằng JS rồi bọc bằng hàm `paragraphsToHtml(list)` (`JsPlugin.kt:600–602`) để xuất HTML thuần `<p>` sạch trước khi trả về `ReaderText.fromHtml()`.

---

## 5. Các quyết định kiến trúc cần chủ dự án lựa chọn

1. **Cơ chế khớp URL → Plugin:** Nâng cấp `ImportFromUrl` khớp động theo host của các plugin đang cài (`PluginInfo.site` + hook tùy chọn `resolveUrl(url)` / `matchHosts` trong plugin) hay tiếp tục duy trì bảng regex trong `NovelUrlResolver`?
2. **Hỗ trợ dán URL chương:**
   - Có bổ sung hook tùy chọn `resolveUrl(url)` trong contract JS plugin (trả `{ type: "novel"|"chapter", novelUrl, chapterUrl? }`) và cho phép `JsPluginSource.getNovelDetails` dùng `canonicalUrl` plugin trả về thay vì hash URL đầu vào không?
   - Trải nghiệm UX mong muốn khi dán URL chương: thêm truyện rồi mở **Mục lục (`NovelDetailScreen`)**, hay mở thẳng **Trình đọc (`ReaderScreen`)** tại đúng chương đó?
3. **Bổ sung `ACTION_VIEW` trong `AndroidManifest.xml`:** Có cần bắt trực tiếp link web ("Mở bằng NovelForge") hay chỉ cần giữ Share Sheet (`ACTION_SEND`)?
4. **Nâng cấp `OkHttpPluginHttp` cho site Trung Quốc:**
   - Có nâng cấp đọc response theo hướng phát hiện `<meta charset>` (như `WebPageFetcher`) + tùy chọn `fetch(url, { charset: "gbk" })` và `encodeForm(obj, "gbk")` không?
   - Có gắn `CookieJar` (tối thiểu in-memory theo phiên hoặc đồng bộ với `CookieManager`) cho `OkHttpPluginHttp` không?
5. **Tái sử dụng mẫu WebView tương tác cho Cloudflare/WAF:** Có nâng cấp `CloudflareInterceptor` dùng mẫu hidden-first → visible WebView (tương tự `ChallengeWebView.kt` của Anna's Archive) khi gặp Turnstile/CAPTCHA tương tác không?
6. **Sửa 2 lỗi nền ngay khi đụng vào luồng Import/Parser:**
   - Vá lỗi race condition `confirmAdd()` gọi mạng lại song song với chuyển màn hình trong `ImportFromUrlScreen.kt:176–177`.
   - Vá lỗi `ReaderText.fromHtml()` bỏ rơi thân `<br>` khi dính thẻ `<p>` lẻ và xử lý `\u00A0` NBSP.
