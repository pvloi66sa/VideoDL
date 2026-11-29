package com.example.vidl

import android.app.Dialog
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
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
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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

    // ---------------------------------------------------------------- Giao diện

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

        val pasteButton = Button(this).apply {
            text = "Dán"
            setOnClickListener { pasteFromClipboard() }
        }
        val clearButton = Button(this).apply {
            text = "Xóa"
            setOnClickListener { input.setText("") }
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(pasteButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(clearButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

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
        status = TextView(this).apply {
            text = "Đang khởi tạo..."
            setTextIsSelectable(true)
        }

        listOf(input, row, audioOnly, button, stopButton, cookieButton, bar, status).forEach { root.addView(it) }
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun pasteFromClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrBlank()) {
            Toast.makeText(this, "Bộ nhớ tạm đang trống", Toast.LENGTH_SHORT).show()
        } else {
            input.setText(text)
            input.setSelection(input.text.length)
        }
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

    // ---------------------------------------------------------------- Douyin: HTTP

    private class DouyinVideo(val id: String, val title: String, val playUrl: String)

    /** Mở URL, tự theo dõi chuyển hướng (kể cả https -> http). */
    private fun openConn(url: String, referer: String? = null, ua: String = mobileUa): HttpURLConnection {
        var current = url
        repeat(6) {
            if (cancelled) throw IOException("cancelled")
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.setRequestProperty("User-Agent", ua)
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            if (referer != null) conn.setRequestProperty("Referer", referer)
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

    /** Tìm đệ quy object "item" của video (có cả "video" và "desc"). */
    private fun findItem(node: Any?): JSONObject? {
        when (node) {
            is JSONObject -> {
                if (node.has("video") && node.has("desc") && node.optJSONObject("video") != null) return node
                for (k in node.keys()) findItem(node.opt(k))?.let { return it }
            }
            is JSONArray -> for (i in 0 until node.length()) findItem(node.opt(i))?.let { return it }
        }
        return null
    }

    /** Tìm đệ quy link video đầu tiên trong "play_addr.url_list". */
    private fun findPlayUrl(node: Any?): String? {
        when (node) {
            is JSONObject -> {
                val list = node.optJSONObject("play_addr")?.optJSONArray("url_list")
                if (list != null && list.length() > 0) return list.optString(0)
                for (k in node.keys()) findPlayUrl(node.opt(k))?.let { return it }
            }
            is JSONArray -> for (i in 0 until node.length()) findPlayUrl(node.opt(i))?.let { return it }
        }
        return null
    }

    private fun diagnose(json: JSONObject): String {
        val sb = StringBuilder()
        val loader = json.optJSONObject("loaderData")
        if (loader == null) return "không có loaderData; keys=${json.keys().asSequence().toList()}"
        for (key in loader.keys()) {
            val page = loader.optJSONObject(key)
            sb.append("[").append(key).append("] ")
            if (page == null) { sb.append("null; "); continue }
            val vi = page.optJSONObject("videoInfoRes")
            if (vi != null) {
                sb.append("item_list=").append(vi.optJSONArray("item_list")?.length() ?: -1)
                val fl = vi.optJSONArray("filter_list")
                if (fl != null && fl.length() > 0) {
                    val f = fl.optJSONObject(0)
                    sb.append(", filter=").append(f?.optString("filter_reason")).append("/").append(f?.optString("detail_msg"))
                }
                sb.append("; ")
            } else {
                sb.append("isSpider=").append(page.opt("isSpider"))
                    .append(", renderInSSR=").append(page.opt("renderInSSR"))
                    .append(", không có videoInfoRes; ")
            }
        }
        return sb.toString().take(300)
    }

    /** Lấy ID video từ link rút gọn (theo dõi chuyển hướng). */
    private fun douyinId(url: String): String {
        val c = openConn(url)
        val finalUrl = c.url.toString()
        c.disconnect()
        return Regex("(\\d{15,})").find(finalUrl)?.value ?: throw IOException("Không tìm thấy ID video")
    }

    private fun videoFromJson(json: JSONObject, id: String): DouyinVideo? {
        val item = findItem(json)
        val playRaw = findPlayUrl(item?.optJSONObject("video")) ?: findPlayUrl(json) ?: return null
        val realId = item?.optString("aweme_id").takeUnless { it.isNullOrEmpty() } ?: id
        val title = (item?.optString("desc") ?: "")
            .replace(Regex("[^\\p{L}\\p{N} _\\-()]"), "")
            .trim().take(50).ifEmpty { "douyin" }
        return DouyinVideo(realId, title, playRaw.replace("playwm", "play"))
    }

    /** Cách 1: đọc trang chia sẻ, rồi thử API cũ. */
    private fun resolveDouyin(shortUrl: String): DouyinVideo {
        val re = Regex("window\\._ROUTER_DATA\\s*=\\s*")
        val (finalUrl, html0) = httpGet(shortUrl)
        val id = Regex("(\\d{15,})").find(finalUrl)?.value
            ?: throw IOException("Không tìm thấy ID video")
        val notes = mutableListOf<String>()

        // 1a) Trang chia sẻ
        try {
            var html = html0
            var m = re.find(html)
            if (m == null) {
                html = httpGet("https://www.iesdouyin.com/share/video/$id/").second
                m = re.find(html)
            }
            val marker = m ?: throw IOException("trang không có dữ liệu")
            val start = marker.range.last + 1
            val end = html.indexOf("</script>", start)
            if (end < 0) throw IOException("dữ liệu trang bị lỗi")
            val json = JSONObject(html.substring(start, end).trim().removeSuffix(";"))
            videoFromJson(json, id)?.let { return it }
            notes.add("Trang: " + diagnose(json))
        } catch (e: Exception) {
            if (cancelled) throw e
            notes.add("Trang: ${e.message}")
        }

        // 1b) API cũ
        try {
            val body = httpGet("https://www.iesdouyin.com/web/api/v2/aweme/iteminfo/?item_ids=$id").second
            val json = JSONObject(body)
            videoFromJson(json, id)?.let { return it }
            notes.add("API: item_list=${json.optJSONArray("item_list")?.length() ?: -1}")
        } catch (e: Exception) {
            if (cancelled) throw e
            notes.add("API: ${e.message}")
        }
        throw IOException("Không tìm thấy link video. " + notes.joinToString(" | "))
    }

    private class Cand(val url: String, val ua: String)
    private class WebResult(val urls: List<String>, val videoIds: Set<String>, val title: String?)

    private fun jsString(raw: String?): String = try {
        (JSONTokener(raw ?: "\"\"").nextValue() as? String) ?: ""
    } catch (e: Exception) { "" }

    private fun normUrl(u: String): String = when {
        u.startsWith("//") -> "https:$u"
        u.startsWith("http") -> u
        else -> ""
    }

    private fun looksLikeVideoUrl(u: String): Boolean =
        u.startsWith("http") && !u.contains(".m4s") && !u.contains("mime_type=audio") &&
            (u.contains("douyinvod") || u.contains("mime_type=video") || u.contains(".mp4") || u.contains("/aweme/v1/play"))

    /** Thu thập mọi link phát video trong dữ liệu chi tiết (RENDER_DATA), gồm cả các bản chất lượng khác nhau. */
    private fun collectRdUrls(node: Any?, out: MutableList<String>) {
        when (node) {
            is JSONObject -> {
                for (k in node.keys()) {
                    val v = node.opt(k)
                    if (k == "playAddr" && v is JSONArray) {
                        for (i in 0 until v.length()) {
                            val src = v.optJSONObject(i)?.optString("src") ?: ""
                            if (src.isNotEmpty()) out.add(src)
                        }
                    } else if (k == "play_addr" && v is JSONObject) {
                        val a = v.optJSONArray("url_list")
                        if (a != null) for (i in 0 until a.length()) out.add(a.optString(i))
                    } else if (k == "playApi" && v is String && v.isNotEmpty()) {
                        out.add(v)
                    }
                    collectRdUrls(v, out)
                }
            }
            is JSONArray -> for (i in 0 until node.length()) collectRdUrls(node.opt(i), out)
        }
    }

    /**
     * Lấy thông tin video qua trình duyệt nhúng.
     * Bước 1: chạy NGẦM (không hiện gì). Bước 2 (chỉ khi cần, ví dụ Douyin đòi xác minh): hiện cửa sổ cho bạn hoàn thành.
     */
    private fun fetchViaWebView(id: String): WebResult {
        setStatus("Douyin - cách 2: đang lấy thông tin video (chạy ngầm)...")
        runWebStage(id, visible = false, timeoutSec = 30)?.let { return it }
        if (cancelled) throw IOException("cancelled")
        setStatus("Douyin cần xác minh: hãy hoàn thành trong cửa sổ vừa mở (chỉ cần làm 1 lần)...")
        runWebStage(id, visible = true, timeoutSec = 150)?.let { return it }
        if (cancelled) throw IOException("cancelled")
        throw IOException("Không lấy được video từ trình duyệt (hết thời gian hoặc cửa sổ đã bị đóng)")
    }

    private fun runWebStage(id: String, visible: Boolean, timeoutSec: Long): WebResult? {
        val latch = CountDownLatch(1)
        val found = LinkedHashSet<String>()
        val rdUrls = mutableListOf<String>()
        val videoIds = linkedSetOf<String>()
        var title: String? = null
        var rdDone = false
        var firstFoundAt = 0L
        var dialogRef: Dialog? = null
        var webRef: WebView? = null
        val endAt = System.currentTimeMillis() + timeoutSec * 1000

        val auto = if (visible) "" else
            "try{var v0=document.querySelector('video');if(v0&&v0.paused){v0.muted=true;v0.play().catch(function(){});}}catch(e){}" +
            "try{document.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',keyCode:27,bubbles:true}));}catch(e){}"
        val jsCollect = "(function(){" + auto + "var s=[];" +
            "try{document.querySelectorAll('video').forEach(function(v){if(v.currentSrc)s.push(v.currentSrc);if(v.src)s.push(v.src);" +
            "v.querySelectorAll('source').forEach(function(e){if(e.src)s.push(e.src);});});}catch(e){}" +
            "try{performance.getEntriesByType('resource').forEach(function(e){" +
            "if(/douyinvod|mime_type=video|\\.mp4/.test(e.name))s.push(e.name);});}catch(e){}" +
            "return JSON.stringify({s:s,rd:!!document.getElementById('RENDER_DATA')});})()"
        val jsRd = "(function(){try{var e=document.getElementById('RENDER_DATA');" +
            "return e?decodeURIComponent(e.textContent):'';}catch(x){return '';}})()"

        runOnUiThread {
            val web = WebView(this).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.userAgentString = desktopUa
                webViewClient = WebViewClient()
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                loadUrl("https://www.douyin.com/video/$id")
            }
            webRef = web

            if (visible) {
                val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
                val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                val p = (12 * resources.displayMetrics.density).toInt()
                val info = TextView(this).apply {
                    text = "Douyin yêu cầu xác minh. Hãy hoàn thành (nếu có hình/thanh trượt). App sẽ tự lấy video và đóng cửa sổ này."
                    setPadding(p, p, p, p)
                }
                val cancelBtn = Button(this).apply {
                    text = "Hủy"
                    setOnClickListener { latch.countDown(); dialog.dismiss() }
                }
                layout.addView(info)
                layout.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
                layout.addView(cancelBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                dialog.setContentView(layout)
                dialog.setOnDismissListener { latch.countDown() }
                dialog.show()
                dialogRef = dialog
            } else {
                // Ẩn hoàn toàn: đặt ngoài màn hình, kích thước như màn hình máy tính nhỏ
                addContentView(web, ViewGroup.LayoutParams(1280, 720))
                web.translationX = -4000f
            }

            val handler = Handler(Looper.getMainLooper())
            val poll = object : Runnable {
                override fun run() {
                    if (cancelled || latch.count == 0L || System.currentTimeMillis() > endAt) {
                        latch.countDown(); return
                    }
                    web.evaluateJavascript(jsCollect) { raw ->
                        var hasRd = false
                        try {
                            val o = JSONObject(jsString(raw).ifEmpty { "{}" })
                            val arr = o.optJSONArray("s")
                            if (arr != null) for (i in 0 until arr.length()) {
                                val u = normUrl(arr.optString(i))
                                if (looksLikeVideoUrl(u)) found.add(u)
                            }
                            hasRd = o.optBoolean("rd")
                        } catch (_: Exception) {}

                        if (found.isNotEmpty() && firstFoundAt == 0L) firstFoundAt = System.currentTimeMillis()

                        if (hasRd && !rdDone) {
                            rdDone = true
                            web.evaluateJavascript(jsRd) { raw2 ->
                                val text = jsString(raw2)
                                try {
                                    val json = JSONObject(text)
                                    val tmp = mutableListOf<String>()
                                    collectRdUrls(json, tmp)
                                    tmp.map { normUrl(it) }.filter { looksLikeVideoUrl(it) }.forEach { rdUrls.add(it) }
                                    title = findItem(json)?.optString("desc")
                                    Regex("\"uri\":\"(v[0-9a-z]{18,})\"").findAll(text).forEach { videoIds.add(it.groupValues[1]) }
                                } catch (_: Exception) {}
                                if (rdUrls.isNotEmpty()) latch.countDown() else handler.postDelayed(this, 1000)
                            }
                        } else if (firstFoundAt != 0L && System.currentTimeMillis() - firstFoundAt > 10000) {
                            latch.countDown()   // đã đợi trình phát nâng chất lượng
                        } else {
                            handler.postDelayed(this, 1000)
                        }
                    }
                }
            }
            handler.postDelayed(poll, 2500)
        }

        latch.await(timeoutSec + 10, TimeUnit.SECONDS)
        runOnUiThread {
            saveCookies()
            CookieManager.getInstance().flush()
            try { dialogRef?.dismiss() } catch (_: Exception) {}
            webRef?.let { (it.parent as? ViewGroup)?.removeView(it); it.destroy() }
        }
        if (cancelled) throw IOException("cancelled")

        val all = (rdUrls + found).distinct()
        if (all.isEmpty()) return null
        all.forEach { u -> Regex("video_id=([0-9A-Za-z]{10,})").find(u)?.let { videoIds.add(it.groupValues[1]) } }
        return WebResult(all, videoIds, title)
    }

    private fun buildCandidates(w: WebResult): List<Cand> {
        val list = mutableListOf<Cand>()
        val rdFirst = w.urls
        rdFirst.take(6).forEach { list.add(Cand(it, desktopUa)) }
        for (vid in w.videoIds.take(2)) {
            for (r in listOf("1080p", "720p")) {
                list.add(Cand("https://aweme.snssdk.com/aweme/v1/play/?video_id=$vid&ratio=$r&line=0", mobileUa))
            }
        }
        rdFirst.drop(6).forEach { list.add(Cand(it, desktopUa)) }
        return list.distinctBy { it.url }.take(10)
    }

    private fun probeSize(c: Cand): Long = try {
        val conn = openConn(c.url, "https://www.douyin.com/", c.ua)
        val n = conn.contentLengthLong
        conn.disconnect()
        n
    } catch (e: Exception) {
        if (cancelled) throw IOException("cancelled")
        -1L
    }

    /** Hỏi dung lượng từng bản và chọn bản lớn nhất (thường là chất lượng cao nhất). */
    private fun pickBest(cands: List<Cand>): Pair<Cand, Long>? {
        var best: Cand? = null
        var bestSize = -1L
        for (c in cands) {
            val size = probeSize(c)
            if (size > bestSize) { best = c; bestSize = size }
        }
        val b = best ?: return null
        return if (bestSize > 50_000) Pair(b, bestSize) else null
    }

    private fun downloadDirect(
        url: String, target: File, referer: String? = null, ua: String = mobileUa,
        onProgress: (Int) -> Unit
    ) {
        val conn = openConn(url, referer, ua)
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

    private fun saveToGallery(file: File): Boolean {
        val mime = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(file.extension.lowercase()) ?: "video/mp4"
        val isAudio = mime.startsWith("audio")
        val collection = if (isAudio) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val baseDir = if (isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
        val folder = baseDir + "/VideoDL"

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
        val url = Regex("https?://[^\\s\\u4e00-\\u9fff]+").find(input.text.toString())?.value
        if (url == null) {
            Toast.makeText(this, "Hãy dán một link hợp lệ", Toast.LENGTH_SHORT).show()
            return
        }
        val dir = File(cacheDir, "dl").apply { deleteRecursively(); mkdirs() }
        cancelled = false
        button.isEnabled = false
        stopButton.visibility = View.VISIBLE
        bar.progress = 0

        lifecycleScope.launch(Dispatchers.IO) {
            val errors = mutableListOf<String>()
            try {
                var done = false
                val progress = { p: Int ->
                    runOnUiThread {
                        bar.progress = p
                        status.text = "Đang tải... $p%"
                    }
                }

                if (url.contains("douyin")) {
                    // Cách 1: đọc trang chia sẻ
                    try {
                        setStatus("Douyin - cách 1: đọc trang chia sẻ...")
                        val v = resolveDouyin(url)
                        downloadDirect(v.playUrl, File(dir, "${v.title} [${v.id}].mp4"), onProgress = progress)
                        done = true
                    } catch (e: Exception) {
                        if (cancelled) throw e
                        errors.add("Cách 1: ${e.message}")
                        dir.listFiles()?.forEach { f -> f.delete() }
                    }

                    // Cách 2: lấy thông tin qua trình duyệt nhúng (chạy ngầm, chỉ hiện cửa sổ khi cần xác minh)
                    if (!done) {
                        try {
                            val id = douyinId(url)
                            val web = fetchViaWebView(id)
                            setStatus("Đang chọn bản chất lượng cao nhất...")
                            val (best, size) = pickBest(buildCandidates(web))
                                ?: throw IOException("Không có link video nào tải được")
                            val title = (web.title ?: "")
                                .replace(Regex("[^\\p{L}\\p{N} _\\-()]"), "")
                                .trim().take(50).ifEmpty { "douyin" }
                            setStatus("Đang tải bản ${size / 1024 / 1024} MB...")
                            downloadDirect(
                                best.url, File(dir, "$title [$id].mp4"),
                                referer = "https://www.douyin.com/", ua = best.ua, onProgress = progress
                            )
                            done = true
                        } catch (e: Exception) {
                            if (cancelled) throw e
                            errors.add("Cách 2: ${e.message}")
                            dir.listFiles()?.forEach { f -> f.delete() }
                        }
                    }
                }

                // Cách cuối: yt-dlp
                if (!done) {
                    if (url.contains("douyin")) setStatus("Douyin - cách 3: yt-dlp...")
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
                    YoutubeDL.getInstance().execute(req, pid) { p, _, line ->
                        if (!cancelled) runOnUiThread {
                            bar.progress = p.toInt().coerceIn(0, 100)
                            status.text = line
                        }
                    }
                }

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
                    errors.add("yt-dlp: ${e.message}")
                    setStatus("Lỗi:\n" + errors.joinToString("\n"))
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
