package com.example.vidl

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Bài đăng ảnh (TikTok "photo mode", Douyin 图文) và ảnh động (Douyin 实况 / live photo).
 * Mỗi ảnh có vài link dự phòng; ảnh động có thêm link video chuyển động.
 */
class PostImage(val urls: List<String>, val liveUrls: List<String> = emptyList())

/** Thông tin một bài đăng đọc được từ trang (video hoặc ảnh). */
class PostInfo(
    val title: String?,
    val images: List<PostImage>,
    val musicUrls: List<String>,
    val coverUrls: List<String>
) {
    val isImagePost get() = images.isNotEmpty()
}

object Images {

    /** Đọc mảng link, chấp nhận cả kiểu url_list (API) lẫn urlList (dữ liệu web). */
    fun urlList(o: JSONObject?): List<String> {
        if (o == null) return emptyList()
        val a = o.optJSONArray("url_list") ?: o.optJSONArray("urlList") ?: return emptyList()
        return (0 until a.length()).map { normUrl(a.optString(it)) }.filter { it.startsWith("http") }
    }

    fun normUrl(u: String): String = when {
        u.startsWith("//") -> "https:$u"
        else -> u
    }

    /** Ưu tiên bản JPEG (mở được ở mọi nơi), sau đó các bản còn lại theo thứ tự trang đưa. */
    fun preferJpeg(urls: List<String>): List<String> =
        urls.distinct().sortedBy { u -> if (u.contains("jpeg", true) || u.contains(".jpg", true)) 0 else 1 }

    fun strings(a: JSONArray?): List<String> =
        if (a == null) emptyList() else (0 until a.length()).map { normUrl(a.optString(it)) }.filter { it.startsWith("http") }

    private fun status(t: Task, s: String, pct: Int) {
        t.message = s
        t.progress = pct
        Engine.changed(false)
    }

    /** Tải từ danh sách link dự phòng, link nào được thì thôi. Trả về file đã đổi đuôi đúng định dạng. */
    fun downloadAny(
        t: Task, urls: List<String>, dir: File, baseName: String, defaultExt: String,
        referer: String, ua: String, cookie: String?
    ): File? {
        var lastErr: Exception? = null
        for (u in urls) {
            t.check()
            val f = File(dir, "$baseName.$defaultExt")
            try {
                Http.download(u, f, referer, ua, cookie, t) { }
                if (f.length() < 1000) { f.delete(); continue }
                return toJpegIfWebp(Gallery.fixExt(f))
            } catch (e: CancelledException) {
                f.delete(); throw e
            } catch (e: Exception) {
                f.delete(); lastErr = e
            }
        }
        if (lastErr != null && urls.isNotEmpty()) throw IOException("không tải được: ${lastErr.message}")
        return null
    }

    /** WEBP động (nhiều khung hình): cờ "animation" trong khối VP8X. */
    private fun isAnimatedWebp(f: File): Boolean {
        val h = ByteArray(32)
        val n = try { f.inputStream().use { it.read(h) } } catch (e: Exception) { -1 }
        if (n < 21) return false
        val vp8x = h[12] == 'V'.code.toByte() && h[13] == 'P'.code.toByte() && h[14] == '8'.code.toByte() && h[15] == 'X'.code.toByte()
        return vp8x && (h[20].toInt() and 0x02) != 0
    }

    /**
     * Douyin hay chỉ đưa ảnh dạng WEBP; nhiều app (Zalo, Facebook, máy tính cũ) mở/gửi kém.
     * Đổi ảnh WEBP tĩnh sang JPG chất lượng cao; WEBP động giữ nguyên để không mất chuyển động.
     */
    fun toJpegIfWebp(f: File): File {
        if (!f.extension.equals("webp", true) || isAnimatedWebp(f)) return f
        return try {
            val bmp = android.graphics.BitmapFactory.decodeFile(f.absolutePath) ?: return f
            val out = File(f.parentFile, f.nameWithoutExtension + ".jpg")
            out.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) }
            bmp.recycle()
            if (out.length() > 0) { f.delete(); out } else { out.delete(); f }
        } catch (e: Throwable) {
            f
        }
    }

    /**
     * Tải theo chế độ người dùng chọn:
     *  - Video: mọi ảnh (đánh số thứ tự) + đoạn chuyển động của ảnh động nếu bật
     *  - MP3: nhạc nền của bài
     *  - Ảnh bìa: ảnh bìa (hoặc ảnh đầu tiên)
     */
    fun downloadPost(t: Task, post: PostInfo, dir: File, name: String, referer: String, ua: String, cookie: String?) {
        post.title?.takeIf { it.isNotBlank() }?.let { t.title = it }
        when {
            t.audio -> {
                if (post.musicUrls.isEmpty()) throw IOException("bài đăng ảnh này không có nhạc nền")
                status(t, "Đang tải nhạc nền...", -1)
                downloadAny(t, post.musicUrls, dir, name, "mp3", referer, ua, cookie)
                    ?: throw IOException("không tải được nhạc nền")
            }
            t.cover -> {
                val urls = post.coverUrls.ifEmpty { post.images.firstOrNull()?.urls ?: emptyList() }
                if (urls.isEmpty()) throw IOException("không tìm thấy ảnh bìa")
                status(t, "Đang tải ảnh bìa...", -1)
                downloadAny(t, preferJpeg(urls), dir, "$name cover", "jpg", referer, ua, cookie)
                    ?: throw IOException("không tải được ảnh bìa")
            }
            else -> {
                val n = post.images.size
                val lives = post.images.count { it.liveUrls.isNotEmpty() }
                var ok = 0
                post.images.forEachIndexed { i, img ->
                    val num = (i + 1).toString().padStart(2, '0')
                    status(t, "Đang tải ảnh ${i + 1}/$n" + (if (lives > 0) " (có $lives ảnh động)" else ""), i * 100 / n)
                    try {
                        if (downloadAny(t, preferJpeg(img.urls), dir, "$name $num", "jpg", referer, ua, cookie) != null) ok++
                    } catch (e: CancelledException) {
                        throw e
                    } catch (_: Exception) {}
                    if (img.liveUrls.isNotEmpty() && Prefs.liveVideo) {
                        status(t, "Đang tải ảnh động ${i + 1}/$n...", i * 100 / n)
                        try {
                            if (downloadAny(t, img.liveUrls, dir, "$name $num live", "mp4", referer, ua, cookie) != null) ok++
                        } catch (e: CancelledException) {
                            throw e
                        } catch (_: Exception) {}
                    }
                }
                if (ok == 0) throw IOException("không tải được ảnh nào trong $n ảnh")
                status(t, "Đã tải $ok file", 100)
            }
        }
    }
}
