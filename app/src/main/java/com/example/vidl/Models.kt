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

/** Một file đã lưu trong Thư viện (Movies/VideoDL hoặc Music/VideoDL). */
class FileItem(
    val uri: Uri, val name: String, val size: Long, val added: Long, val mime: String, val audio: Boolean
)

enum class TaskState { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

/** Ném ra khi người dùng bấm Dừng; mọi bước tải đều kiểm tra để dừng sớm. */
class CancelledException : IOException("cancelled")

/** Một lượt tải trong hàng đợi. Các trường được luồng tải ghi, giao diện đọc. */
class Task(
    val id: Int,
    val url: String,
    val site: Site,
    val audio: Boolean,
    val quality: Quality
) {
    @Volatile var state = TaskState.QUEUED
    @Volatile var title: String? = null
    @Volatile var progress = -1               // -1 = chưa biết (thanh chạy vô định)
    @Volatile var message = "Đang chờ..."
    @Volatile var detail: String? = null      // lỗi kỹ thuật đầy đủ, hiện khi bấm "Chi tiết"
    @Volatile var hint: String? = null        // giải thích dễ hiểu
    @Volatile var needsLogin = false
    @Volatile var result: FileItem? = null
    @Volatile var savedCount = 0
    @Volatile var method: String? = null      // cách đã tải thành công
    @Volatile var cancelled = false
    @Volatile var processId: String? = null
    @Volatile var douyinId: String? = null

    val finished get() = state == TaskState.DONE || state == TaskState.FAILED || state == TaskState.CANCELLED

    fun check() {
        if (cancelled) throw CancelledException()
    }
}
