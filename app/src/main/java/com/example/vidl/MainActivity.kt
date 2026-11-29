package com.example.vidl

import android.app.Dialog
import android.content.ContentValues
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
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
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    private lateinit var input: EditText
    private lateinit var audioOnly: CheckBox
    private lateinit var button: Button
    private lateinit var stopButton: Button
    private lateinit var cookieButton: Button
    private lateinit var bar: ProgressBar
    private lateinit var status: TextView

    @Volatile private var cancelled = false
    @Volatile private var currentProcessId: String? = null

    private val desktopUa =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/124.0.0.0 Safari/537.36"
    private val mobileUa =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 " +
            "(KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1"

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
            // Cập nhật yt-dlp lên bản mới nhất (sửa lỗi YouTube do bản cũ)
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
        stopButton = Button(this).apply {
            text = "Dừng tải"
            visibility = View.GONE
            setOnClickListener { stopDownload() }
        }
        cookieButton = Button(this).apply {
            text = "Lấy cookies Douyin (chỉ cần khi Douyin báo lỗi cookies)"
            setOnClickListener { openCookieDialog() }
        }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        status = TextView(this).apply { text = "Đang khởi tạo..." }

        listOf(input, audioOnly, button, stopButton, cookieButton, bar, status).forEach { root.addView(it) }
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun setStatus(s: String) = runOnUiThread { status.text = s }

    // ---------------------------------------------------------------- Dừng tải

    private fun stopDownload() {
        cancelled = true
        status.text = "Đang dừng..."
        val id = currentProcessId
        if (id != null) {
            lifecycleScope.launch(Dispatchers.IO) {
                try { YoutubeDL.getInstance().destroyProcessById(id) } catch (_: Exception) {}
            }
        }
    }

    // ---------------------------------------------------------------- Cookies Douyin (cho yt-dlp)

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

    // ---------------------------------------------------------------- Douyin: tải trực tiếp từ trang chia sẻ

    private class DouyinVideo(val id: String, val title: String, val playUrl: String)

    /** Mở URL, tự theo dõi chuyển hướng (kể cả https -> http). */
    private fun openConn(url: String): HttpURLConnection {
        var current = url
        repeat(6) {
            if (cancelled) throw IOException("cancelled")
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.setRequestProperty("User-Agent", mobileUa)
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: throw IOException("Chuyển hướng thiếu Location")
                current = URL(URL(current), loc).toString()
                conn.disconnect()
            } else {
                if (code != 200) throw IOException("HTTP $code")
                return conn
            }
        }
        throw IOException("Quá nhiều lần chuyển hướng")
    }

    private fun httpGet(url: String): Pair<String, String> {
        val conn = openConn(url)
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        return Pair(conn.url.toString(), body)
    }

    private fun resolveDouyin(shortUrl: String): DouyinVideo {
        val re = Regex("window\\._ROUTER_DATA\\s*=\\s*")
        var (finalUrl, html) = httpGet(shortUrl)
        var m = re.find(html)
        if (m == null) {
            val id = Regex("(\\d{15,})").find(finalUrl)?.value
                ?: throw IOException("Không tìm thấy ID video")
            html = httpGet("https://www.iesdouyin.com/share/video/$id/").second
            m = re.find(html)
        }
        val marker = m ?: throw IOException("Trang chia sẻ không có dữ liệu video")
        val start = marker.range.last + 1
        val end = html.indexOf("</script>", start)
        if (end < 0) throw IOException("Dữ liệu trang bị lỗi")
        val json = JSONObject(html.substring(start, end).trim().removeSuffix(";"))

        val loader = json.getJSONObject("loaderData")
        var item: JSONObject? = null
        for (key in loader.keys()) {
            val page = loader.optJSONObject(key) ?: continue
            val list = page.optJSONObject("videoInfoRes")?.optJSONArray("item_list")
            if (list != null && list.length() > 0) {
                item = list.getJSONObject(0)
                break
            }
        }
        val it = item ?: throw IOException("Không có video (có thể là bài ảnh hoặc video đã bị xóa)")

        val urls = it.getJSONObject("video").getJSONObject("play_addr").getJSONArray("url_list")
        val playUrl = urls.getString(0).replace("playwm", "play")  // bỏ watermark
        val id = it.optString("aweme_id", "douyin")
        val title = it.optString("desc", "")
            .replace(Regex("[^\\p{L}\\p{N} _\\-()]"), "")
            .trim().take(50).ifEmpty { "douyin" }
        return DouyinVideo(id, title, playUrl)
    }

    private fun downloadDirect(url: String, target: File, onProgress: (Int) -> Unit) {
        val conn = openConn(url)
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            target.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    if (cancelled) throw IOException("cancelled")
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (total > 0) onProgress((done * 100 / total).toInt())
                }
            }
        }
    }

    // ---------------------------------------------------------------- Lưu vào Thư viện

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

    // ---------------------------------------------------------------- Tải xuống

    private fun startDownload() {
        // Lấy URL đầu tiên trong đoạn văn bản (link chia sẻ thường kèm chữ)
        val url = Regex("https?://[^\\s\\u4e00-\\u9fff]+").find(input.text.toString())?.value
        if (url == null) {
            Toast.makeText(this, "Hãy dán một link hợp lệ", Toast.LENGTH_SHORT).show()
            return
        }
        val dir = File(cacheDir, "dl").apply { deleteRecursively(); mkdirs() }  // thư mục tạm
        cancelled = false
        button.isEnabled = false
        stopButton.visibility = View.VISIBLE
        bar.progress = 0

        lifecycleScope.launch(Dispatchers.IO) {
            var douyinError: String? = null
            try {
                var done = false

                // Cách 1 (Douyin): tải trực tiếp từ trang chia sẻ, không cần cookies
                if (url.contains("douyin")) {
                    try {
                        setStatus("Đang lấy video Douyin...")
                        val v = resolveDouyin(url)
                        downloadDirect(v.playUrl, File(dir, "${v.title} [${v.id}].mp4")) { p ->
                            runOnUiThread {
                                bar.progress = p
                                status.text = "Đang tải... $p%"
                            }
                        }
                        done = true
                    } catch (e: Exception) {
                        if (cancelled) throw e
                        douyinError = e.message
                        dir.listFiles()?.forEach { f -> f.delete() }
                        setStatus("Cách 1 lỗi (${e.message}), thử yt-dlp...")
                    }
                }

                // Cách 2: yt-dlp (YouTube, TikTok, và Douyin nếu cách 1 lỗi)
                if (!done) {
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
                    val pid = "dl-${System.currentTimeMillis()}"
                    currentProcessId = pid
                    if (cancelled) throw IOException("cancelled")
                    YoutubeDL.getInstance().execute(req, pid) { progress, _, line ->
                        if (!cancelled) runOnUiThread {
                            bar.progress = progress.toInt().coerceIn(0, 100)
                            status.text = line
                        }
                    }
                }

                // Lưu vào Thư viện
                val exts = setOf("mp4", "mkv", "webm", "mov", "mp3", "m4a", "opus")
                val files = dir.listFiles()?.filter { f -> f.isFile && f.extension.lowercase() in exts } ?: emptyList()
                var saved = 0
                for (f in files) {
                    if (saveToGallery(f)) { saved++; f.delete() }
                }
                setStatus(
                    if (saved > 0) "Xong! Đã lưu $saved file vào Thư viện (Movies/VideoDL)"
                    else "Tải xong nhưng không lưu được vào Thư viện"
                )
            } catch (e: Exception) {
                if (cancelled) {
                    dir.deleteRecursively()
                    setStatus("Đã dừng tải.")
                } else {
                    val first = douyinError?.let { "Cách 1: $it\n" } ?: ""
                    setStatus("Lỗi: $first${e.message}")
                }
            } finally {
                currentProcessId = null
                withContext(Dispatchers.Main) {
                    button.isEnabled = true
                    stopButton.visibility = View.GONE
                }
            }
        }
    }
}
