package com.example.vidl

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File

/** Lưu file vào Thư viện máy (Movies/VideoDL, Music/VideoDL, Pictures/VideoDL) và liệt kê lại. */
object Gallery {

    private val knownMime = mapOf(
        "mp4" to "video/mp4", "m4v" to "video/mp4", "mov" to "video/quicktime",
        "webm" to "video/webm", "mkv" to "video/x-matroska",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac",
        "opus" to "audio/ogg", "ogg" to "audio/ogg", "flac" to "audio/flac", "wav" to "audio/x-wav",
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp",
        "gif" to "image/gif", "heic" to "image/heic", "heif" to "image/heif", "avif" to "image/avif"
    )

    val imageExts = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "avif")

    fun mimeOf(file: File): String {
        val ext = file.extension.lowercase()
        return knownMime[ext] ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "video/mp4"
    }

    /** Đoán đuôi file thật từ vài byte đầu (máy chủ ảnh hay trả webp/jpeg không khớp đuôi trong link). */
    fun sniffExt(file: File): String? {
        val h = ByteArray(16)
        val n = try { file.inputStream().use { it.read(h) } } catch (e: Exception) { -1 }
        if (n < 12) return null
        fun at(i: Int, s: String) = s.indices.all { h[i + it] == s[it].code.toByte() }
        return when {
            h[0] == 0xFF.toByte() && h[1] == 0xD8.toByte() -> "jpg"
            h[0] == 0x89.toByte() && at(1, "PNG") -> "png"
            at(0, "RIFF") && at(8, "WEBP") -> "webp"
            at(0, "GIF8") -> "gif"
            at(4, "ftyp") && (at(8, "heic") || at(8, "heix") || at(8, "mif1") || at(8, "msf1")) -> "heic"
            at(4, "ftyp") && at(8, "avif") -> "avif"
            at(4, "ftyp") && (at(8, "M4A ") || at(8, "M4B ")) -> "m4a"
            at(4, "ftyp") -> "mp4"
            at(0, "ID3") || (h[0] == 0xFF.toByte() && (h[1].toInt() and 0xE0) == 0xE0) -> "mp3"
            at(0, "\u001aE") -> "webm"
            else -> null
        }
    }

    /** Đổi đuôi file cho khớp nội dung thật. */
    fun fixExt(file: File): File {
        val ext = sniffExt(file) ?: return file
        if (file.extension.equals(ext, true) || (ext == "jpg" && file.extension.equals("jpeg", true))) return file
        val out = File(file.parentFile, file.nameWithoutExtension + "." + ext)
        return if (file.renameTo(out)) out else file
    }

    private fun kindOf(mime: String) = when {
        mime.startsWith("audio") -> Kind.AUDIO
        mime.startsWith("image") -> Kind.IMAGE
        else -> Kind.VIDEO
    }

    fun save(ctx: Context, file: File): FileItem? {
        val mime = mimeOf(file)
        val kind = kindOf(mime)
        val (collection, base) = when (kind) {
            Kind.AUDIO -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_MUSIC
            Kind.IMAGE -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_PICTURES
            Kind.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_MOVIES
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$base/VideoDL")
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
            val item = FileItem(uri, file.name, file.length(), System.currentTimeMillis() / 1000, mime, kind)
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
            Triple(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), "Movies/VideoDL%", Kind.VIDEO),
            Triple(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), "Music/VideoDL%", Kind.AUDIO),
            Triple(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), "Pictures/VideoDL%", Kind.IMAGE)
        )
        val proj = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.MIME_TYPE
        )
        val fallback = mapOf(Kind.VIDEO to "video/mp4", Kind.AUDIO to "audio/mpeg", Kind.IMAGE to "image/jpeg")
        for ((base, like, kind) in sets) {
            try {
                ctx.contentResolver.query(
                    base, proj, MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?", arrayOf(like), null
                )?.use { c ->
                    while (c.moveToNext()) {
                        out.add(
                            FileItem(
                                ContentUris.withAppendedId(base, c.getLong(0)),
                                c.getString(1) ?: "?", c.getLong(2), c.getLong(3),
                                c.getString(4) ?: fallback.getValue(kind), kind
                            )
                        )
                    }
                }
            } catch (_: Exception) {}
        }
        return out.sortedWith(compareByDescending<FileItem> { it.added }.thenBy { it.name })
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
