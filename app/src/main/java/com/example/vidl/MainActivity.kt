package com.example.vidl

import android.app.Dialog
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.database.Cursor
import android.view.Gravity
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

    // Màu giao diện
    private val cBg = Color.parseColor("#0E1016")
    private val cCard = Color.parseColor("#181B25")
    private val cStroke = Color.parseColor("#2A2F3D")
    private val cText = Color.parseColor("#F2F4F8")
    private val cSub = Color.parseColor("#9AA3B5")
    private val cAccent = Color.parseColor("#FF3B6B")
    private val cAccent2 = Color.parseColor("#6B4BFF")
    private val cDanger = Color.parseColor("#E5484D")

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
            withContext(Dispatchers.Main) { setDownloadEnabled(true) }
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

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(fill: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun gradient(radiusDp: Int): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(cAccent, cAccent2)).apply {
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun ripple(content: Drawable, radiusDp: Int): Drawable =
        RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, rounded(Color.WHITE, radiusDp))

    private fun styleButton(b: Button, bg: Drawable, textColor: Int, radiusDp: Int, heightDp: Int, textSp: Float = 16f) {
        b.isAllCaps = false
        b.setTextColor(textColor)
        b.textSize = textSp
        b.typeface = Typeface.DEFAULT_BOLD
        b.stateListAnimator = null
        b.background = ripple(bg, radiusDp)
        b.minHeight = dp(heightDp)
        b.minimumHeight = dp(heightDp)
    }

    private fun lp(top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(top) }

    private fun label(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(cSub)
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        letterSpacing = 0.08f
    }

    private fun setDownloadEnabled(on: Boolean) {
        button.isEnabled = on
        button.alpha = if (on) 1f else 0.45f
    }

    private fun buildUi() {
        window.statusBarColor = cBg
        window.navigationBarColor = cBg
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(28))
        }

        // Tiêu đề + logo
        val logoBox = FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(cAccent, cAccent2))
                .apply { cornerRadius = dp(16).toFloat() }
        }
        val logoImg = ImageView(this).apply { setImageResource(R.drawable.ic_launcher_foreground) }
        logoBox.addView(logoImg, FrameLayout.LayoutParams(dp(88), dp(88), Gravity.CENTER))

        val title = TextView(this).apply {
            text = "Video Downloader"
            setTextColor(cText)
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
        }
        val subtitle = TextView(this).apply {
            text = "TikTok · Douyin · YouTube — không watermark"
            setTextColor(cSub)
            textSize = 13f
        }
        val titleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleBox.addView(title)
        titleBox.addView(subtitle)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(logoBox, LinearLayout.LayoutParams(dp(56), dp(56)))
        header.addView(titleBox, LinearLayout.LayoutParams(0, wrap, 1f).apply { marginStart = dp(14) })
        root.addView(header, lp())

        // Thẻ nhập link
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(cCard, 18, cStroke)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        input = EditText(this).apply {
            hint = "Dán link TikTok / Douyin / YouTube"
            setHintTextColor(Color.parseColor("#5C6577"))
            setTextColor(cText)
            textSize = 15f
            background = null
            minLines = 3
            gravity = Gravity.TOP
            setPadding(0, dp(8), 0, dp(8))
        }
        val pasteButton = Button(this).apply {
            text = "Dán"
            setOnClickListener { pasteFromClipboard() }
        }
        styleButton(pasteButton, rounded(Color.TRANSPARENT, 12, cStroke), cText, 12, 44, 15f)
        val clearButton = Button(this).apply {
            text = "Xóa"
            setOnClickListener { input.setText("") }
        }
        styleButton(clearButton, rounded(Color.TRANSPARENT, 12, cStroke), cText, 12, 44, 15f)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(pasteButton, LinearLayout.LayoutParams(0, wrap, 1f).apply { marginEnd = dp(8) })
        row.addView(clearButton, LinearLayout.LayoutParams(0, wrap, 1f))
        card.addView(label("LINK VIDEO"))
        card.addView(input, lp(4))
        card.addView(row, lp(4))
        root.addView(card, lp(22))

        // Tùy chọn
        audioOnly = CheckBox(this).apply {
            text = "Chỉ tải âm thanh (MP3)"
            setTextColor(cText)
            buttonTintList = ColorStateList.valueOf(cAccent)
        }
        root.addView(audioOnly, lp(10))

        // Nút chính
        button = Button(this).apply {
            text = "Tải xuống"
            setOnClickListener { startDownload() }
        }
        styleButton(button, gradient(16), Color.WHITE, 16, 56, 17f)
        setDownloadEnabled(false)
        root.addView(button, lp(10))

        stopButton = Button(this).apply {
            text = "Dừng tải"
            visibility = View.GONE
            setOnClickListener { stopDownload() }
        }
        styleButton(stopButton, rounded(cDanger, 16), Color.WHITE, 16, 52, 16f)
        root.addView(stopButton, lp(10))

        // Tiến trình + trạng thái
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(cAccent)
            progressBackgroundTintList = ColorStateList.valueOf(cStroke)
        }
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply { topMargin = dp(18) })

        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(cCard, 16, cStroke)
            setPadding(dp(16), dp(12), dp(16), dp(14))
        }
        status = TextView(this).apply {
            text = "Đang khởi tạo..."
            setTextColor(cText)
            textSize = 14f
            setTextIsSelectable(true)
        }
        statusCard.addView(label("TRẠNG THÁI"))
        statusCard.addView(status, lp(6))
        root.addView(statusCard, lp(14))

        // Nút xác minh Douyin
        cookieButton = Button(this).apply {
            text = "Xác minh / đăng nhập Douyin (làm 1 lần nếu Douyin báo lỗi)"
            setOnClickListener { openCookieDialog() }
        }
        styleButton(cookieButton, rounded(Color.TRANSPARENT, 14, cStroke), cSub, 14, 48, 13f)
        root.addView(cookieButton, lp(18))

        val downloadScroll = ScrollView(this).apply {
            setBackgroundColor(cBg)
            isFillViewport = true
            addView(root)
        }
        val fileScroll = ScrollView(this).apply {
            setBackgroundColor(cBg)
            isFillViewport = true
        }
        val content = FrameLayout(this).apply {
            addView(downloadScroll, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            fileScroll.visibility = View.GONE
            addView(fileScroll, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val tabDownload = Button(this).apply { text = "Tải video" }
        val tabFiles = Button(this).apply { text = "Tệp đã tải" }
        styleButton(tabDownload, gradient(12), Color.WHITE, 12, 44, 14f)
        styleButton(tabFiles, rounded(cCard, 12, cStroke), cText, 12, 44, 14f)
        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(tabDownload, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(6) })
            addView(tabFiles, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(6) })
        }
        tabDownload.setOnClickListener {
            downloadScroll.visibility = View.VISIBLE
            fileScroll.visibility = View.GONE
            tabDownload.background = ripple(gradient(12), 12)
            tabFiles.background = ripple(rounded(cCard, 12, cStroke), 12)
        }
        tabFiles.setOnClickListener {
            downloadScroll.visibility = View.GONE
            fileScroll.visibility = View.VISIBLE
            tabFiles.background = ripple(gradient(12), 12)
            tabDownload.background = ripple(rounded(cCard, 12, cStroke), 12)
            buildFileManager(fileScroll)
        }
        val main = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(8))
            setBackgroundColor(cBg)
            addView(tabs)
            addView(content, LinearLayout.LayoutParams(0, 0, 1f))
        }
        setContentView(main)
    }

    // ---------------------------------------------------------------- Quản lý tệp đã tải

    private fun buildFileManager(scroll: ScrollView) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(12), dp(8), dp(20))
        }
        val heading = TextView(this).apply {
            text = "Video / âm thanh đã tải"
            setTextColor(cText); textSize = 20f; typeface = Typeface.DEFAULT_BOLD
        }
        panel.addView(heading)
        val refresh = Button(this).apply {
            text = "Làm mới danh sách"
            setOnClickListener { buildFileManager(scroll) }
        }
        styleButton(refresh, rounded(cCard, 12, cStroke), cText, 12, 44, 14f)
        panel.addView(refresh, lp(8))
        val browse = Button(this).apply {
            text = "Mở / chọn thư mục Movies/VideoDL"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                val folderUri = android.provider.DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents", "primary:Movies/VideoDL")
                intent.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, folderUri)
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                try { startActivity(intent) } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "Không mở được trình quản lý tệp", Toast.LENGTH_SHORT).show()
                }
            }
        }
        styleButton(browse, rounded(Color.TRANSPARENT, 12, cStroke), cSub, 12, 44, 13f)
        panel.addView(browse, lp(6))

        val items = queryDownloadedItems()
        panel.addView(TextView(this).apply {
            text = if (items.isEmpty()) "Chưa có tệp nào. Video tải về nằm trong Movies/VideoDL." else "Có ${items.size} tệp"
            setTextColor(cSub); textSize = 13f
        }, lp(12))
        items.forEach { item ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(cCard, 14, cStroke)
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            val name = TextView(this).apply {
                text = item.name; setTextColor(cText); textSize = 14f; typeface = Typeface.DEFAULT_BOLD
            }
            val meta = TextView(this).apply {
                text = "${item.kind} · ${android.text.format.Formatter.formatFileSize(this@MainActivity, item.size)}"
                setTextColor(cSub); textSize = 12f
            }
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val open = Button(this).apply {
                text = "Mở"
                setOnClickListener { openDownloaded(item.uri, item.mime) }
            }
            val share = Button(this).apply {
                text = "Chia sẻ"
                setOnClickListener {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = item.mime; putExtra(Intent.EXTRA_STREAM, item.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(send, "Chia sẻ tệp"))
                }
            }
            val delete = Button(this).apply {
                text = "Xóa"
                setOnClickListener {
                    androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle("Xóa tệp?")
                        .setMessage(item.name)
                        .setNegativeButton("Hủy", null)
                        .setPositiveButton("Xóa") { _, _ ->
                            try {
                                contentResolver.delete(item.uri, null, null)
                                Toast.makeText(this@MainActivity, "Đã xóa", Toast.LENGTH_SHORT).show()
                                buildFileManager(scroll)
                            } catch (e: Exception) {
                                Toast.makeText(this@MainActivity, "Không xóa được: ${e.message}", Toast.LENGTH_LONG).show()
                            }
                        }.show()
                }
            }
            listOf(open, share, delete).forEach { b ->
                styleButton(b, rounded(Color.TRANSPARENT, 10, cStroke), cText, 10, 40, 12f)
                actions.addView(b, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(4) })
            }
            card.addView(name); card.addView(meta, lp(3)); card.addView(actions, lp(8))
            panel.addView(card, lp(8))
        }
        scroll.removeAllViews()
        scroll.addView(panel)
    }

    private data class DownloadedItem(val uri: android.net.Uri, val name: String, val mime: String, val size: Long, val kind: String)

    private fun queryDownloadedItems(): List<DownloadedItem> {
        val result = mutableListOf<DownloadedItem>()
        val videoProjection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE)
        val audioProjection = videoProjection
        val collections = listOf(
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to "Video",
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to "Âm thanh"
        )
        collections.forEach { (collection, kind) ->
            val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
            val args = arrayOf("%VideoDL%")
            try {
                contentResolver.query(collection, videoProjection, selection, args,
                    "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { c ->
                    val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val mimeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                    val sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    while (c.moveToNext()) {
                        val uri = android.content.ContentUris.withAppendedId(collection, c.getLong(idCol))
                        result.add(DownloadedItem(uri, c.getString(nameCol) ?: "Tệp", c.getString(mimeCol) ?: "*/*",
                            c.getLong(sizeCol), kind))
                    }
                }
            } catch (_: Exception) {}
        }
        return result.sortedByDescending { it.name.lowercase() }
    }

    private fun openDownloaded(uri: android.net.Uri, mime: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Không có ứng dụng phù hợp để mở tệp", Toast.LENGTH_SHORT).show()
        }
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

    // ---------------------------------------------------------------- Xác minh / cookies Douyin

    private fun openCookieDialog() {
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cBg)
        }
        val info = TextView(this).apply {
            text = "Hoàn thành xác minh của Douyin nếu trang yêu cầu (kéo thanh trượt / chọn hình). " +
                "Khi trang đã hiện bình thường, bấm \"Xong\". Chỉ cần làm 1 lần."
            setTextColor(cText)
            textSize = 14f
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = desktopUa
            webViewClient = WebViewClient()
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            loadUrl("https://www.douyin.com")
        }
        val done = Button(this).apply {
            text = "Xong"
            setOnClickListener {
                val n = saveCookies()
                CookieManager.getInstance().flush()
                Toast.makeText(
                    this@MainActivity,
                    if (n > 0) "Đã lưu phiên Douyin. Hãy thử tải lại!" else "Chưa có dữ liệu, đợi trang tải xong rồi thử lại",
                    Toast.LENGTH_LONG
                ).show()
                if (n > 0) dialog.dismiss()
            }
        }
        styleButton(done, gradient(0), Color.WHITE, 0, 54, 16f)
        layout.addView(info)
        layout.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        layout.addView(done, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        dialog.setContentView(layout)
        dialog.setOnDismissListener { web.destroy() }
        dialog.show()
    }

    private fun saveCookies(): Int {
        val cm = CookieManager.getInstance()
        val domains = listOf("https://www.douyin.com", "https://douyin.com", "https://www.iesdouyin.com")
        val sb = StringBuilder("# Netscape HTTP Cookie File\\n")
        var n = 0
        domains.forEach { url ->
            val domain = when {
                url.contains("iesdouyin") -> ".iesdouyin.com"
                else -> ".douyin.com"
            }
            val raw = cm.getCookie(url) ?: return@forEach
            raw.split(";").forEach { part ->
                val kv = part.trim()
                val idx = kv.indexOf('=')
                if (idx > 0) {
                    val name = kv.substring(0, idx).trim()
                    val value = kv.substring(idx + 1).trim()
                    if (name.isNotEmpty()) {
                        // Netscape format: domain, include-subdomains, path, secure, expiry, name, value
                        sb.append(domain).append("\\tTRUE\\t/\\tTRUE\\t0\\t")
                            .append(name).append('\\t').append(value).append('\\n')
                        n++
                    }
                }
            }
        }
        if (n > 0) File(filesDir, "cookies.txt").writeText(sb.toString())
        return n
    }

    // ---------------------------------------------------------------- Douyin: HTTP

    private class DouyinVideo(val id: String, val title: String, val playUrl: String)

    /** Mở URL, tự theo dõi chuyển hướng (kể cả https -> http), gửi kèm cookies của WebView nếu có. */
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
            try {
                val ck = CookieManager.getInstance().getCookie(current)
                if (!ck.isNullOrEmpty()) conn.setRequestProperty("Cookie", ck)
            } catch (_: Exception) {}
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
        if (loader == null) return "không có loaderData"
        for (key in loader.keys()) {
            val page = loader.optJSONObject(key)
            sb.append("[").append(key).append("] ")
            if (page == null) { sb.append("null; "); continue }
            val vi = page.optJSONObject("videoInfoRes")
            if (vi != null) {
                sb.append("item_list=").append(vi.optJSONArray("item_list")?.length() ?: -1).append("; ")
            } else {
                sb.append("không có videoInfoRes; ")
            }
        }
        return sb.toString().take(200)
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

        try {
            val body = httpGet("https://www.iesdouyin.com/web/api/v2/aweme/iteminfo/?item_ids=$id").second
            val json = JSONObject(body)
            videoFromJson(json, id)?.let { return it }
            notes.add("API: item_list=${json.optJSONArray("item_list")?.length() ?: -1}")
        } catch (e: Exception) {
            if (cancelled) throw e
            notes.add("API: không có dữ liệu")
        }
        throw IOException("Không đọc được dữ liệu video. " + notes.joinToString(" | "))
    }

    // ---------------------------------------------------------------- Douyin: cách 2 (trình duyệt ngầm, xác thực đúng video)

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

    /** Tìm object chi tiết video có đúng mã (awemeId / aweme_id) — để không nhầm sang video khác hay quảng cáo. */
    private fun findAwemeById(node: Any?, id: String): JSONObject? {
        when (node) {
            is JSONObject -> {
                val aid = node.optString("awemeId").ifEmpty { node.optString("aweme_id") }
                if (aid == id && node.optJSONObject("video") != null) return node
                for (k in node.keys()) findAwemeById(node.opt(k), id)?.let { return it }
            }
            is JSONArray -> for (i in 0 until node.length()) findAwemeById(node.opt(i), id)?.let { return it }
        }
        return null
    }

    /** Thu thập mọi link phát (gồm các mức chất lượng) trong object "video". */
    private fun collectPlayUrls(node: Any?, out: MutableList<String>) {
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
                    collectPlayUrls(v, out)
                }
            }
            is JSONArray -> for (i in 0 until node.length()) collectPlayUrls(node.opt(i), out)
        }
    }

    private fun collectUris(node: Any?, out: MutableSet<String>) {
        when (node) {
            is JSONObject -> for (k in node.keys()) {
                val v = node.opt(k)
                if (k == "uri" && v is String && Regex("v[0-9a-z]{18,}").matches(v)) out.add(v)
                collectUris(v, out)
            }
            is JSONArray -> for (i in 0 until node.length()) collectUris(node.opt(i), out)
        }
    }

    private fun absorbDetail(d: JSONObject, urls: MutableList<String>, ids: MutableSet<String>): String? {
        val video = d.optJSONObject("video") ?: return null
        val tmp = mutableListOf<String>()
        collectPlayUrls(video, tmp)
        tmp.map { normUrl(it) }.filter { looksLikeVideoUrl(it) }.forEach { urls.add(it) }
        collectUris(video, ids)
        return d.optString("desc")
    }

    /**
     * Lấy thông tin video qua trình duyệt nhúng chạy NGẦM (không hiện gì).
     * Chỉ nhận dữ liệu có ĐÚNG mã video bạn dán, nên không thể tải nhầm quảng cáo.
     */
    private fun fetchViaWebView(id: String): WebResult {
        setStatus("Douyin - cách 2: đang lấy thông tin video (chạy ngầm, có thể mất ~30 giây)...")
        runWebStage(id, 40)?.let { return it }
        if (cancelled) throw IOException("cancelled")
        throw IOException(
            "Douyin chưa trả dữ liệu video (có thể đang yêu cầu xác minh). " +
                "Bấm nút \"Xác minh / đăng nhập Douyin\" bên dưới, hoàn thành 1 lần rồi tải lại."
        )
    }

    private fun runWebStage(id: String, timeoutSec: Long): WebResult? {
        val latch = CountDownLatch(1)
        val urls = mutableListOf<String>()
        val videoIds = linkedSetOf<String>()
        var title: String? = null
        var rdDone = false
        var webRef: WebView? = null
        val endAt = System.currentTimeMillis() + timeoutSec * 1000

        // Gọi API chi tiết video ngay trong trang (trang tự ký yêu cầu), đồng thời kiểm tra dữ liệu RENDER_DATA.
        val fetchUrl = "/aweme/v1/web/aweme/detail/?device_platform=webapp&aid=6383&channel=channel_pc_web&aweme_id=$id"
        val jsPoll = "(function(){try{" +
            "if(location.hostname.indexOf('douyin.com')>=0&&document.readyState==='complete'){" +
            "var st=window.__vdState||0;" +
            "if(st===0||(st===3&&(window.__vdTries||0)<3)){" +
            "window.__vdState=1;window.__vdTries=(window.__vdTries||0)+1;window.__vdres='';" +
            "fetch('" + fetchUrl + "',{credentials:'include'})" +
            ".then(function(r){return r.text();})" +
            ".then(function(t){window.__vdres=t;window.__vdState=2;})" +
            ".catch(function(){window.__vdState=3;});}}" +
            "}catch(e){}" +
            "var out='';" +
            "if(window.__vdState===2){out=window.__vdres||'';window.__vdres='';window.__vdState=out?4:3;}" +
            "return JSON.stringify({rd:!!document.getElementById('RENDER_DATA'),api:out});})()"
        val jsRd = "(function(){try{var e=document.getElementById('RENDER_DATA');" +
            "return e?decodeURIComponent(e.textContent):'';}catch(x){return '';}})()"

        runOnUiThread {
            val web = WebView(this).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = true  // không cần phát video
                settings.userAgentString = desktopUa
                webViewClient = WebViewClient()
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                loadUrl("https://www.douyin.com/video/$id")
            }
            webRef = web
            // Ẩn hoàn toàn: đặt ngoài màn hình
            addContentView(web, ViewGroup.LayoutParams(1280, 720))
            web.translationX = -4000f

            val handler = Handler(Looper.getMainLooper())
            val poll = object : Runnable {
                override fun run() {
                    if (cancelled || latch.count == 0L || System.currentTimeMillis() > endAt) {
                        latch.countDown(); return
                    }
                    web.evaluateJavascript(jsPoll) { raw ->
                        var hasRd = false
                        try {
                            val o = JSONObject(jsString(raw).ifEmpty { "{}" })
                            hasRd = o.optBoolean("rd")
                            val api = o.optString("api")
                            if (api.isNotEmpty()) {
                                val d = JSONObject(api).optJSONObject("aweme_detail")
                                if (d != null && d.optString("aweme_id") == id) {
                                    absorbDetail(d, urls, videoIds)?.let { title = it }
                                }
                            }
                        } catch (_: Exception) {}

                        if (urls.isNotEmpty()) {
                            latch.countDown()
                        } else if (hasRd && !rdDone) {
                            rdDone = true
                            web.evaluateJavascript(jsRd) { raw2 ->
                                try {
                                    val d = findAwemeById(JSONObject(jsString(raw2)), id)
                                    if (d != null) absorbDetail(d, urls, videoIds)?.let { title = it }
                                } catch (_: Exception) {}
                                if (urls.isNotEmpty()) latch.countDown() else handler.postDelayed(this, 1000)
                            }
                        } else {
                            handler.postDelayed(this, 1000)
                        }
                    }
                }
            }
            handler.postDelayed(poll, 3000)
        }

        latch.await(timeoutSec + 10, TimeUnit.SECONDS)
        runOnUiThread {
            saveCookies()
            CookieManager.getInstance().flush()
            webRef?.let { (it.parent as? ViewGroup)?.removeView(it); it.destroy() }
        }
        if (cancelled) throw IOException("cancelled")

        val all = urls.distinct()
        if (all.isEmpty()) return null
        all.forEach { u -> Regex("video_id=([0-9A-Za-z]{10,})").find(u)?.let { videoIds.add(it.groupValues[1]) } }
        return WebResult(all, videoIds, title)
    }

    private fun buildCandidates(w: WebResult): List<Cand> {
        val list = mutableListOf<Cand>()
        w.urls.take(6).forEach { list.add(Cand(it, desktopUa)) }
        for (vid in w.videoIds.take(2)) {
            for (r in listOf("1080p", "720p")) {
                list.add(Cand("https://aweme.snssdk.com/aweme/v1/play/?video_id=$vid&ratio=$r&line=0", mobileUa))
            }
        }
        w.urls.drop(6).forEach { list.add(Cand(it, desktopUa)) }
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
        val wantAudio = audioOnly.isChecked
        cancelled = false
        setDownloadEnabled(false)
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
                        val safeTitle = v.title.replace(Regex("[^\\p{L}\\p{N} _\\-()]"), "").trim().take(70).ifEmpty { "douyin" }
                        downloadDirect(v.playUrl, File(dir, "$safeTitle [${v.id}].mp4"), onProgress = progress)
                        done = true
                    } catch (e: Exception) {
                        if (cancelled) throw e
                        errors.add("Cách 1: ${e.message}")
                        dir.listFiles()?.forEach { f -> f.delete() }
                    }

                    // Cách 2: trình duyệt ngầm, chỉ nhận video đúng mã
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
                            addOption("--referer", "https://www.douyin.com/")
                            addOption("--extractor-args", "douyin:verify_fp=0")
                        }
                        if (wantAudio) {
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
                    setDownloadEnabled(true)
                    stopButton.visibility = View.GONE
                }
            }
        }
    }
}
