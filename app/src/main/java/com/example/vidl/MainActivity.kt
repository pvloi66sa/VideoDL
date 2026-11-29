package com.example.vidl

import android.app.Dialog
import android.content.ContentValues
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var input: EditText
    private lateinit var audioOnly: CheckBox
    private lateinit var button: Button
    private lateinit var cookieButton: Button
    private lateinit var bar: ProgressBar
    private lateinit var status: TextView

    private val desktopUa =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/124.0.0.0 Safari/537.36"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        handleShare(intent)

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                YoutubeDL.getInstance().init(application)
                FFmpeg.getInstance().init(application)
            } catch (e: Exception) {
                setStatus("Lỗi khởi tạo: ${e.message}")
                return@launch
            }
            // Cập nhật yt-dlp lên bản mới nhất (sửa lỗi YouTube/Douyin do bản cũ)
            setStatus("Đang cập nhật yt-dlp...")
            try {
                val r = YoutubeDL.getInstance().updateYoutubeDL(application, YoutubeDL.UpdateChannel.NIGHTLY)
                setStatus("Sẵn sàng (yt-dlp: $r)")
            } catch (e: Exception) {
                setStatus("Sẵn sàng (không cập nhật được yt-dlp: ${e.message})")
            }
            withContext(Dispatchers.Main) { button.isEnabled = true }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    private fun handleShare(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) {
            i.getStringExtra(Intent.EXTRA_TEXT)?.let { input.setText(it) }
        }
    }

    private fun buildUi() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        input = EditText(this).apply {
            hint = "Dán link TikTok / Douyin / YouTube"
            minLines = 2
        }
        audioOnly = CheckBox(this).apply { text = "Chỉ tải âm thanh (MP3)" }
        button = Button(this).apply {
            text = "Tải xuống"
            isEnabled = false
            setOnClickListener { startDownload() }
        }
        cookieButton = Button(this).apply {
            text = "Lấy cookies Douyin (làm 1 lần nếu Douyin báo lỗi)"
            setOnClickListener { openCookieDialog() }
        }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        status = TextView(this).apply { text = "Đang khởi tạo..." }

        listOf(input, audioOnly, button, cookieButton, bar, status).forEach { root.addView(it) }
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun setStatus(s: String) = runOnUiThread { status.text = s }

    /** Mở trình duyệt nhúng vào douyin.com, rồi lưu cookies thành file cookies.txt cho yt-dlp. */
    private fun openCookieDialog() {
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = desktopUa
            webViewClient = WebViewClient()
            loadUrl("https://www.douyin.com")
        }
        val save = Button(this).apply {
            text = "Đợi trang tải xong rồi bấm đây: Lưu cookies"
            setOnClickListener {
                val n = saveCookies()
                Toast.makeText(
                    this@MainActivity,
                    if (n > 0) "Đã lưu $n cookies. Hãy thử tải lại!" else "Chưa có cookies, đợi trang tải xong rồi thử lại",
                    Toast.LENGTH_LONG
                ).show()
                if (n > 0) dialog.dismiss()
            }
        }
        layout.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        layout.addView(save, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        dialog.setContentView(layout)
        dialog.setOnDismissListener { web.destroy() }
        dialog.show()
    }

    private fun saveCookies(): Int {
        val raw = CookieManager.getInstance().getCookie("https://www.douyin.com") ?: return 0
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        var n = 0
        raw.split(";").forEach { part ->
            val kv = part.trim()
            val idx = kv.indexOf('=')
            if (idx > 0) {
                sb.append(".douyin.com\tTRUE\t/\tFALSE\t2147483647\t")
                    .append(kv.substring(0, idx)).append('\t')
                    .append(kv.substring(idx + 1)).append('\n')
                n++
            }
        }
        if (n > 0) File(filesDir, "cookies.txt").writeText(sb.toString())
        return n
    }

    /** Chép file vào MediaStore để hiện trong Thư viện/Gallery. Video -> Movies, âm thanh -> Music. */
    private fun saveToGallery(file: File): Boolean {
        val mime = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(file.extension.lowercase()) ?: "video/mp4"
        val isAudio = mime.startsWith("audio")
        val collection = if (isAudio)
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val folder = (if (isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES) + "/VideoDL"

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(collection, values) ?: return false
        return try {
            contentResolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { it.copyTo(out) }
            } ?: return false
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            true
        } catch (e: Exception) {
            contentResolver.delete(uri, null, null)
            false
        }
    }

    private fun startDownload() {
        // Lấy URL đầu tiên trong đoạn văn bản (link chia sẻ thường kèm chữ)
        val url = Regex("https?://[^\\s\\u4e00-\\u9fff]+").find(input.text.toString())?.value
        if (url == null) {
            Toast.makeText(this, "Hãy dán một link hợp lệ", Toast.LENGTH_SHORT).show()
            return
        }
        val dir = File(cacheDir, "dl").apply { deleteRecursively(); mkdirs() }  // thư mục tạm
        button.isEnabled = false
        bar.progress = 0

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val req = YoutubeDLRequest(url).apply {
                    addOption("-o", "${dir.absolutePath}/%(title).80s [%(id)s].%(ext)s")
                    addOption("--no-playlist")
                    if (url.contains("douyin")) {
                        val cookies = File(filesDir, "cookies.txt")
                        if (cookies.exists()) addOption("--cookies", cookies.absolutePath)
                        addOption("--user-agent", desktopUa)
                    }
                    if (audioOnly.isChecked) {
                        addOption("-x")
                        addOption("--audio-format", "mp3")
                    } else {
                        addOption("-f", "bv*+ba/b")
                        addOption("--merge-output-format", "mp4")
                    }
                }
                YoutubeDL.getInstance().execute(req) { progress, _, line ->
                    runOnUiThread {
                        bar.progress = progress.toInt().coerceIn(0, 100)
                        status.text = line
                    }
                }
                val exts = setOf("mp4", "mkv", "webm", "mov", "mp3", "m4a", "opus")
                val files = dir.listFiles()?.filter { it.isFile && it.extension.lowercase() in exts } ?: emptyList()
                var saved = 0
                for (f in files) {
                    if (saveToGallery(f)) { saved++; f.delete() }
                }
                setStatus(
                    if (saved > 0) "Xong! Đã lưu $saved file vào Thư viện (Movies/VideoDL)"
                    else "Tải xong nhưng không lưu được vào Thư viện"
                )
            } catch (e: Exception) {
                setStatus("Lỗi: ${e.message}")
            } finally {
                withContext(Dispatchers.Main) { button.isEnabled = true }
            }
        }
    }
}
