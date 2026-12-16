package com.example.vidl

import android.net.Uri
import java.io.IOException

/** Mức chất lượng người dùng chọn. maxRes = 0 nghĩa là tự động, -1 là nhỏ nhất. */
enum class Quality(val label: String, val maxRes: Int, val hint: String) {
    BEST("Tốt nhất (tự động)", 0, "Lấy bản nét nhất có sẵn. File nặng nhất."),
    P1080("1080p", 1080, "Nét cao, hợp để xem trên TV hoặc máy tính."),
    P720("720p", 720, "Cân bằng giữa độ nét và dung lượng."),
    P480("480p", 480, "Nhẹ, hợp khi gửi qua tin nhắn hoặc mạng yếu."),
    SMALL("Nhỏ nhất", -1, "Dung lượng thấp nhất, hình sẽ mờ.")
}

/** Người dùng muốn lấy gì từ link. */
enum class Mode(val label: String, val hint: String) {
    VIDEO("Video", "Tải video. Bài đăng ảnh (TikTok, Douyin) tự tải toàn bộ ảnh, kể cả ảnh động."),
    AUDIO("MP3", "Chỉ lấy âm thanh. Với bài đăng ảnh, lấy nhạc nền."),
    COVER("Ảnh bìa", "Chỉ lưu ảnh bìa (thumbnail) của video, dạng JPG.")
}

enum class Kind(val label: String, val folder: String) {
    VIDEO("Video", "Movies/VideoDL"),
    AUDIO("Âm thanh", "Music/VideoDL"),
    IMAGE("Ảnh", "Pictures/VideoDL")
}

/** Một file đã lưu trong Thư viện (Movies/VideoDL, Music/VideoDL, Pictures/VideoDL). */
class FileItem(
    val uri: Uri, val name: String, val size: Long, val added: Long, val mime: String, val kind: Kind
) {
    val audio get() = kind == Kind.AUDIO
}

enum class TaskState { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

/** Ném ra khi người dùng bấm Dừng; mọi bước tải đều kiểm tra để dừng sớm. */
class CancelledException : IOException("cancelled")

/** Một bước tự nhường cho bước sau (vd. bài video thì để yt-dlp tải); không tính là lỗi. */
class SkipStepException(msg: String) : IOException(msg)

/** Một lượt tải trong hàng đợi. Các trường được luồng tải ghi, giao diện đọc. */
class Task(
    val id: Int,
    val url: String,
    val site: Site,
    val mode: Mode,
    val quality: Quality
) {
    val audio get() = mode == Mode.AUDIO
    val cover get() = mode == Mode.COVER
    @Volatile var state = TaskState.QUEUED
    @Volatile var title: String? = null
    @Volatile var progress = -1               // -1 = chưa biết (thanh chạy vô định)
    @Volatile var message = "Đang chờ..."
    @Volatile var detail: String? = null      // lỗi kỹ thuật đầy đủ, hiện khi bấm "Chi tiết"
    @Volatile var hint: String? = null        // giải thích dễ hiểu
    @Volatile var needsLogin = false
    @Volatile var result: FileItem? = null
    @Volatile var results: List<FileItem> = emptyList()   // mọi file đã lưu (bài đăng nhiều ảnh)
    @Volatile var savedCount = 0
    @Volatile var method: String? = null      // cách đã tải thành công
    @Volatile var note: String? = null        // lưu ý thêm khi tải xong (vd. ảnh động chỉ lấy được ảnh tĩnh)
    @Volatile var cancelled = false
    @Volatile var processId: String? = null
    @Volatile var douyinId: String? = null
    @Volatile var resolvedUrl: String? = null   // link sau khi mở link rút gọn
    @Volatile var cache: Any? = null            // dữ liệu trang đã đọc, dùng lại giữa các bước

    val finished get() = state == TaskState.DONE || state == TaskState.FAILED || state == TaskState.CANCELLED

    fun check() {
        if (cancelled) throw CancelledException()
    }
}
