package com.example.vidl

import android.Manifest
import android.app.Dialog
import android.app.RecoverableSecurityException
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.text.TextUtils
import android.text.format.DateFormat
import android.text.format.Formatter
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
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

// ---------------------------------------------------------------- JavaScript chạy trong trang Douyin

/** Chèn từ đầu trang: ghi lại phản hồi của chính trang khi nó tự gọi API chi tiết video. */
private const val JS_HOOK = """
(function(){
  if(window.__vdHooked) return;
  window.__vdHooked=1; window.__vdLog=[]; window.__vdCap='';
  function short(u){ try{ return String(u).split('?')[0].replace(/^https?:\/\/[^\/]+/,'').slice(-40); }catch(e){ return '?'; } }
  function push(s){ try{ window.__vdLog.push(s); if(window.__vdLog.length>40) window.__vdLog.shift(); }catch(e){} }
  var of=window.fetch;
  if(of){
    window.fetch=function(){
      var a=arguments; var u=(a[0]&&a[0].url)||a[0]; var su=String(u);
      if(su.indexOf('/aweme/')>=0) push('>'+short(su));
      return of.apply(this,a).then(function(r){
        try{
          if(su.indexOf('/aweme/')>=0){
            r.clone().text().then(function(t){
              push(short(su)+':'+r.status+':'+t.length);
              if(su.indexOf('aweme/detail')>=0 && t.length>50) window.__vdCap=t;
            });
          }
        }catch(e){}
        return r;
      });
    };
  }
  var oo=XMLHttpRequest.prototype.open, os=XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open=function(m,u){ this.__u=u; return oo.apply(this,arguments); };
  XMLHttpRequest.prototype.send=function(){
    var x=this; var u=String(x.__u||'');
    if(u.indexOf('/aweme/')>=0) push('>'+short(u));
    x.addEventListener('load',function(){
      try{
        if(u.indexOf('/aweme/')>=0){
          var t=(x.responseType===''||x.responseType==='text')?x.responseText:'';
          push(short(u)+':'+x.status+':'+t.length);
          if(u.indexOf('aweme/detail')>=0 && t.length>50) window.__vdCap=t;
        }
      }catch(e){}
    });
    return os.apply(this,arguments);
  };
})();
"""

/** Hỏi trang mỗi giây: có dữ liệu chi tiết video chưa? (__FETCH__ được thay bằng đường dẫn API). */
private const val JS_POLL = """
(function(){
  try{
    if(__DOFETCH__ && location.hostname.indexOf('douyin.com')>=0 && document.readyState==='complete'){
      var st=window.__vdState||0;
      if(st===0 || (st===3 && (window.__vdTries||0)<3)){
        window.__vdState=1; window.__vdTries=(window.__vdTries||0)+1; window.__vdres='';
        fetch('__FETCH__',{credentials:'include'})
          .then(function(r){return r.text();})
          .then(function(t){window.__vdres=t; window.__vdState=2;})
          .catch(function(){window.__vdState=3;});
      }
    }
  }catch(e){}
  var out='';
  if(window.__vdCap){ out=window.__vdCap; window.__vdCap=''; }
  else if(window.__vdState===2){ out=window.__vdres||''; window.__vdres=''; window.__vdState=out?4:3; }
  return JSON.stringify({rd:!!document.getElementById('RENDER_DATA'),api:out});
})()
"""

private const val JS_RD = """
(function(){
  try{
    var e=document.getElementById('RENDER_DATA');
    return e?decodeURIComponent(e.textContent):'';
  }catch(x){return '';}
})()
"""

/** Thu thập thông tin trang để chẩn đoán khi không lấy được video. */
private const val JS_DIAG = """
(function(){
  try{
    var full=((document.body&&document.body.innerText)||'').replace(/\s+/g,' ');
    var flags=[];
    var cap=false;
    try{
      var els=document.querySelectorAll('[class*="captcha"],[id*="captcha"],iframe[src*="captcha"]');
      for(var i=0;i<els.length;i++){
        var r=els[i].getBoundingClientRect();
        if(r.width>80&&r.height>40){cap=true;break;}
      }
    }catch(e){}
    if(cap) flags.push('captcha');
    if(/验证码|拖动|滑块|安全验证|请完成/.test(full)) flags.push('verifytext');
    if(/视频数据加载中/.test(full)) flags.push('loading');
    var lg=window.__vdLog||[];
    var det=lg.filter(function(s){return s.indexOf('detail')>=0;}).slice(-4);
    return JSON.stringify({
      text:full.slice(0,50), tail:full.slice(-50), flags:flags,
      det:det, log:lg.slice(-3), n:lg.length,
      rd:!!document.getElementById('RENDER_DATA'), st:window.__vdState||0
    });
  }catch(e){return 'diag-error';}
})()
"""

class MainActivity : AppCompatActivity() {

    private lateinit var input: EditText
    private lateinit var audioOnly: CheckBox
    private lateinit var button: Button
    private lateinit var stopButton: Button
    private lateinit var cookieButton: Button
    private lateinit var bar: ProgressBar
    private lateinit var status: TextView
    private lateinit var resultRow: LinearLayout

    private lateinit var downloadPage: LinearLayout
    private lateinit var filesPage: LinearLayout
    private lateinit var tabDl: Button
    private lateinit var tabFiles: Button
    private lateinit var filesList: LinearLayout
    private lateinit var filesSummary: TextView

    @Volatile private var cancelled = false
    @Volatile private var currentProcessId: String? = null
    @Volatile private var lastDouyinId: String? = null
    @Volatile private var lastDiag: String = ""
    @Volatile private var lastGated: Boolean = false
    @Volatile private var lastLoading: Boolean = false
    @Volatile private var lastUserClosed: Boolean = false
    private var lastSaved: FileItem? = null
    private var askedPerm = false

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

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refreshFiles() }
    private val deleteLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { refreshFiles() }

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
            showTab(0)
        }
    }

    // ---------------------------------------------------------------- Giao diện (chung)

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

    private fun smallButton(text: String, color: Int, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            setOnClickListener { onClick() }
            styleButton(this, rounded(Color.TRANSPARENT, 10, cStroke), color, 10, 36, 13f)
            setPadding(dp(6), 0, dp(6), 0)
        }

    private fun lp(top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(top) }

    private fun weightLp(endMarginDp: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(endMarginDp) }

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

        // Thanh tab
        tabDl = Button(this).apply { text = "Tải xuống"; setOnClickListener { showTab(0) } }
        tabFiles = Button(this).apply { text = "Đã tải"; setOnClickListener { showTab(1) } }
        val tabBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabBar.addView(tabDl, weightLp(8))
        tabBar.addView(tabFiles, weightLp())
        root.addView(tabBar, lp(20))

        downloadPage = buildDownloadPage()
        filesPage = buildFilesPage()
        root.addView(downloadPage, lp(16))
        root.addView(filesPage, lp(16))

        setContentView(ScrollView(this).apply {
            setBackgroundColor(cBg)
            isFillViewport = true
            addView(root)
        })
        showTab(0)
    }

    private fun showTab(index: Int) {
        val sel = index == 0
        downloadPage.visibility = if (sel) View.VISIBLE else View.GONE
        filesPage.visibility = if (sel) View.GONE else View.VISIBLE
        styleTab(tabDl, sel)
        styleTab(tabFiles, !sel)
        if (!sel) {
            ensureMediaPermission()
            refreshFiles()
        }
    }

    private fun styleTab(b: Button, selected: Boolean) {
        if (selected) styleButton(b, gradient(12), Color.WHITE, 12, 44, 14f)
        else styleButton(b, rounded(Color.TRANSPARENT, 12, cStroke), cSub, 12, 44, 14f)
    }

    // ---------------------------------------------------------------- Trang "Tải xuống"

    private fun buildDownloadPage(): LinearLayout {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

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
        row.addView(pasteButton, weightLp(8))
        row.addView(clearButton, weightLp())
        card.addView(label("LINK VIDEO"))
        card.addView(input, lp(4))
        card.addView(row, lp(4))
        page.addView(card, lp())

        audioOnly = CheckBox(this).apply {
            text = "Chỉ tải âm thanh (MP3)"
            setTextColor(cText)
            buttonTintList = ColorStateList.valueOf(cAccent)
        }
        page.addView(audioOnly, lp(10))

        button = Button(this).apply {
            text = "Tải xuống"
            setOnClickListener { startDownload() }
        }
        styleButton(button, gradient(16), Color.WHITE, 16, 56, 17f)
        setDownloadEnabled(false)
        page.addView(button, lp(10))

        stopButton = Button(this).apply {
            text = "Dừng tải"
            visibility = View.GONE
            setOnClickListener { stopDownload() }
        }
        styleButton(stopButton, rounded(cDanger, 16), Color.WHITE, 16, 52, 16f)
        page.addView(stopButton, lp(10))

        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(cAccent)
            progressBackgroundTintList = ColorStateList.valueOf(cStroke)
        }
        page.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply { topMargin = dp(18) })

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
        page.addView(statusCard, lp(14))

        // Hàng nút hiện sau khi tải xong: phát video / mở thư mục
        resultRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        val playBtn = Button(this).apply {
            text = "Phát video"
            setOnClickListener { lastSaved?.let { playItem(it) } }
        }
        styleButton(playBtn, gradient(14), Color.WHITE, 14, 48, 15f)
        val folderBtn = Button(this).apply {
            text = "Mở thư mục"
            setOnClickListener { openFolder(lastSaved?.audio ?: false) }
        }
        styleButton(folderBtn, rounded(Color.TRANSPARENT, 14, cStroke), cText, 14, 48, 15f)
        resultRow.addView(playBtn, weightLp(8))
        resultRow.addView(folderBtn, weightLp())
        page.addView(resultRow, lp(12))

        cookieButton = Button(this).apply {
            text = "Xác minh / đăng nhập Douyin (làm 1 lần nếu Douyin báo lỗi)"
            setOnClickListener { openCookieDialog() }
        }
        styleButton(cookieButton, rounded(Color.TRANSPARENT, 14, cStroke), cSub, 14, 48, 13f)
        page.addView(cookieButton, lp(18))
        return page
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

    // ---------------------------------------------------------------- Trang "Đã tải" (quản lý file)

    private class FileItem(
        val uri: Uri, val name: String, val size: Long, val added: Long, val mime: String, val audio: Boolean
    )

    private fun buildFilesPage(): LinearLayout {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        filesSummary = TextView(this).apply {
            text = ""
            setTextColor(cText)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
        }
        top.addView(filesSummary, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(smallButton("Làm mới", cText) { refreshFiles() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        page.addView(top, lp())

        val folders = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val vBtn = Button(this).apply {
            text = "Mở thư mục Video"
            setOnClickListener { openFolder(false) }
        }
        styleButton(vBtn, gradient(12), Color.WHITE, 12, 44, 14f)
        val aBtn = Button(this).apply {
            text = "Mở thư mục Nhạc"
            setOnClickListener { openFolder(true) }
        }
        styleButton(aBtn, rounded(Color.TRANSPARENT, 12, cStroke), cText, 12, 44, 14f)
        folders.addView(vBtn, weightLp(8))
        folders.addView(aBtn, weightLp())
        page.addView(folders, lp(12))

        filesList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(filesList, lp(8))
        return page
    }

    private fun mediaPerms(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    private fun ensureMediaPermission() {
        val missing = mediaPerms().any { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing && !askedPerm) {
            askedPerm = true
            permLauncher.launch(mediaPerms())
        }
    }

    private fun queryFiles(): List<FileItem> {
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
            contentResolver.query(base, proj, MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?", arrayOf(like), null)?.use { c ->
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
        }
        return out.sortedByDescending { it.added }
    }

    private fun refreshFiles() {
        if (!::filesList.isInitialized) return
        lifecycleScope.launch(Dispatchers.IO) {
            val items = try { queryFiles() } catch (e: Exception) { emptyList() }
            withContext(Dispatchers.Main) { renderFiles(items) }
        }
    }

    private fun renderFiles(items: List<FileItem>) {
        filesList.removeAllViews()
        val total = items.sumOf { it.size }
        filesSummary.text =
            if (items.isEmpty()) "Chưa có file nào"
            else "${items.size} file · ${Formatter.formatFileSize(this, total)}"
        if (items.isEmpty()) {
            val empty = TextView(this).apply {
                text = "Video bạn tải sẽ xuất hiện ở đây.\n\nNếu vừa cài lại app mà không thấy file cũ, " +
                    "hãy bấm \"Làm mới\" và cấp quyền truy cập ảnh/video khi được hỏi."
                setTextColor(cSub)
                textSize = 14f
                setPadding(dp(4), dp(12), dp(4), dp(12))
            }
            filesList.addView(empty, lp())
            return
        }
        for (item in items) filesList.addView(fileRow(item), lp(10))
    }

    private fun fileRow(item: FileItem): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(cCard, 16, cStroke)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(cStroke, 12)
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
        }
        card.addView(thumb, LinearLayout.LayoutParams(dp(76), dp(76)))

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val name = TextView(this).apply {
            text = item.name
            setTextColor(cText)
            textSize = 14f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val kind = if (item.audio) "Âm thanh" else "Video"
        val info = TextView(this).apply {
            text = Formatter.formatFileSize(this@MainActivity, item.size) + " · " +
                DateFormat.format("dd/MM HH:mm", item.added * 1000) + " · " + kind
            setTextColor(cSub)
            textSize = 12f
        }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(smallButton("Phát", cText) { playItem(item) }, weightLp(6))
        actions.addView(smallButton("Chia sẻ", cText) { shareItem(item) }, weightLp(6))
        actions.addView(smallButton("Xóa", cDanger) { confirmDelete(item) }, weightLp())
        col.addView(name)
        col.addView(info, lp(2))
        col.addView(actions, lp(8))
        card.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val bmp = contentResolver.loadThumbnail(item.uri, Size(200, 200), null)
                withContext(Dispatchers.Main) { thumb.setImageBitmap(bmp) }
            } catch (_: Exception) {}
        }
        return card
    }

    private fun playItem(item: FileItem) {
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(item.uri, item.mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: Exception) {
            Toast.makeText(this, "Không có ứng dụng nào mở được file này", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareItem(item: FileItem) {
        try {
            val i = Intent(Intent.ACTION_SEND).setType(item.mime)
                .putExtra(Intent.EXTRA_STREAM, item.uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, "Chia sẻ"))
        } catch (e: Exception) {
            Toast.makeText(this, "Không chia sẻ được file này", Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmDelete(item: FileItem) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Xóa file?")
            .setMessage(item.name)
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Xóa") { _, _ -> deleteItem(item) }
            .show()
    }

    private fun deleteItem(item: FileItem) {
        try {
            contentResolver.delete(item.uri, null, null)
            if (lastSaved?.uri == item.uri) {
                lastSaved = null
                resultRow.visibility = View.GONE
            }
            refreshFiles()
        } catch (e: SecurityException) {
            // File do bản cài trước tạo ra: cần người dùng xác nhận xóa
            try {
                val sender = if (Build.VERSION.SDK_INT >= 30) {
                    MediaStore.createDeleteRequest(contentResolver, listOf(item.uri)).intentSender
                } else {
                    (e as? RecoverableSecurityException)?.userAction?.actionIntent?.intentSender
                }
                if (sender != null) {
                    deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
                } else {
                    Toast.makeText(this, "Không xóa được file này", Toast.LENGTH_SHORT).show()
                }
            } catch (e2: Exception) {
                Toast.makeText(this, "Không xóa được file này", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Mở thư mục Movies/VideoDL (hoặc Music/VideoDL) bằng ứng dụng quản lý file của máy. */
    private fun openFolder(audio: Boolean) {
        val rel = (if (audio) "Music" else "Movies") + "/VideoDL"
        val docUri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$rel")
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(docUri, DocumentsContract.Document.MIME_TYPE_DIR)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: Exception) {
            try {
                startActivity(
                    Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                        .putExtra(DocumentsContract.EXTRA_INITIAL_URI, docUri)
                )
            } catch (e2: Exception) {
                Toast.makeText(this, "Thư mục: $rel (trong bộ nhớ trong của máy)", Toast.LENGTH_LONG).show()
            }
        }
    }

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

    // ---------------------------------------------------------------- Xác minh / đăng nhập Douyin

    private fun openCookieDialog() {
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cBg)
        }
        val info = TextView(this).apply {
            text = "Nếu Douyin yêu cầu xác minh hoặc đăng nhập, hãy hoàn thành trên trang này. " +
                "Khi video hiện bình thường, bấm \"Xong\", rồi quay lại bấm Tải xuống. Chỉ cần làm 1 lần."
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
            val vid = lastDouyinId
            loadUrl(if (vid != null) "https://www.douyin.com/video/$vid" else "https://www.douyin.com")
        }
        val done = Button(this).apply {
            text = "Xong"
            setOnClickListener {
                val n = saveCookies()
                CookieManager.getInstance().flush()
                Toast.makeText(
                    this@MainActivity,
                    if (n > 0) "Đã lưu phiên Douyin. Hãy bấm Tải xuống lại!" else "Chưa có dữ liệu, đợi trang tải xong rồi thử lại",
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

    /** Mở URL, tự theo dõi chuyển hướng (kể cả https -> http), gửi kèm cookies của WebView nếu có. */
    private fun openConn(
        url: String, referer: String? = null, ua: String = mobileUa, cookie: String? = null
    ): HttpURLConnection {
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
            if (cookie != null) {
                conn.setRequestProperty("Cookie", cookie)
            } else {
                try {
                    val ck = CookieManager.getInstance().getCookie(current)
                    if (!ck.isNullOrEmpty()) conn.setRequestProperty("Cookie", ck)
                } catch (_: Exception) {}
            }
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

    private fun diagnose(json: JSONObject): String {
        val sb = StringBuilder()
        val loader = json.optJSONObject("loaderData") ?: return "không có loaderData"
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

    private fun summarizeDiag(raw: String) {
        try {
            val o = JSONObject(raw)
            val flags = o.optJSONArray("flags")
            val fl = mutableListOf<String>()
            if (flags != null) for (i in 0 until flags.length()) fl.add(flags.optString(i))
            lastGated = fl.contains("captcha") || fl.contains("verifytext")
            lastLoading = fl.contains("loading")
            fun list(key: String): String {
                val a = o.optJSONArray(key) ?: return ""
                val l = mutableListOf<String>()
                for (i in 0 until a.length()) l.add(a.optString(i))
                return l.joinToString(" ")
            }
            lastDiag = ("cờ=" + fl.joinToString(",") + "; rd=" + o.optBoolean("rd") + "; api=" + o.optInt("st") +
                "; số yêu cầu=" + o.optInt("n") + "; detail=[" + list("det") + "]; cuối=[" + list("log") + "]" +
                "; đầu=\"" + o.optString("text") + "\"; đuôi=\"" + o.optString("tail") + "\"").take(560)
        } catch (e: Exception) {
            lastDiag = raw.take(200)
        }
    }

    /**
     * Lấy thông tin video qua trình duyệt nhúng.
     * Bước 1 chạy NGẦM. Nếu Douyin không trả dữ liệu, bước 2 mở cửa sổ để bạn hoàn thành xác minh (nếu có);
     * app tự lấy video và đóng cửa sổ ngay khi dữ liệu về. Chỉ nhận dữ liệu có ĐÚNG mã video bạn dán.
     */
    private fun fetchViaWebView(id: String): WebResult {
        setStatus("Douyin - cách 2: đang lấy thông tin video (chạy ngầm, ~20 giây)...")
        runWebStage(id, false, 20)?.let { return it }
        if (cancelled) throw IOException("cancelled")
        setStatus("Douyin - cách 2: mở cửa sổ Douyin. Nếu thấy yêu cầu xác minh, hãy hoàn thành; app sẽ tự lấy video khi xong...")
        runWebStage(id, true, 180)?.let { return it }
        if (cancelled) throw IOException("cancelled")
        val msg = when {
            lastUserClosed -> "Bạn đã đóng cửa sổ trước khi Douyin trả dữ liệu video."
            lastGated -> "Douyin yêu cầu xác minh nhưng chưa hoàn thành."
            lastLoading -> "Trang Douyin kẹt ở bước \"đang tải dữ liệu video\" (không thấy yêu cầu xác minh)."
            else -> "Douyin chưa trả dữ liệu video."
        }
        throw IOException("$msg [Chẩn đoán: $lastDiag]")
    }

    private fun runWebStage(id: String, visible: Boolean, timeoutSec: Long): WebResult? {
        val latch = CountDownLatch(1)
        val urls = mutableListOf<String>()
        val videoIds = linkedSetOf<String>()
        var title: String? = null
        var rdDone = false
        var webRef: WebView? = null
        var dialogRef: Dialog? = null
        var closedByUser = false
        val endAt = System.currentTimeMillis() + timeoutSec * 1000
        lastDiag = ""
        lastGated = false
        lastLoading = false
        lastUserClosed = false

        val hookOk = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        // Có hook thì chỉ lắng nghe yêu cầu của chính trang; không tự gọi API (dễ bị treo).
        val fetchUrl = "/aweme/v1/web/aweme/detail/?device_platform=webapp&aid=6383&channel=channel_pc_web&aweme_id=$id"
        val jsPoll = JS_POLL.replace("__FETCH__", fetchUrl).replace("__DOFETCH__", if (hookOk) "false" else "true")

        runOnUiThread {
            val web = WebView(this).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = true  // không cần phát video
                settings.userAgentString = desktopUa
                webViewClient = WebViewClient()
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            }
            if (hookOk) {
                try { WebViewCompat.addDocumentStartJavaScript(web, JS_HOOK, setOf("*")) } catch (_: Exception) {}
            }
            web.loadUrl("https://www.douyin.com/video/$id")
            webRef = web

            if (visible) {
                val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
                val layout = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(cBg)
                }
                val info = TextView(this).apply {
                    text = "Douyin có thể yêu cầu xác minh (kéo thanh trượt / chọn hình). Hãy hoàn thành nếu thấy — " +
                        "app sẽ tự lấy video và đóng cửa sổ này. Mẹo: đăng nhập Douyin một lần có thể giúp lần sau ít phải xác minh hơn."
                    setTextColor(cText)
                    textSize = 13f
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                }
                val reloadBtn = Button(this).apply {
                    text = "Tải lại trang"
                    setOnClickListener { web.reload() }
                }
                styleButton(reloadBtn, rounded(Color.TRANSPARENT, 0, cStroke), cText, 0, 50, 14f)
                val cancelBtn = Button(this).apply {
                    text = "Hủy"
                    setOnClickListener { dialog.dismiss() }
                }
                styleButton(cancelBtn, rounded(cDanger, 0), Color.WHITE, 0, 50, 14f)
                val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                btnRow.addView(reloadBtn, weightLp())
                btnRow.addView(cancelBtn, weightLp())
                layout.addView(info)
                layout.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
                layout.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                dialog.setContentView(layout)
                dialog.setOnDismissListener {
                    if (urls.isEmpty()) closedByUser = true
                    latch.countDown()
                }
                dialog.show()
                dialogRef = dialog
            } else {
                // Ẩn hoàn toàn: đặt ngoài màn hình
                addContentView(web, ViewGroup.LayoutParams(1280, 720))
                web.translationX = -4000f
            }

            val handler = Handler(Looper.getMainLooper())
            val poll = object : Runnable {
                override fun run() {
                    if (cancelled || latch.count == 0L) { latch.countDown(); return }
                    if (System.currentTimeMillis() > endAt) {
                        web.evaluateJavascript(JS_DIAG) { raw ->
                            summarizeDiag(jsString(raw))
                            latch.countDown()
                        }
                        return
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
                            web.evaluateJavascript(JS_RD) { raw2 ->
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

        latch.await(timeoutSec + 15, TimeUnit.SECONDS)
        lastUserClosed = closedByUser
        runOnUiThread {
            saveCookies()
            CookieManager.getInstance().flush()
            try { dialogRef?.dismiss() } catch (_: Exception) {}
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

    private fun probeSize(c: Cand, cookie: String?): Long = try {
        val conn = openConn(c.url, "https://www.douyin.com/", c.ua, cookie)
        val n = conn.contentLengthLong
        conn.disconnect()
        n
    } catch (e: Exception) {
        if (cancelled) throw IOException("cancelled")
        -1L
    }

    /** Hỏi dung lượng từng bản và chọn bản lớn nhất (thường là chất lượng cao nhất). */
    private fun pickBest(cands: List<Cand>, cookie: String?): Pair<Cand, Long>? {
        var best: Cand? = null
        var bestSize = -1L
        for (c in cands) {
            val size = probeSize(c, cookie)
            if (size > bestSize) { best = c; bestSize = size }
        }
        val b = best ?: return null
        return if (bestSize > 50_000) Pair(b, bestSize) else null
    }

    private fun downloadDirect(
        url: String, target: File, referer: String? = null, ua: String = mobileUa, cookie: String? = null,
        onProgress: (Int) -> Unit
    ) {
        val conn = openConn(url, referer, ua, cookie)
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

    // ---------------------------------------------------------------- Douyin: ttwid (cookie ẩn danh, không cần tài khoản)

    private val ttwidBody =
        "{\"region\":\"cn\",\"aid\":1768,\"needFid\":false,\"service\":\"www.ixigua.com\"," +
            "\"migrate_info\":{\"ticket\":\"\",\"source\":\"node\"},\"cbUrlProtocol\":\"https\",\"union\":true}"

    private fun registerTtwid(): String {
        val conn = URL("https://ttwid.bytedance.com/ttwid/union/register/").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("User-Agent", mobileUa)
        conn.outputStream.use { it.write(ttwidBody.toByteArray(Charsets.UTF_8)) }
        if (conn.responseCode != 200) throw IOException("đăng ký ttwid lỗi HTTP ${conn.responseCode}")
        try { conn.inputStream.use { it.readBytes() } } catch (_: Exception) {}
        for ((k, v) in conn.headerFields) {
            if (k != null && k.equals("set-cookie", true)) {
                for (c in v) Regex("ttwid=([^;]+)").find(c)?.let { return it.groupValues[1] }
            }
        }
        throw IOException("máy chủ không trả ttwid")
    }

    /** ttwid dùng được khoảng 1 năm; lưu lại để lần sau khỏi đăng ký. */
    private fun ttwid(): String {
        val f = File(filesDir, "ttwid.txt")
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < 150L * 24 * 3600 * 1000) {
            val v = f.readText().trim()
            if (v.isNotEmpty()) return v
        }
        val v = registerTtwid()
        f.writeText(v)
        return v
    }

    /**
     * Cách 1: trang chia sẻ dành cho di động (iesdouyin.com).
     * Trang này dựng sẵn link video trong HTML, chỉ cần cookie ttwid ẩn danh — không cần đăng nhập,
     * không cần chữ ký a_bogus như API web của Douyin (thứ khiến yt-dlp luôn bị 403).
     */
    private fun resolveDouyinShare(id: String, cookie: String): WebResult {
        val conn = openConn(
            "https://www.iesdouyin.com/share/video/$id/",
            referer = "https://www.iesdouyin.com/", ua = mobileUa, cookie = cookie
        )
        val html = conn.inputStream.bufferedReader().use { it.readText() }
        val m = Regex("window\\._ROUTER_DATA\\s*=\\s*").find(html)
            ?: throw IOException("trang chia sẻ không có dữ liệu (${html.length} ký tự)")
        val start = m.range.last + 1
        val end = html.indexOf("</script>", start)
        if (end < 0) throw IOException("dữ liệu trang bị cắt")
        val json = JSONObject(html.substring(start, end).trim().removeSuffix(";"))

        val item = findItem(json) ?: throw IOException("không có dữ liệu video (" + diagnose(json) + ")")
        val urls = mutableListOf<String>()
        val ids = linkedSetOf<String>()
        val title = absorbDetail(item, urls, ids)
        if (urls.isEmpty()) throw IOException("không có link phát trong dữ liệu")
        // playwm = bản có watermark, play = bản gốc
        return WebResult(urls.map { it.replace("playwm", "play") }.distinct(), ids, title)
    }

    /** Chọn bản nặng nhất rồi tải về. */
    private fun downloadBest(web: WebResult, id: String, dir: File, cookie: String?, onProgress: (Int) -> Unit) {
        setStatus("Đang chọn bản chất lượng cao nhất...")
        val best = pickBest(buildCandidates(web), cookie)
            ?: throw IOException("không tải được bản nào trong ${web.urls.size} link")
        val title = (web.title ?: "")
            .replace(Regex("[^\\p{L}\\p{N} _\\-()]"), "")
            .trim().take(50).ifEmpty { "douyin" }
        setStatus("Đang tải bản ${best.second / 1024 / 1024} MB...")
        downloadDirect(
            best.first.url, File(dir, "$title [$id].mp4"),
            referer = "https://www.douyin.com/", ua = best.first.ua, cookie = cookie, onProgress = onProgress
        )
    }

    // ---------------------------------------------------------------- Lưu vào Thư viện

    private fun saveToGallery(file: File): FileItem? {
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
        val uri = contentResolver.insert(collection, values) ?: return null
        return try {
            contentResolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { it.copyTo(out) }
            } ?: return null
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            FileItem(uri, file.name, file.length(), System.currentTimeMillis() / 1000, mime, isAudio)
        } catch (e: Exception) {
            contentResolver.delete(uri, null, null)
            null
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
        lastDouyinId = null
        setDownloadEnabled(false)
        stopButton.visibility = View.VISIBLE
        resultRow.visibility = View.GONE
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
                    val id = try {
                        douyinId(url)
                    } catch (e: Exception) {
                        if (cancelled) throw e
                        throw IOException("Không mở được link Douyin: ${e.message}")
                    }
                    lastDouyinId = id

                    // Cách 1: trang chia sẻ di động + ttwid (không cần đăng nhập, không cần thao tác)
                    var ttwidCookie: String? = null
                    try {
                        setStatus("Douyin - cách 1: trang chia sẻ...")
                        val ck = "ttwid=" + ttwid()
                        ttwidCookie = ck
                        val web = resolveDouyinShare(id, ck)
                        downloadBest(web, id, dir, ck, progress)
                        done = true
                    } catch (e: Exception) {
                        if (cancelled) throw e
                        errors.add("Cách 1: ${e.message}")
                        dir.listFiles()?.forEach { f -> f.delete() }
                        // ttwid có thể đã hỏng/hết hạn: xóa để lần sau đăng ký lại
                        File(filesDir, "ttwid.txt").delete()
                    }

                    // Cách 2: trình duyệt ngầm, chỉ nhận video đúng mã
                    if (!done) {
                        try {
                            val web = fetchViaWebView(id)
                            downloadBest(web, id, dir, ttwidCookie, progress)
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
                    val ytUrl = lastDouyinId?.let { "https://www.douyin.com/video/$it" } ?: url
                    val req = YoutubeDLRequest(ytUrl).apply {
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
                var last: FileItem? = null
                for (f in files) {
                    val item = saveToGallery(f)
                    if (item != null) { saved++; last = item; f.delete() }
                }
                if (saved > 0) {
                    val lastItem = last
                    withContext(Dispatchers.Main) {
                        lastSaved = lastItem
                        resultRow.visibility = View.VISIBLE
                    }
                    setStatus("Xong! Đã lưu $saved file vào Thư viện (Movies/VideoDL)")
                    refreshFiles()
                } else {
                    setStatus("Tải xong nhưng không lưu được vào Thư viện")
                }
            } catch (e: Exception) {
                if (cancelled) {
                    dir.deleteRecursively()
                    setStatus("Đã dừng tải.")
                } else {
                    val tag = if (errors.isEmpty()) "Lỗi" else "yt-dlp"
                    errors.add("$tag: ${e.message?.take(220)}")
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
