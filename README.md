# VideoDL

Ứng dụng Android tải video từ TikTok, Douyin và YouTube, không watermark.

## Khi một trang thay đổi và app hỏng

Phần lớn trường hợp **không cần build lại APK**. Sửa `app-config.json` ở thư mục gốc
rồi push — mọi máy đã cài sẽ dùng cấu hình mới ở lần mở app kế tiếp.

File đó chứa những thứ hay thay đổi: địa chỉ trang chia sẻ, mẫu nhận dạng link video,
đường dẫn API, chuỗi User-Agent, link dự phòng theo từng mức chất lượng. Mỗi nhóm
trường có một dòng `_vềXxx` giải thích nó dùng để làm gì.

Quy tắc an toàn khi sửa:

- Trường nào xóa đi hoặc để trống thì app tự dùng giá trị mặc định nằm trong APK.
- Mẫu regex viết sai cũng không làm hỏng app: app bỏ qua và dùng mặc định.
- Tăng `configVersion` mỗi lần sửa để dễ theo dõi. App hiện số này ở dòng trạng thái.
- Điền `message` nếu muốn báo gì đó cho người dùng; app hiện nó khi mở lên.
- GitHub Actions tự kiểm tra cú pháp JSON mỗi lần push.

App đọc cấu hình theo thứ tự: tải từ GitHub → không được thì dùng bản đã lưu lần
trước → không có thì dùng mặc định trong APK. **Repo phải để public** thì app mới
tải được file này.

## Những gì tự cập nhật sẵn

- **yt-dlp**: app tải bản nightly mới nhất mỗi lần mở. Khi YouTube hoặc TikTok đổi
  cách chặn, bản sửa của nhóm yt-dlp tới tay bạn mà không cần làm gì.
- **Cấu hình Douyin**: như trên.

Thứ duy nhất cần build lại APK là khi logic phải đổi hẳn, ví dụ Douyin thay toàn bộ
cơ chế lấy video.

## Build

Push lên `main` là GitHub Actions tự build. Vào tab **Actions**, mở lượt chạy mới
nhất, tải `VideoDL-debug-apk` trong mục Artifacts.

## Cách app lấy video Douyin

Ba cách, thử lần lượt:

1. **Trang chia sẻ di động** (`iesdouyin.com/share/video/<id>/`) kèm cookie `ttwid`
   ẩn danh app tự đăng ký. Chạy ngầm, không cần đăng nhập. Đây là cách chính.
2. **Trình duyệt ngầm**: mở trang video và lắng nghe chính các yêu cầu trang gửi đi.
   Chỉ nhận dữ liệu có đúng mã video đã dán, nên không tải nhầm quảng cáo.
3. **yt-dlp**: hiện gần như luôn thất bại với Douyin vì API web nằm sau cổng Argus
   (cần header `uifid` và chữ ký `a_bogus`), giữ lại phòng khi yt-dlp bổ sung.

## Lưu ý

Chỉ dùng cho video của bạn hoặc video được phép tải. Tải lại nội dung của người khác
để đăng lại có thể vi phạm điều khoản nền tảng và bản quyền.
