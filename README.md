# TubeBook AI (Android)

Ứng dụng Android 2-trong-1 hợp nhất **YouTube nâng cao (AI + Thuyết minh)** và **Facebook không quảng cáo (chống reload qua đêm + đọc bài viết)** trong một giao diện nền tối mượt mà, siêu nhẹ.

## Tính năng chính

### Tab 1: YouTube (`m.youtube.com` — Kiến trúc 2 WebView tách biệt chuẩn App gốc)
- **Thu nhỏ video nổi 16:9 kiểu YouTube Premium + System PiP tràn viền liền mạch**:
  - **Bắt link mở video 5 lớp chống lọt SPA (`doUpdateVisitedHistory` + `composedPath()` + `pushState`/`replaceState` + watchdog 250ms)**: Mọi video bấm từ Trang chủ, Tìm kiếm, Kênh hay Shorts luôn chuyển chuẩn xác sang trình phát `ytWebView`, giữ nguyên vị trí cuộn trang và kích hoạt ngay thanh điều khiển dịch + PiP.
  - **System PiP tràn viền 100% không đen góc / không dính thanh menu**: Chuẩn bị sẵn chế độ video tràn viền (`html.tb-mini-mode`, gỡ bỏ hoàn toàn lớp `SurfaceView` gây lỗi ô xám trên ColorOS 14, bật `setSeamlessResizeEnabled(true)`, chặn `HTMLMediaElement.pause()` ngoài ý muốn và đánh thức compositor) ngay trước khi vào PiP (`onPictureInPictureRequested` + `setAutoEnterEnabled` + `onUserLeaveHint` + nút **`PiP`** 1 chạm).
  - **Tự cân chỉnh lại 100% chiều ngang khi mở lại app**: `window.__tbYtRelayoutPlayer()` cùng CSS `html:not(.tb-mini-mode)` xóa kích thước inline nhỏ cũ của PiP ngay lập tức để video bung đầy khung không bao giờ bị thu vào góc.
  - Hỗ trợ đầy đủ nút PiP hệ thống **`⏪ -10s` · `❚❚/▶` · `⏩ +10s`** (chuẩn `RECEIVER_NOT_EXPORTED` Android 14), cùng **khung nổi bo góc 16:9 trong app** (`⌄` / Back, kéo thả hít mép).
- **Độ nét 1080p HD & Tối ưu mượt chuẩn ứng dụng gốc**:
  - Tự đẩy chất lượng phát lên mức **1080p / HD cao nhất** (`setPlaybackQualityRange` + `yt-player-quality`), nâng nét ảnh thu nhỏ `hq720`, ẩn nút web *"Mở ứng dụng"*, bo góc thẻ video 12px nền đen OLED.
  - Khử reflow DOM (`textContent` thay `innerText` trong vòng lặp) và tắt độ trễ double-tap zoom giúp cuộn trang mượt 60/120fps.
- **Giao diện tối giản đơn sắc (Minimalist Dark UI)**: Tông nền than trầm dịu mắt, loại bỏ màu sắc chói và biểu tượng rườm rà trên toàn bộ thanh công cụ, hộp thoại và thẻ điều khiển.
- **Đăng nhập & Đăng xuất YouTube độc lập (`YouTubeLoginDialog` + `logoutYouTubeOnly`)**:
  - Đăng nhập qua WebView tách biệt chuẩn Metrolist (3 chế độ + nhập Cookie dự phòng).
  - Đăng xuất sạch hoàn toàn cookie/origin YouTube & Google (bắt cả nút đăng xuất trên web YouTube) **mà không ảnh hưởng phiên đăng nhập Facebook**.
- **Chặn quảng cáo đa tầng (`AdBlockEngine` + `YouTubeJsInjector`)**:
  - Chặn tên miền & endpoint quảng cáo ngay ở tầng mạng (`shouldInterceptRequest`).
  - Lọc bỏ `adPlacements`, `playerAds`, `adSlots` và các thẻ quảng cáo trực tiếp trong phản hồi JSON `/youtubei/v1/player`, `browse`, `search`, `next` (giữ nguyên đối tượng `Response` cho điều hướng SPA).
  - Ẩn phần tử quảng cáo bằng CSS và tự động bỏ qua nếu luồng quảng cáo lọt qua.
- **Ẩn YouTube Shorts**: Ẩn tab Shorts dưới đáy, ẩn kệ Shorts trên Trang chủ/Tìm kiếm và tự động chuyển hướng link `/shorts/...` sang trình phát chuẩn `/watch?v=...`.
- **Phát nền hoàn chỉnh (`PersistentWebView` + `KeepAliveMediaService`)**:
  - Tiếp tục phát âm thanh/thuyết minh khi tắt màn hình, thu nhỏ ứng dụng, hoặc **chuyển sang tab Facebook**.
  - Hỗ trợ `MediaSession` tách biệt `onPlay`/`onPause` điều khiển Phát/Tạm dừng, Tua `-10s` / `+10s`, Dừng ngay trên màn hình khóa, thanh thông báo và tai nghe Bluetooth.
- **Dịch & Lồng tiếng AI tối giản, miễn phí chống giới hạn 429 (`VideoDubbingOverlayDialog` + `YouTubeDubbingManager`)**:
  - **2 điểm mở cài đặt tiện lợi**: Nút **`Dịch`** (hiển thị `● Dịch` khi đang chạy) luôn có sẵn trên thanh công cụ phía trên, kết hợp thanh điều khiển dọc neo riêng phía trên tab đáy (`⌄` · `PiP` · `● Đang dịch` · `EN → VI` · `Tùy chỉnh`) kèm dải phụ đề — căn lề sau bước layout (`webContainer.post`) nên **không bao giờ bị khung video che mất**.
  - **Chế độ toàn màn hình ngang (Fullscreen)**: Tự chuyển sang viên thuốc siêu gọn (`● VI | ⚙`) đặt góc trên-trái, kéo thả tự do và **tự mờ xuống 35% sau 3.5 giây** để không làm vướng mắt khi xem.
  - **Bắt phụ đề gốc siêu ổn định ngay từ `t=0ms` (`YouTubeDataFetcher.fetchCaptionsNative`)**: Tự động lấy phụ đề + luồng PiP song song qua Innertube `IOS` (`json3`) → `ANDROID` (`XML3`) ngay khi bấm mở video, xác định chuẩn ngôn ngữ nói thực tế từ `audioTracks`/`ASR`, kết hợp nghe lén WebView và DOM CC dự phòng.
  - **Dịch miễn phí 5 tầng chống lỗi 429 (`YouTubeDataFetcher.translateBatchFastChecked`)**: Ưu tiên `POST translate.google.com/translate_a/single?client=at` (~0.21–1.0s, gắn thẻ chỉ mục `<0>` khớp 100% từng câu không lệch dòng) → `client=dict-chrome-ex` (~0.28s) → `gtx` / `clients5` (tự động ngắt mạch 10 phút nếu gặp HTTP 429) → `MyMemory`, kèm tùy chọn **DeepSeek AI**.
  - **Đọc tức thì không độ trễ + Đệm trước 4 câu**: Câu đầu phát ngay qua Google TTS (~0.3s) trong lúc luồng nền tổng hợp sẵn 4 câu kế tiếp bằng Edge Neural (**Hoài My**, **Nam Minh**, **Đa giọng**), kèm tuỳ chọn **Google (Nhanh)**, **Offline**, 2 thanh âm lượng độc lập, đồng bộ tốc độ `0.5x – 2.0x`, phụ đề **Song ngữ / Tiếng Việt / Ẩn**, nút **Thử giọng** và **Trình chỉnh sửa phụ đề**.
- **Tích hợp DeepSeek AI (`DeepSeekClient` + `AiBottomSheetDialog`)**:
  - **Tóm tắt video** dạng streaming trực tiếp kèm mốc thời gian `[MM:SS]` bấm tua thẳng video.
  - **Tổng hợp bình luận** (tự lấy tối đa 60 bình luận hàng đầu qua Innertube, phân tích cảm xúc, đồng thuận, phản biện và dịch các bình luận nổi bật).
  - **Hỏi đáp AI (Q&A)** theo nội dung video và nút **Đọc to** kết quả tóm tắt.

### Tab 2: Facebook (`m.facebook.com`)
- **Chặn quảng cáo & bài được tài trợ (`FacebookJsInjector`)**:
  - Phân tích văn bản hiển thị thực tế (vượt qua kỹ thuật chèn thẻ `<span>` ẩn gây nhiễu của Facebook) để chặn `"Được tài trợ"` / `"Sponsored"` / `"Đối tác trả phí"`.
  - Tuỳ chọn ẩn `"Gợi ý cho bạn"`, `"Những người bạn có thể biết"`, `"Reels"` và ẩn banner ép mở app Facebook.
- **Chống tự reload dù chạy nền cả đêm (5 lớp bảo vệ)**:
  1. `KeepAliveMediaService` giữ tiến trình ở mức ưu tiên Foreground Service (chỉ bật WakeLock khi đang phát âm thanh, tiết kiệm pin khi để nền qua đêm).
  2. `PersistentWebView` thiết lập `RENDERER_PRIORITY_IMPORTANT` với `waivedWhenNotVisible = false` để Android không thu hồi tiến trình WebView renderer.
  3. `MainActivity` khai báo `largeHeap="true"`, `launchMode="singleTask"` và đầy đủ `configChanges`.
  4. Lớp khiên JS giả lập Page Visibility API, chặn `location.reload()` tự động từ Facebook, chặn kéo-để-tải-lại nhầm, và tự phục hồi vị trí cuộn nếu Facebook cố kéo về đầu trang khi mở lại.
  5. Nút tắt tối ưu hoá pin Android ngay trong phần Cài đặt + lưu vị trí cuộn & URL cuối cùng.
- **Nút đọc to bài viết**:
  - Tự động chèn nút `🔊 Đọc bài viết` lên từng bài đăng trên bảng tin; tự bấm `"Xem thêm"` / `"See more"` để đọc trọn vẹn bài dài.
  - Có nút dự phòng `🔊 Đọc bài đang xem` trên thanh công cụ cho mọi bố cục nhóm/trang/bài chi tiết.
  - Thanh điều khiển mini-player hỗ trợ Tạm dừng/Phát, Câu trước/Câu sau, Đổi tốc độ (`1.0x` – `1.6x`) và nghe khi tắt màn hình.

### Tự động cập nhật qua GitHub Releases (`AppUpdateChecker` + `ApkFileProvider`)
- **Kiểm tra bản mới tự động & thủ công (chống giới hạn 403 CGNAT)**: Tự động kiểm tra `https://api.github.com/repos/lieugia77-coder/tubebook-ai/releases/latest` sau khi mở app (tối đa 1 lần / 6 giờ), hoặc kiểm tra ngay trong **Cài đặt → Cập nhật ứng dụng (GitHub)**. Nếu IP mạng di động gặp giới hạn API `HTTP 403/429`, tự động chuyển sang luồng dự phòng `github.com/.../releases/latest` (302 redirect + `expanded_assets`, không giới hạn lượt gọi).
- **Tải & cài đặt ngay trong ứng dụng**: So sánh phiên bản ngữ nghĩa (`v1.2.7 > v1.2.6`), hiển thị ghi chú cập nhật + thanh tiến trình tải `TubeBookAI.apk`, kiểm tra toàn vẹn tệp ZIP/APK và bàn giao trực tiếp cho trình cài đặt Android thông qua `ApkFileProvider` (giữ nguyên toàn bộ phiên đăng nhập YouTube, Facebook và cài đặt).

## Kiến trúc mã nguồn

| Tệp | Vai trò |
|---|---|
| `src/com/tubebook/ai/MainActivity.java` | Activity chính quản lý đồng thời 2 `PersistentWebView` (YouTube & Facebook), thanh công cụ, mini-player TTS và cầu nối JS |
| `src/com/tubebook/ai/PersistentWebView.java` | WebView giữ phát nền & ưu tiên renderer không bị hệ điều hành thu hồi qua đêm |
| `src/com/tubebook/ai/KeepAliveMediaService.java` | Foreground Service + `MediaSession` điều khiển màn hình khóa & giữ phiên Facebook qua đêm |
| `src/com/tubebook/ai/AdBlockEngine.java` | Chặn quảng cáo/theo dõi ở tầng mạng (`shouldInterceptRequest`) |
| `src/com/tubebook/ai/YouTubeJsInjector.java` | Script tiêm vào YouTube (AdBlock JSON/CSS, Ẩn Shorts, Phát nền, Lấy phụ đề, Ducking) |
| `src/com/tubebook/ai/FacebookJsInjector.java` | Script tiêm vào Facebook (Chặn QC, Chống reload qua đêm, Nút `🔊 Đọc bài viết`) |
| `src/com/tubebook/ai/EdgeTtsClient.java` | Client WebSocket Edge Neural TTS (chuẩn DRM `Sec-MS-GEC` v2 + tự cân chỉnh lệch giờ) & dự phòng Google TTS |
| `src/com/tubebook/ai/TtsPlayerManager.java` | Bộ phát đọc to tiếng Việt có bộ đệm đọc trước & dự phòng Android TTS offline |
| `src/com/tubebook/ai/YouTubeDubbingManager.java` | Động cơ thuyết minh tiếng Việt đồng bộ theo mốc thời gian cho video nước ngoài |
| `src/com/tubebook/ai/YouTubeDataFetcher.java` | Lấy bình luận YouTube qua Innertube, phụ đề đa tầng & dịch miễn phí 5 tầng chống 429 |
| `src/com/tubebook/ai/DeepSeekClient.java` | Client streaming SSE gọi DeepSeek API (hỗ trợ `deepseek-chat` và `deepseek-reasoner`) |
| `src/com/tubebook/ai/AiBottomSheetDialog.java` | Hộp thoại DeepSeek AI (Tóm tắt + mốc `[MM:SS]` bấm tua được, Tổng hợp bình luận, Hỏi AI) |
| `src/com/tubebook/ai/AppUpdateChecker.java` | Kiểm tra GitHub Releases, tải `TubeBookAI.apk` có thanh tiến trình và gọi trình cài đặt hệ thống |
| `src/com/tubebook/ai/ApkFileProvider.java` | `ContentProvider` độc lập (không cần AndroidX) cấp quyền đọc APK cập nhật an toàn trên Android 7–15 |
| `src/com/tubebook/ai/SettingsDialog.java` | Giao diện Cài đặt (API Key, Giọng đọc, YouTube, Facebook, Tắt tối ưu pin & Cập nhật GitHub) |
| `src/com/tubebook/ai/SettingsManager.java` | Lưu trữ cấu hình trong `SharedPreferences` |

## Cách build & phát hành bản cập nhật GitHub

### Build APK cục bộ
```bash
bash build.sh
```
APK đã ký hoàn chỉnh sẽ được xuất tại `build/TubeBookAI.apk` (và tự sao chép sang `/storage/emulated/0/Download/TubeBookAI.apk`).

> **Bảo mật khóa ký (`tubebook-release.jks`)**: Tệp `.gitignore` chặn tuyệt đối không đưa `*.jks` lên GitHub. Hãy giữ lại `tubebook-release.jks` trên máy để các bản cập nhật sau cài đè mượt mà không mất dữ liệu đăng nhập.

### Phát hành 1 lệnh lên GitHub Releases
1. Tăng `versionCode` và `versionName` trong `AndroidManifest.xml` & `build.sh`.
2. Chạy script phát hành (hoặc tải thủ công `TubeBookAI.apk` lên mục **Releases** của `https://github.com/lieugia77-coder/tubebook-ai`):
```bash
GITHUB_TOKEN="ghp_xxx" bash publish-release.sh "Mô tả tính năng mới"
```

## Thiết lập sau khi cài đặt

1. Mở **TubeBook AI** → nhấn **Cài đặt**.
2. Nhập **DeepSeek API Key** (lấy tại `platform.deepseek.com`) và bấm **Kiểm tra kết nối DeepSeek** (tùy chọn; dịch & lồng tiếng miễn phí vẫn hoạt động không cần key).
3. Nhấn **Cho phép chạy nền không giới hạn pin** để đảm bảo Facebook giữ nguyên trạng thái qua đêm trên mọi dòng máy Android.
4. Đăng nhập tài khoản Google/YouTube và Facebook trực tiếp trong 2 tab (cookie được lưu cục bộ an toàn trên máy).
5. Bấm **Kiểm tra cập nhật ngay** trong mục **Cập nhật ứng dụng (GitHub)** bất cứ khi nào muốn cập nhật bản mới từ `lieugia77-coder/tubebook-ai`.
