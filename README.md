# VideoDL

Ứng dụng Android tải video không watermark từ TikTok, Douyin, YouTube, Instagram, Facebook,
X (Twitter), Threads, Bilibili, Xiaohongshu, Kuaishou, Weibo, Pinterest, Reddit, Vimeo, Twitch…
và gần như mọi trang có video.

## Tính năng

- **Hàng đợi nhiều link**: dán nhiều link cùng lúc (mỗi link một dòng, hoặc nguyên đoạn văn bản
  chia sẻ). App tải lần lượt, mỗi link có tiến độ, nút Dừng, Thử lại, Chi tiết lỗi.
- **Tải nền**: chuyển sang app khác hay xoay màn hình vẫn tải tiếp. Thông báo hiện tiến độ và báo khi
  xong (bấm vào là mở video).
- **Nhận diện trang** ngay khi dán link; **gợi ý link vừa sao chép** khi mở app.
- **Bài đăng ảnh TikTok và Douyin**: tải toàn bộ ảnh theo đúng thứ tự (01, 02...), không watermark.
  **Ảnh động** (live photo / 实况) của Douyin lưu cả ảnh tĩnh lẫn đoạn video chuyển động
  (tắt được trong Cài đặt). Ảnh lưu vào `Pictures/VideoDL`, hiện ngay trong Thư viện ảnh.
- **Lấy gì**: Video (chọn 1080p / 720p / 480p / nhỏ nhất), **MP3** (bài ảnh thì lấy nhạc nền), hoặc
  **Ảnh bìa** (thumbnail, JPG). App nhớ lựa chọn của bạn.
- **Đăng nhập trang web** (tab Cài đặt): với trang chỉ cho tải khi đã đăng nhập (Instagram,
  Facebook, X, Threads, Xiaohongshu…) hoặc video riêng tư. Phiên đăng nhập chỉ lưu trên máy.
- **Dò video bằng trình duyệt**: khi yt-dlp không hỗ trợ hoặc bị chặn, app mở trang trong trình
  duyệt nhúng, bắt link video (mp4, luồng m3u8/mpd) mà trang tải về rồi tải bản tốt nhất.
- **Đã tải**: lọc Video / Ảnh / Âm thanh, tìm theo tên, xem, chia sẻ (cả bộ ảnh một lần), xóa.
- Lượt tải xong hiện ảnh thu nhỏ của các file, bấm vào là mở.
- Tùy chọn **tự tải khi chia sẻ link vào app**.
- Lỗi được giải thích bằng lời dễ hiểu kèm gợi ý (đăng nhập, cập nhật yt-dlp…).

## App thử những cách nào

| Trang | Thứ tự |
|---|---|
| Douyin | Trang chia sẻ di động + ttwid (video hoặc bài ảnh) → trình duyệt nhúng → yt-dlp |
| TikTok | Đọc trang (nhận bài ảnh) → yt-dlp (video) → tải video từ dữ liệu trang → dò bằng trình duyệt |
| Kuaishou, Threads (sửa được qua `sniffFirst`) | Dò bằng trình duyệt → yt-dlp |
| YouTube, SoundCloud | yt-dlp |
| Mọi trang khác | yt-dlp → dò bằng trình duyệt |

yt-dlp luôn được gửi kèm phiên đăng nhập (nếu bạn đã đăng nhập trang đó trong tab Cài đặt).

## Khi một trang thay đổi và app hỏng

Phần lớn trường hợp **không cần build lại APK**. Sửa `app-config.json` ở thư mục gốc
rồi push — mọi máy đã cài sẽ dùng cấu hình mới ở lần mở app kế tiếp (hoặc bấm
"Tải lại cấu hình" trong tab Cài đặt).

File đó chứa những thứ hay thay đổi: địa chỉ trang chia sẻ Douyin, mẫu nhận dạng link video,
User-Agent, **tham số yt-dlp cho từng trang** (`siteArgs`), **mẫu dò video** (`sniffInclude`,
`sniffExclude`), trang nào dò bằng trình duyệt trước (`sniffFirst`), tần suất tự cập nhật yt-dlp.
Mỗi nhóm trường có một dòng `_vềXxx` giải thích.

Ví dụ thêm tham số cho YouTube:

```json
"siteArgs": { "youtube": ["--extractor-args", "youtube:player_client=default,tv"] }
```

Quy tắc an toàn khi sửa:

- Trường nào xóa đi hoặc để trống thì app tự dùng giá trị mặc định nằm trong APK.
- Mẫu regex viết sai cũng không làm hỏng app: app bỏ qua và dùng mặc định.
- Tăng `configVersion` mỗi lần sửa. App hiện số này trong tab Cài đặt.
- Điền `message` nếu muốn báo gì đó cho người dùng; app hiện nó trong tab Cài đặt.
- GitHub Actions tự kiểm tra cú pháp JSON mỗi lần push.

App đọc cấu hình theo thứ tự: tải từ GitHub → không được thì dùng bản đã lưu lần
trước → không có thì dùng mặc định trong APK. **Repo phải để public** thì app mới
tải được file này.

## Những gì tự cập nhật sẵn

- **yt-dlp**: app tự tải bản nightly mới nhất, mặc định 12 giờ một lần (`ytdlpUpdateHours`),
  chạy ngầm không chặn nút Tải. Có nút "Cập nhật yt-dlp" trong tab Cài đặt.
- **Cấu hình**: như trên.

Chỉ cần build lại APK khi logic phải đổi hẳn.

## Build

Push lên bất kỳ nhánh nào là GitHub Actions tự build. Vào tab **Actions**, mở lượt chạy mới
nhất, tải `VideoDL-debug-apk` trong mục Artifacts.

## Cấu trúc mã

| File | Nội dung |
|---|---|
| `MainActivity.kt` | Giao diện 3 tab: Tải xuống, Đã tải, Cài đặt |
| `Engine.kt` | Hàng đợi, thứ tự các cách tải, chạy yt-dlp |
| `Douyin.kt` | Ba cách lấy video / bài ảnh Douyin |
| `TikTok.kt` | Bài ảnh TikTok, tải video từ dữ liệu trang |
| `Images.kt` | Tải bài đăng ảnh, ảnh động, nhạc nền, ảnh bìa |
| `Sniffer.kt` | Dò video bằng trình duyệt nhúng cho mọi trang |
| `Sites.kt` | Danh sách trang, nhận diện link, trang đăng nhập |
| `Http.kt` | Kết nối mạng, phiên đăng nhập (cookies.txt cho yt-dlp) |
| `Gallery.kt` | Lưu/đọc file trong Thư viện, giải thích lỗi |
| `Services.kt` | Dịch vụ nền, thông báo |
| `RemoteConfig.kt` | Cấu hình từ xa |
| `Ui.kt`, `WebUi.kt` | Bộ màu và khối giao diện Fluent, cửa sổ trình duyệt |

## Lưu ý

Chỉ dùng cho video của bạn hoặc video được phép tải. Tải lại nội dung của người khác
để đăng lại có thể vi phạm điều khoản nền tảng và bản quyền. Google có thể chặn đăng nhập
trong trình duyệt nhúng; YouTube thường không cần đăng nhập.
