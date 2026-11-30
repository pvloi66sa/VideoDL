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
import android.content.res.Configuration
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
    private lateinit var tabDlBar: View
    private lateinit var tabFilesBar: View
    private lateinit var qualityButton: Button
    private lateinit var qualityHint: TextView
    private lateinit var filesList: LinearLayout
    private lateinit var filesSummary: TextView

    /** Mức chất lượng người dùng chọn. maxRes = 0 nghĩa là tự động, -1 là nhỏ nhất. */
    private enum class Quality(val label: String, val maxRes: Int, val hint: String) {
        BEST("Tốt nhất (tự động)", 0, "Lấy bản nét nhất có sẵn. File nặng nhất."),
        P1080("1080p", 1080, "Nét cao, hợp để xem trên TV hoặc máy tính."),
        P720("720p", 720, "Cân bằng giữa độ nét và dung lượng."),
        P480("480p", 480, "Nhẹ, hợp khi gửi qua tin nhắn hoặc mạng yếu."),
        SMALL("Nhỏ nhất", -1, "Dung lượng thấp nhất, hình sẽ mờ.")
    }

    private var quality = Quality.BEST

    @Volatile private var cancelled = false
    @Volatile private var currentProcessId: String? = null
    @Volatile private var lastDouyinId: String? = null
    @Volatile private var lastDiag: String = ""
    @Volatile private var lastGated: Boolean = false
    @Volatile private var lastLoading: Boolean = false
    @Volatile private var lastUserClosed: Boolean = false
    private var lastSaved: FileItem? = null
    private var askedPerm = false

    private val desktopUa get() = cfg.desktopUa
    private val mobileUa get() = cfg.mobileUa

    // ---------------------------------------------------------------- Cấu hình từ xa

    /**
     * Mọi thông số hay thay đổi khi Douyin chỉnh trang đều nằm ở đây.
     * App tải app-config.json từ GitHub mỗi lần mở; sửa file đó rồi push là mọi máy
     * đã cài dùng được ngay, không phải cài lại APK. Thiếu mạng thì dùng bản đã lưu,
     * không có bản lưu thì dùng các giá trị mặc định bên dưới.
     */
    private class Config {
        var configVersion = 0
        var message = ""
        var desktopUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        var mobileUa = "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 " +
            "(KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1"
        var ttwidRegisterUrl = "https://ttwid.bytedance.com/ttwid/union/register/"
        var ttwidBody = "{\"region\":\"cn\",\"aid\":1768,\"needFid\":false,\"service\":\"www.ixigua.com\"," +
            "\"migrate_info\":{\"ticket\":\"\",\"source\":\"node\"},\"cbUrlProtocol\":\"https\",\"union\":true}"
        var ttwidMaxAgeDays = 150
        var sharePageUrl = "https://www.iesdouyin.com/share/video/{id}/"
        var shareReferer = "https://www.iesdouyin.com/"
        var routerDataRegex = "window\\._ROUTER_DATA\\s*=\\s*"
        var videoPageUrl = "https://www.douyin.com/video/{id}"
        var detailApiPath = "/aweme/v1/web/aweme/detail/?device_platform=webapp&aid=6383" +
            "&channel=channel_pc_web&aweme_id={id}"
        var videoUrlInclude = "douyinvod|mime_type=video|\\.mp4|/aweme/v1/play"
        var videoUrlExclude = "\\.m4s|mime_type=audio"
        var playFallbackUrl = "https://aweme.snssdk.com/aweme/v1/play/?video_id={vid}&ratio={res}p&line=0"
        var watermarkFrom = "playwm"
        var watermarkTo = "play"
        var shortLinkIdRegex = "(\\d{15,})"
        var minFileSize = 50_000L
    }

    @Volatile private var cfg = Config()
    @Volatile private var cfgSource = "mặc định"

    private val configUrls = listOf(
        "https://raw.githubusercontent.com/pvloi66sa/VideoDL/main/app-config.json",
        "https://cdn.jsdelivr.net/gh/pvloi66sa/VideoDL@main/app-config.json"
    )

    /** Đọc JSON vào Config. Trường nào thiếu hoặc sai thì giữ nguyên mặc định. */
    private fun parseConfig(text: String): Config {
        val o = JSONObject(text)
        val c = Config()
        fun str(key: String, cur: String): String {
            val v = o.optString(key, "")
            return if (v.isNotEmpty()) v else cur
        }
        fun rx(key: String, cur: String): String {
            val v = o.optString(key, "")
            if (v.isEmpty()) return cur
            return try { Regex(v); v } catch (e: Exception) { cur }   // mẫu sai thì bỏ qua
        }
        c.configVersion = o.optInt("configVersion", 0)
        c.message = o.optString("message", "")
        c.desktopUa = str("desktopUa", c.desktopUa)
        c.mobileUa = str("mobileUa", c.mobileUa)
        c.ttwidRegisterUrl = str("ttwidRegisterUrl", c.ttwidRegisterUrl)
        c.ttwidBody = str("ttwidBody", c.ttwidBody)
        c.ttwidMaxAgeDays = o.optInt("ttwidMaxAgeDays", c.ttwidMaxAgeDays).coerceIn(1, 3650)
        c.sharePageUrl = str("sharePageUrl", c.sharePageUrl)
        c.shareReferer = str("shareReferer", c.shareReferer)
        c.routerDataRegex = rx("routerDataRegex", c.routerDataRegex)
        c.videoPageUrl = str("videoPageUrl", c.videoPageUrl)
        c.detailApiPath = str("detailApiPath", c.detailApiPath)
        c.videoUrlInclude = rx("videoUrlInclude", c.videoUrlInclude)
        c.videoUrlExclude = rx("videoUrlExclude", c.videoUrlExclude)
        c.playFallbackUrl = str("playFallbackUrl", c.playFallbackUrl)
        c.watermarkFrom = str("watermarkFrom", c.watermarkFrom)
        c.watermarkTo = str("watermarkTo", c.watermarkTo)
        c.shortLinkIdRegex = rx("shortLinkIdRegex", c.shortLinkIdRegex)
        c.minFileSize = o.optLong("minFileSize", c.minFileSize).coerceAtLeast(1000L)
        return c
    }

    private fun fetchText(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.setRequestProperty("User-Agent", "VideoDL")
        conn.setRequestProperty("Cache-Control", "no-cache")
        if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    /** Tải cấu hình mới; hỏng thì dùng bản đã lưu lần trước. */
    private fun loadConfig() {
        val cache = File(filesDir, "app-config.json")
        for (u in configUrls) {
            try {
                val text = fetchText(u)
                val c = parseConfig(text)       // phải đọc được rồi mới lưu
                cfg = c
                cfgSource = "bản ${c.configVersion} trên mạng"
                cache.writeText(text)
                return
            } catch (_: Exception) {}
        }
        if (cache.exists()) {
            try {
                val c = parseConfig(cache.readText())
                cfg = c
                cfgSource = "bản ${c.configVersion} đã lưu"
                return
            } catch (_: Exception) { cache.delete() }
        }
        cfgSource = "mặc định"
    }

    // Màu giao diện theo Fluent (Windows 11), tự đổi theo chế độ sáng/tối của máy
    private val darkMode: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun c(light: String, dark: String): Int =
        Color.parseColor(if (darkMode) dark else light)

    private val cBg get() = c("#F3F3F3", "#202020")        // nền cửa sổ
    private val cCard get() = c("#FFFFFF", "#2B2B2B")      // nền thẻ
    private val cControl get() = c("#FBFBFB", "#323232")   // nền ô nhập / nút phụ
    private val cStroke get() = c("#E0E0E0", "#3D3D3D")    // viền mảnh
    private val cText get() = c("#1B1B1B", "#FFFFFF")
    private val cSub get() = c("#5D5D5D", "#C5C5C5")
    private val cAccent get() = c("#0067C0", "#60CDFF")    // màu nhấn Windows 11
    private val cOnAccent get() = c("#FFFFFF", "#003A5C")  // chữ nằm trên màu nhấn
    private val cDanger get() = c("#C42B1C", "#FF99A4")
    private val cRipple get() = if (darkMode) 0x22FFFFFF else 0x14000000

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refreshFiles() }
    private val deleteLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { refreshFiles() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        handleShare(intent)

        lifecycleScope.launch(Dispatchers.IO) {
            setStatus("Đang tải cấu hình...")
            loadConfig()
            cfg.message.takeIf { it.isNotEmpty() }?.let { m ->
                runOnUiThread { Toast.makeText(this@MainActivity, m, Toast.LENGTH_LONG).show() }
            }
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
                setStatus("Sẵn sàng · yt-dlp: $r · cấu hình: $cfgSource")
            } catch (e: Exception) {
                setStatus("Sẵn sàng · cấu hình: $cfgSource · không cập nhật được yt-dlp: ${e.message}")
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

    // ---------------------------------------------------------------- Giao diện (Fluent / Windows 11)

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(fill: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    /** Windows 11 dùng màu nhấn phẳng, không chuyển sắc. */
    private fun gradient(radiusDp: Int): GradientDrawable = rounded(cAccent, radiusDp)

    private fun ripple(content: Drawable, radiusDp: Int): Drawable =
        RippleDrawable(ColorStateList.valueOf(cRipple), content, rounded(Color.WHITE, radiusDp))

    private fun styleButton(b: Button, bg: Drawable, textColor: Int, radiusDp: Int, heightDp: Int, textSp: Float = 14f) {
        b.isAllCaps = false
        b.setTextColor(textColor)
        b.textSize = textSp
        b.typeface = Typeface.DEFAULT
        b.stateListAnimator = null
        b.background = ripple(bg, radiusDp)
        b.minHeight = dp(heightDp)
        b.minimumHeight = dp(heightDp)
        b.setPadding(dp(12), 0, dp(12), 0)
    }

    /** Nút phụ kiểu Fluent: nền rất nhạt + viền mảnh. */
    private fun subtleButton(text: String, heightDp: Int = 36, textSp: Float = 14f, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            setOnClickListener { onClick() }
            styleButton(this, rounded(cControl, 4, cStroke), cText, 4, heightDp, textSp)
        }

    /** Nút chính kiểu Fluent: nền màu nhấn. */
    private fun accentButton(text: String, heightDp: Int = 40, textSp: Float = 14f, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            setOnClickListener { onClick() }
            styleButton(this, rounded(cAccent, 4), cOnAccent, 4, heightDp, textSp)
        }

    private fun smallButton(text: String, color: Int, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            setOnClickListener { onClick() }
            styleButton(this, rounded(cControl, 4, cStroke), color, 4, 32, 13f)
            setPadding(dp(8), 0, dp(8), 0)
        }

    private fun lp(top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(top) }

    private fun weightLp(endMarginDp: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(endMarginDp) }

    /** Nhãn nhỏ phía trên một nhóm điều khiển. */
    private fun label(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(cSub)
        textSize = 12f
        typeface = Typeface.DEFAULT
    }

    /** Thẻ nền kiểu Fluent (card): bo 8dp, viền mảnh. */
    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(cCard, 8, cStroke)
        setPadding(dp(16), dp(14), dp(16), dp(14))
    }

    private fun setDownloadEnabled(on: Boolean) {
        button.isEnabled = on
        button.alpha = if (on) 1f else 0.5f
    }

    private fun buildUi() {
        window.statusBarColor = cBg
        window.navigationBarColor = cBg
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }

        // Thanh tiêu đề
        val logoBox = FrameLayout(this).apply { background = rounded(cAccent, 8) }
        val logoImg = ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            imageTintList = ColorStateList.valueOf(cOnAccent)
        }
        logoBox.addView(logoImg, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.CENTER))

        val title = TextView(this).apply {
            text = "Video Downloader"
            setTextColor(cText)
            textSize = 20f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val subtitle = TextView(this).apply {
            text = "TikTok · Douyin · YouTube"
            setTextColor(cSub)
            textSize = 12f
        }
        val titleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleBox.addView(title)
        titleBox.addView(subtitle)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(logoBox, LinearLayout.LayoutParams(dp(40), dp(40)))
        header.addView(titleBox, LinearLayout.LayoutParams(0, wrap, 1f).apply { marginStart = dp(12) })
        root.addView(header, lp())

        // Tab kiểu pivot: chữ + gạch nhấn bo tròn bên dưới mục đang chọn
        tabDl = Button(this).apply { text = "Tải xuống"; setOnClickListener { showTab(0) } }
        tabFiles = Button(this).apply { text = "Đã tải"; setOnClickListener { showTab(1) } }
        tabDlBar = View(this)
        tabFilesBar = View(this)
        val tabBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabBar.addView(tabItem(tabDl, tabDlBar), weightLp(4))
        tabBar.addView(tabItem(tabFiles, tabFilesBar), weightLp())
        root.addView(tabBar, lp(16))

        val divider = View(this).apply { setBackgroundColor(cStroke) }
        root.addView(divider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))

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

    private fun tabItem(b: Button, indicator: View): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        styleButton(b, rounded(Color.TRANSPARENT, 4), cText, 4, 40, 14f)
        box.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(
            indicator,
            LinearLayout.LayoutParams(dp(28), dp(3)).apply { gravity = Gravity.CENTER_HORIZONTAL }
        )
        return box
    }

    private fun showTab(index: Int) {
        val sel = index == 0
        downloadPage.visibility = if (sel) View.VISIBLE else View.GONE
        filesPage.visibility = if (sel) View.GONE else View.VISIBLE
        styleTab(tabDl, tabDlBar, sel)
        styleTab(tabFiles, tabFilesBar, !sel)
        if (!sel) {
            ensureMediaPermission()
            refreshFiles()
        }
    }

    private fun styleTab(b: Button, indicator: View, selected: Boolean) {
        b.setTextColor(if (selected) cText else cSub)
        b.typeface = if (selected) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
        indicator.background = rounded(if (selected) cAccent else Color.TRANSPARENT, 2)
    }

    // ---------------------------------------------------------------- Trang "Tải xuống"

    private fun buildDownloadPage(): LinearLayout {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Thẻ nhập link
        val linkCard = card()
        input = EditText(this).apply {
            hint = "Dán link TikTok / Douyin / YouTube"
            setHintTextColor(cSub)
            setTextColor(cText)
            textSize = 14f
            background = rounded(cControl, 4, cStroke)
            minLines = 3
            gravity = Gravity.TOP
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(subtleButton("Dán") { pasteFromClipboard() }, weightLp(8))
        row.addView(subtleButton("Xóa") { input.setText("") }, weightLp())
        linkCard.addView(label("Link video"))
        linkCard.addView(input, lp(8))
        linkCard.addView(row, lp(8))
        page.addView(linkCard, lp())

        // Thẻ tùy chọn: chất lượng + MP3
        val optCard = card()
        qualityButton = Button(this).apply { setOnClickListener { showQualityMenu() } }
        styleButton(qualityButton, rounded(cControl, 4, cStroke), cText, 4, 40, 14f)
        qualityButton.gravity = Gravity.CENTER_VERTICAL or Gravity.START
        audioOnly = CheckBox(this).apply {
            text = "Chỉ tải âm thanh (MP3)"
            setTextColor(cText)
            textSize = 14f
            buttonTintList = ColorStateList.valueOf(cAccent)
            setOnCheckedChangeListener { _, _ -> updateQualityUi() }
        }
        optCard.addView(label("Chất lượng"))
        optCard.addView(qualityButton, lp(8))
        qualityHint = TextView(this).apply {
            setTextColor(cSub)
            textSize = 12f
        }
        optCard.addView(qualityHint, lp(6))
        optCard.addView(audioOnly, lp(6))
        page.addView(optCard, lp(12))

        button = accentButton("Tải xuống", 44, 15f) { startDownload() }
        setDownloadEnabled(false)
        page.addView(button, lp(16))

        stopButton = Button(this).apply {
            text = "Dừng tải"
            visibility = View.GONE
            setOnClickListener { stopDownload() }
        }
        styleButton(stopButton, rounded(cControl, 4, cStroke), cDanger, 4, 40, 14f)
        page.addView(stopButton, lp(8))

        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(cAccent)
            progressBackgroundTintList = ColorStateList.valueOf(cStroke)
        }
        page.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)).apply { topMargin = dp(16) })

        val statusCard = card()
        status = TextView(this).apply {
            text = "Đang khởi tạo..."
            setTextColor(cText)
            textSize = 13f
            setTextIsSelectable(true)
        }
        statusCard.addView(label("Trạng thái"))
        statusCard.addView(status, lp(6))
        page.addView(statusCard, lp(12))

        // Hiện sau khi tải xong
        resultRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        resultRow.addView(accentButton("Phát video") { lastSaved?.let { playItem(it) } }, weightLp(8))
        resultRow.addView(subtleButton("Mở thư mục", 40) { openFolder(lastSaved?.audio ?: false) }, weightLp())
        page.addView(resultRow, lp(12))

        cookieButton = subtleButton("Xác minh / đăng nhập Douyin", 40, 13f) { openCookieDialog() }
        cookieButton.setTextColor(cSub)
        page.addView(cookieButton, lp(16))
        updateQualityUi()
        return page
    }

    // ---------------------------------------------------------------- Chọn chất lượng

    private fun showQualityMenu() {
        if (audioOnly.isChecked) {
            Toast.makeText(this, "Đang ở chế độ MP3, bỏ tick để chọn chất lượng video", Toast.LENGTH_SHORT).show()
            return
        }
        val menu = PopupMenu(this, qualityButton)
        Quality.values().forEachIndexed { i, q -> menu.menu.add(0, i, i, q.label) }
        menu.setOnMenuItemClickListener { item ->
            quality = Quality.values()[item.itemId]
            updateQualityUi()
            true
        }
        menu.show()
    }

    private fun updateQualityUi() {
        val mp3 = audioOnly.isChecked
        qualityButton.isEnabled = !mp3
        qualityButton.alpha = if (mp3) 0.5f else 1f
        qualityButton.text = if (mp3) "Âm thanh MP3" else quality.label + "   ⌄"
        qualityHint.text = if (mp3) "Chỉ lấy phần âm thanh, bỏ hình." else quality.hint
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
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        top.addView(filesSummary, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(
            smallButton("Làm mới", cText) { refreshFiles() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        page.addView(top, lp())

        val folders = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        folders.addView(subtleButton("Thư mục Video", 40) { openFolder(false) }, weightLp(8))
        folders.addView(subtleButton("Thư mục Nhạc", 40) { openFolder(true) }, weightLp())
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
            val empty = card()
            empty.addView(TextView(this).apply {
                text = "Video bạn tải sẽ xuất hiện ở đây.\n\nNếu vừa cài lại app mà không thấy file cũ, " +
                    "hãy bấm \"Làm mới\" và cấp quyền truy cập ảnh/video khi được hỏi."
                setTextColor(cSub)
                textSize = 13f
            })
            filesList.addView(empty, lp())
            return
        }
        for (item in items) filesList.addView(fileRow(item), lp(8))
    }

    private fun fileRow(item: FileItem): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(cCard, 8, cStroke)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(cControl, 4)
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
        }
        row.addView(thumb, LinearLayout.LayoutParams(dp(72), dp(72)))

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
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val bmp = contentResolver.loadThumbnail(item.uri, Size(200, 200), null)
                withContext(Dispatchers.Main) { thumb.setImageBitmap(bmp) }
            } catch (_: Exception) {}
        }
        return row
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
            loadUrl(if (vid != null) cfg.videoPageUrl.replace("{id}", vid) else "https://www.douyin.com")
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
        styleButton(done, rounded(cAccent, 0), cOnAccent, 0, 50, 15f)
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
        return Regex(cfg.shortLinkIdRegex).find(finalUrl)?.value
            ?: throw IOException("Không tìm thấy ID video trong $finalUrl")
    }

    // ---------------------------------------------------------------- Douyin: cách 2 (trình duyệt ngầm, xác thực đúng video)

    /** res = cạnh dài của khung hình (0 = không rõ). */
    private class Cand(val url: String, val ua: String, val res: Int = 0)
    private class WebResult(val cands: List<Cand>, val videoIds: Set<String>, val title: String?)

    private fun jsString(raw: String?): String = try {
        (JSONTokener(raw ?: "\"\"").nextValue() as? String) ?: ""
    } catch (e: Exception) { "" }

    private fun normUrl(u: String): String = when {
        u.startsWith("//") -> "https:$u"
        u.startsWith("http") -> u
        else -> ""
    }

    private fun looksLikeVideoUrl(u: String): Boolean {
        if (!u.startsWith("http")) return false
        return try {
            !Regex(cfg.videoUrlExclude).containsMatchIn(u) && Regex(cfg.videoUrlInclude).containsMatchIn(u)
        } catch (e: Exception) { u.contains(".mp4") }
    }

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

    /**
     * Thu thập mọi link phát trong object "video", kèm độ phân giải khi Douyin có ghi.
     * Mỗi mức chất lượng là một object play_addr riêng, có width/height của chính nó.
     */
    private fun collectPlayUrls(node: Any?, out: MutableList<Cand>) {
        when (node) {
            is JSONObject -> {
                for (k in node.keys()) {
                    val v = node.opt(k)
                    if (k == "playAddr" && v is JSONArray) {
                        for (i in 0 until v.length()) {
                            val src = v.optJSONObject(i)?.optString("src") ?: ""
                            if (src.isNotEmpty()) out.add(Cand(src, desktopUa))
                        }
                    } else if (k == "play_addr" && v is JSONObject) {
                        val res = maxOf(v.optInt("width"), v.optInt("height"))
                        val a = v.optJSONArray("url_list")
                        if (a != null) for (i in 0 until a.length()) out.add(Cand(a.optString(i), desktopUa, res))
                    } else if (k == "playApi" && v is String && v.isNotEmpty()) {
                        out.add(Cand(v, desktopUa))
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

    private fun absorbDetail(d: JSONObject, out: MutableList<Cand>, ids: MutableSet<String>): String? {
        val video = d.optJSONObject("video") ?: return null
        val tmp = mutableListOf<Cand>()
        collectPlayUrls(video, tmp)
        for (c in tmp) {
            val u = normUrl(c.url)
            if (looksLikeVideoUrl(u)) out.add(Cand(u, c.ua, c.res))
        }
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
        val urls = mutableListOf<Cand>()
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
        val fetchUrl = cfg.detailApiPath.replace("{id}", id)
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
            web.loadUrl(cfg.videoPageUrl.replace("{id}", id))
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
                styleButton(reloadBtn, rounded(cControl, 0, cStroke), cText, 0, 50, 14f)
                val cancelBtn = Button(this).apply {
                    text = "Hủy"
                    setOnClickListener { dialog.dismiss() }
                }
                styleButton(cancelBtn, rounded(cControl, 0, cStroke), cDanger, 0, 50, 14f)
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

        val all = urls.distinctBy { it.url }
        if (all.isEmpty()) return null
        all.forEach { c -> Regex("video_id=([0-9A-Za-z]{10,})").find(c.url)?.let { videoIds.add(it.groupValues[1]) } }
        return WebResult(all, videoIds, title)
    }

    private fun buildCandidates(w: WebResult): List<Cand> {
        val list = mutableListOf<Cand>()
        list.addAll(w.cands)
        // Link dự phòng theo từng mức, dùng khi dữ liệu trang không có đủ bản
        for (vid in w.videoIds.take(2)) {
            for (r in listOf(1080, 720, 480)) {
                val u = cfg.playFallbackUrl.replace("{vid}", vid).replace("{res}", r.toString())
                list.add(Cand(u, mobileUa, r))
            }
        }
        return list.distinctBy { it.url }.take(14)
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

    /**
     * Hỏi dung lượng từng bản rồi chọn theo mức chất lượng người dùng đặt.
     * Ưu tiên độ phân giải Douyin ghi kèm; nếu không có thì xếp theo dung lượng.
     */
    private fun pickForQuality(cands: List<Cand>, cookie: String?, q: Quality): Pair<Cand, Long>? {
        val ok = mutableListOf<Pair<Cand, Long>>()
        for (c in cands) {
            val size = probeSize(c, cookie)
            if (size > cfg.minFileSize) ok.add(Pair(c, size))
        }
        if (ok.isEmpty()) return null
        if (q == Quality.BEST) return ok.maxByOrNull { it.second }
        if (q == Quality.SMALL) return ok.minByOrNull { it.second }

        val known = ok.filter { it.first.res > 0 }
        if (known.isNotEmpty()) {
            // bản nét nhất nhưng không vượt mức đã chọn; nếu mọi bản đều vượt thì lấy bản thấp nhất
            return known.filter { it.first.res <= q.maxRes }.maxByOrNull { it.first.res }
                ?: known.minByOrNull { it.first.res }
        }
        // Không biết độ phân giải: xếp theo dung lượng giảm dần rồi lấy theo thứ hạng
        val sorted = ok.sortedByDescending { it.second }
        val idx = when (q) {
            Quality.P1080 -> 0
            Quality.P720 -> sorted.size / 2
            else -> sorted.size - 1
        }
        return sorted[idx.coerceIn(0, sorted.size - 1)]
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

    private fun registerTtwid(): String {
        val conn = URL(cfg.ttwidRegisterUrl).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("User-Agent", mobileUa)
        conn.outputStream.use { it.write(cfg.ttwidBody.toByteArray(Charsets.UTF_8)) }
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
        val maxAge = cfg.ttwidMaxAgeDays.toLong() * 24 * 3600 * 1000
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < maxAge) {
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
            cfg.sharePageUrl.replace("{id}", id),
            referer = cfg.shareReferer, ua = mobileUa, cookie = cookie
        )
        val html = conn.inputStream.bufferedReader().use { it.readText() }
        val m = Regex(cfg.routerDataRegex).find(html)
            ?: throw IOException("trang chia sẻ không có dữ liệu (${html.length} ký tự)")
        val start = m.range.last + 1
        val end = html.indexOf("</script>", start)
        if (end < 0) throw IOException("dữ liệu trang bị cắt")
        val json = JSONObject(html.substring(start, end).trim().removeSuffix(";"))

        val item = findItem(json) ?: throw IOException("không có dữ liệu video (" + diagnose(json) + ")")
        val cands = mutableListOf<Cand>()
        val ids = linkedSetOf<String>()
        val title = absorbDetail(item, cands, ids)
        if (cands.isEmpty()) throw IOException("không có link phát trong dữ liệu")
        // playwm = bản có watermark, play = bản gốc
        return WebResult(
            cands.map { Cand(it.url.replace(cfg.watermarkFrom, cfg.watermarkTo), it.ua, it.res) }
                .distinctBy { it.url },
            ids, title
        )
    }

    /** Chọn bản hợp với mức chất lượng đã đặt rồi tải về. */
    private fun downloadBest(web: WebResult, id: String, dir: File, cookie: String?, onProgress: (Int) -> Unit) {
        val q = quality
        setStatus("Đang tìm bản ${q.label}...")
        val best = pickForQuality(buildCandidates(web), cookie, q)
            ?: throw IOException("không tải được bản nào trong ${web.cands.size} link")
        val title = (web.title ?: "")
            .replace(Regex("[^\\p{L}\\p{N} _\\-()]"), "")
            .trim().take(50).ifEmpty { "douyin" }
        val res = best.first.res
        val resText = if (res > 0) "${res}p · " else ""
        setStatus("Đang tải ($resText${best.second / 1024 / 1024} MB)...")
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
                    val ytUrl = lastDouyinId?.let { cfg.videoPageUrl.replace("{id}", it) } ?: url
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
                            val h = quality.maxRes
                            addOption("-f", when {
                                h > 0 -> "bv*[height<=$h]+ba/b[height<=$h]/bv*+ba/b"
                                h < 0 -> "wv*+wa/w"
                                else -> "bv*+ba/b"
                            })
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
