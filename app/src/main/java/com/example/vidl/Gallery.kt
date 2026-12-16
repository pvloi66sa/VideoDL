package com.example.vidl

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File

/** Lưu file vào Thư viện máy (Movies/VideoDL, Music/VideoDL) và liệt kê lại. */
object Gallery {

    private val knownMime = mapOf(
        "mp4" to "video/mp4", "m4v" to "video/mp4", "mov" to "video/quicktime",
        "webm" to "video/webm", "mkv" to "video/x-matroska",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac",
        "opus" to "audio/ogg", "ogg" to "audio/ogg", "flac" to "audio/flac", "wav" to "audio/x-wav"
    )

    fun mimeOf(file: File): String {
        val ext = file.extension.lowercase()
        return knownMime[ext] ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "video/mp4"
    }

    fun save(ctx: Context, file: File): FileItem? {
        val mime = mimeOf(file)
        val isAudio = mime.startsWith("audio")
        val collection = if (isAudio) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val folder = (if (isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES) + "/VideoDL"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = try { resolver.insert(collection, values) } catch (e: Exception) { null } ?: return null
        return try {
            val out = resolver.openOutputStream(uri) ?: throw IllegalStateException("no stream")
            out.use { o -> file.inputStream().use { it.copyTo(o, 256 * 1024) } }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            val item = FileItem(uri, file.name, file.length(), System.currentTimeMillis() / 1000, mime, isAudio)
            file.delete()
            item
        } catch (e: Exception) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) {}
            null
        }
    }

    fun query(ctx: Context): List<FileItem> {
        val out = mutableListOf<FileItem>()
        val sets = listOf(
            Triple(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), "Movies/VideoDL%", false),
            Triple(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), "Music/VideoDL%", true)
        )
        val proj = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.MIME_TYPE
        )
        for ((base, like, audio) in sets) {
            try {
                ctx.contentResolver.query(
                    base, proj, MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?", arrayOf(like), null
                )?.use { c ->
                    while (c.moveToNext()) {
                        out.add(
                            FileItem(
                                ContentUris.withAppendedId(base, c.getLong(0)),
                                c.getString(1) ?: "?", c.getLong(2), c.getLong(3),
                                c.getString(4) ?: (if (audio) "audio/mpeg" else "video/mp4"), audio
                            )
                        )
                    }
                }
            } catch (_: Exception) {}
        }
        return out.sortedByDescending { it.added }
    }
}

/** Đổi thông báo lỗi kỹ thuật thành lời khuyên dễ hiểu. */
object Errors {
    /** needsLogin: nên gợi ý đăng nhập. definite: trang nói rõ cần đăng nhập (không phải chỉ đoán từ lỗi 403). */
    class Explained(val hint: String, val needsLogin: Boolean, val definite: Boolean = needsLogin)

    fun clean(msg: String?): String {
        val m = (msg ?: "lỗi không rõ").trim()
        // yt-dlp in cả cảnh báo; chỉ giữ các dòng lỗi nếu có
        val lines = m.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val errs = lines.filter { it.startsWith("ERROR") }
        return (errs.ifEmpty { lines }).joinToString(" ").replace("ERROR: ", "").take(400)
    }

    fun explain(detail: String, site: Site): Explained {
        val s = detail.lowercase()
        fun has(vararg k: String) = k.any { s.contains(it) }
        return when {
            has("sign in to confirm", "not a bot") ->
                Explained("YouTube đang nghi ngờ truy cập tự động. Hãy cập nhật yt-dlp trong Cài đặt rồi thử lại sau ít phút.", false)
            has("isn't available to everyone", "certain audiences", "age-restricted", "age restricted",
                "confirm your age", "inappropriate for some users", "sensitive content", "18+") ->
                Explained(
                    "Video bị ${site.name} giới hạn người xem (độ tuổi hoặc nội dung nhạy cảm), chỉ xem được khi đã " +
                        "đăng nhập bằng tài khoản đủ điều kiện." +
                        (if (site.loginUrl != null) " Bấm \"Đăng nhập\", đăng nhập xong app sẽ tự thử lại." else ""),
                    true
                )
            has("login required", "log in", "logged-in", "requires authentication", "use --cookies",
                "cookies", "private", "rate-limit", "rate limit", "account", "sign in", "登录") ->
                Explained(
                    if (site.loginUrl != null) "${site.name} chỉ cho tải khi đã đăng nhập (hoặc video ở chế độ riêng tư). " +
                        "Bấm \"Đăng nhập\", đăng nhập xong app sẽ tự thử lại."
                    else "Trang này yêu cầu đăng nhập hoặc video ở chế độ riêng tư.",
                    true
                )
            has("unsupported url") && !Prefs.sniffer ->
                Explained("yt-dlp chưa hỗ trợ trang này. Bật \"Dò video bằng trình duyệt\" trong Cài đặt rồi thử lại.", false)
            has("unsupported url") && has("không thấy video") ->
                Explained("Trang này chưa được hỗ trợ và không tìm thấy video nào khi mở trang. Kiểm tra lại link, hoặc mở link rồi bấm phát video trước khi tải.", false)
            has("http error 404", "not found", "has been removed", "deleted", "unavailable video", "video unavailable") ->
                Explained("Không tìm thấy video: có thể đã bị xóa, bị ẩn hoặc link sai.", false)
            has("geo", "not available in your country", "not available in your region") ->
                Explained("Video bị chặn theo khu vực.", false)
            has("unable to resolve host", "timed out", "timeout", "network is unreachable", "connection reset", "failed to connect") ->
                Explained("Lỗi mạng. Kiểm tra kết nối rồi thử lại.", false)
            has("403", "forbidden") ->
                Explained(
                    "Trang từ chối truy cập (403). Thử cập nhật yt-dlp trong Cài đặt" +
                        (if (site.loginUrl != null) ", hoặc đăng nhập ${site.name}" else "") + " rồi thử lại.",
                    site.loginUrl != null,
                    definite = false
                )
            has("cần mở app") ->
                Explained("Bước dò bằng trình duyệt cần app đang mở trên màn hình. Mở app rồi bấm Thử lại.", false)
            else -> Explained("Không tải được. Bấm \"Chi tiết\" để xem lỗi từ từng cách đã thử.", false)
        }
    }
}
