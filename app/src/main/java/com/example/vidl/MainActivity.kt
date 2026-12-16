package com.example.vidl

import android.Manifest
import android.app.RecoverableSecurityException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.DateFormat
import android.text.format.Formatter
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var ui: Ui

    // Khung chung
    private lateinit var scroll: ScrollView
    private val pages = mutableListOf<View>()
    private val tabButtons = mutableListOf<Button>()
    private val tabBars = mutableListOf<View>()
    private var currentTab = 0

    // Trang Tải xuống
    private lateinit var input: EditText
    private lateinit var siteLine: TextView
    private lateinit var clipBanner: LinearLayout
    private lateinit var clipText: TextView
    private var clipPending: String = ""
    private lateinit var qualityButton: Button
    private lateinit var qualityHint: TextView
    private lateinit var modeSeg: Ui.Segmented
    private lateinit var downloadButton: Button
    private lateinit var statusText: TextView
    private lateinit var queueTitle: TextView
    private lateinit var queueAction: Button
    private lateinit var queueList: LinearLayout
    private val rows = HashMap<Int, TaskRow>()

    // Trang Đã tải
    private lateinit var filesList: LinearLayout
    private lateinit var filesSummary: TextView
    private lateinit var filterSeg: Ui.Segmented
    private lateinit var searchBox: EditText
    private var filter = 0            // 0 tất cả, 1 video, 2 ảnh, 3 âm thanh
    private var allFiles: List<FileItem> = emptyList()
    private var askedPerm = false

    // Trang Cài đặt
    private lateinit var accountsList: LinearLayout
    private lateinit var systemText: TextView

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refreshFiles() }
    private val notifLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val deleteLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { refreshFiles() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        Engine.attach(this)
        buildUi()
        savedInstanceState?.let {
            input.setText(it.getString("input", ""))
            showTab(it.getInt("tab", 0))
        }
        handleShare(intent)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { Engine.changes.collect { renderQueue() } }
                launch {
                    Engine.status.collect {
                        statusText.text = it
                        renderSystem()
                    }
                }
                // Chỉ nạp lại danh sách file khi đang mở tab "Đã tải" (mở tab là tự nạp)
                launch { Engine.filesChanged.collect { if (currentTab == 1) refreshFiles() } }
            }
        }
    }

    override fun onDestroy() {
        Engine.detach(this)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        Engine.attach(this)
        if (currentTab == 2) renderAccounts()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("input", input.text.toString())
        outState.putInt("tab", currentTab)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Android 10+ chỉ cho đọc bộ nhớ tạm khi app đang có tiêu điểm
        if (hasFocus && Prefs.clipboardWatch) checkClipboard()
    }

    private fun handleShare(i: Intent?) {
        val text = when (i?.action) {
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> i.dataString
            else -> null
        } ?: return
        if (Sites.extractUrls(text).isEmpty()) return
        input.setText(text)
        showTab(0)
        if (Prefs.autoStartShare) startDownload()
    }

    // ---------------------------------------------------------------- Khung giao diện

    private fun buildUi() {
        window.statusBarColor = ui.bg
        window.navigationBarColor = ui.bg

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(24))
        }

        // Thanh tiêu đề
        val logoBox = FrameLayout(this).apply { background = ui.rounded(ui.accent, 8) }
        logoBox.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            imageTintList = ColorStateList.valueOf(ui.onAccent)
        }, FrameLayout.LayoutParams(ui.dp(60), ui.dp(60), Gravity.CENTER))
        val titleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleBox.addView(ui.title("Video Downloader", 20f))
        titleBox.addView(ui.body("TikTok · Douyin · YouTube · Instagram · Facebook · X · và nhiều trang khác", 12f, ui.sub).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        val header = ui.row()
        header.addView(logoBox, LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)))
        header.addView(titleBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = ui.dp(12)
        })
        root.addView(header, ui.lp())

        // Tab kiểu pivot: chữ + gạch nhấn bên dưới mục đang chọn
        val tabBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Tải xuống", "Đã tải", "Cài đặt").forEachIndexed { i, name ->
            val b = Button(this).apply { text = name; setOnClickListener { showTab(i) } }
            val bar = View(this)
            ui.styleButton(b, ui.rounded(Color.TRANSPARENT, 4), ui.ink, 4, 40, 14f)
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            box.addView(b, ui.lp())
            box.addView(bar, LinearLayout.LayoutParams(ui.dp(28), ui.dp(3)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            tabBar.addView(box, ui.weightLp(if (i < 2) 4 else 0))
            tabButtons += b
            tabBars += bar
        }
        root.addView(tabBar, ui.lp(16))
        root.addView(View(this).apply { setBackgroundColor(ui.stroke) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(1)))

        pages += buildDownloadPage()
        pages += buildFilesPage()
        pages += buildSettingsPage()
        pages.forEach { root.addView(it, ui.lp(16)) }

        scroll = ScrollView(this).apply {
            setBackgroundColor(ui.bg)
            isFillViewport = true
            addView(root)
        }
        setContentView(scroll)
        showTab(0)
    }

    private fun showTab(index: Int) {
        currentTab = index
        pages.forEachIndexed { i, p -> p.visibility = if (i == index) View.VISIBLE else View.GONE }
        tabButtons.forEachIndexed { i, b ->
            val sel = i == index
            b.setTextColor(if (sel) ui.ink else ui.sub)
            b.typeface = if (sel) ui.medium else android.graphics.Typeface.DEFAULT
            tabBars[i].background = ui.rounded(if (sel) ui.accent else Color.TRANSPARENT, 2)
        }
        when (index) {
            1 -> { ensureMediaPermission(); refreshFiles() }
            2 -> { renderAccounts(); renderSystem() }
        }
        scroll.scrollTo(0, 0)
    }

    private fun toast(s: String, long: Boolean = false) =
        Toast.makeText(this, s, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

    // ---------------------------------------------------------------- Trang "Tải xuống"

    private fun buildDownloadPage(): LinearLayout {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Gợi ý link vừa sao chép
        clipBanner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.rounded(ui.accentSoft, 8)
            setPadding(ui.dp(14), ui.dp(10), ui.dp(10), ui.dp(8))
            visibility = View.GONE
        }
        clipText = ui.body("", 13f)
        val clipRow = ui.row()
        clipRow.addView(View(this), ui.weightLp())
        clipRow.addView(ui.textButton("Bỏ qua", ui.sub) { dismissClip() }, ui.wrapLp())
        clipRow.addView(ui.textButton("Dán") { useClip(false) }, ui.wrapLp())
        clipRow.addView(ui.textButton("Tải ngay") { useClip(true) }, ui.wrapLp())
        clipBanner.addView(clipText)
        clipBanner.addView(clipRow, ui.lp(4))
        page.addView(clipBanner, ui.lp().apply { bottomMargin = ui.dp(12) })

        // Thẻ nhập link
        val linkCard = ui.card()
        input = EditText(this).apply {
            hint = "Dán một hoặc nhiều link video (mỗi link một dòng)"
            setHintTextColor(ui.sub)
            setTextColor(ui.ink)
            textSize = 14f
            background = ui.rounded(ui.control, 4, ui.stroke)
            minLines = 3
            maxLines = 8
            gravity = Gravity.TOP
            setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = updateSiteLine()
            })
        }
        siteLine = ui.body("", 12f, ui.sub)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(ui.subtleButton("Dán") { pasteFromClipboard() }, ui.weightLp(8))
        row.addView(ui.subtleButton("Xóa") { input.setText("") }, ui.weightLp())
        linkCard.addView(ui.label("Link video"))
        linkCard.addView(input, ui.lp(8))
        linkCard.addView(siteLine, ui.lp(6))
        linkCard.addView(row, ui.lp(8))
        page.addView(linkCard, ui.lp())

        // Thẻ tùy chọn: lấy gì (Video / MP3 / Ảnh bìa) + chất lượng
        val optCard = ui.card()
        modeSeg = ui.Segmented(Mode.values().map { it.label }) { i ->
            Prefs.mode = Mode.values()[i]
            updateQualityUi()
        }
        modeSeg.select(Prefs.mode.ordinal)
        qualityButton = Button(this).apply { setOnClickListener { showQualityMenu() } }
        ui.styleButton(qualityButton, ui.rounded(ui.control, 4, ui.stroke), ui.ink, 4, 40, 14f)
        qualityButton.gravity = Gravity.CENTER_VERTICAL or Gravity.START
        qualityHint = ui.body("", 12f, ui.sub)
        optCard.addView(ui.label("Lấy gì"))
        optCard.addView(modeSeg.view, ui.lp(8))
        optCard.addView(ui.label("Chất lượng video"), ui.lp(12))
        optCard.addView(qualityButton, ui.lp(8))
        optCard.addView(qualityHint, ui.lp(6))
        page.addView(optCard, ui.lp(12))

        downloadButton = ui.accentButton("Tải xuống", 46, 15f) { startDownload() }
        page.addView(downloadButton, ui.lp(16))

        statusText = ui.body("Đang khởi tạo...", 12f, ui.sub).apply { gravity = Gravity.CENTER_HORIZONTAL }
        page.addView(statusText, ui.lp(8))

        // Hàng đợi
        val qHead = ui.row()
        queueTitle = ui.title("Hàng đợi", 15f)
        qHead.addView(queueTitle, ui.weightLp())
        queueAction = ui.textButton("") { }
        qHead.addView(queueAction, ui.wrapLp())
        page.addView(qHead, ui.lp(20))
        queueList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(queueList, ui.lp(4))

        updateQualityUi()
        updateSiteLine()
        return page
    }

    private fun updateSiteLine() {
        val urls = Sites.extractUrls(input.text.toString())
        siteLine.text = when {
            urls.isEmpty() -> "Hỗ trợ TikTok, Douyin, YouTube, Instagram, Facebook, X, Threads, Bilibili, " +
                "Xiaohongshu, Kuaishou, Pinterest, Reddit, Vimeo... và mọi trang có video."
            urls.size == 1 -> "Nhận ra: " + Sites.detect(urls[0]).name
            else -> "Nhận ra ${urls.size} link: " + urls.map { Sites.detect(it).name }.distinct().joinToString(", ")
        }
        siteLine.setTextColor(if (urls.isEmpty()) ui.sub else ui.accent)
        downloadButton.text = if (urls.size > 1) "Tải ${urls.size} link" else "Tải xuống"
    }

    private fun showQualityMenu() {
        val menu = PopupMenu(this, qualityButton)
        Quality.values().forEachIndexed { i, q -> menu.menu.add(0, i, i, q.label) }
        menu.setOnMenuItemClickListener { item ->
            Prefs.quality = Quality.values()[item.itemId]
            updateQualityUi()
            true
        }
        menu.show()
    }

    private fun updateQualityUi() {
        val mode = Prefs.mode
        val video = mode == Mode.VIDEO
        qualityButton.isEnabled = video
        qualityButton.alpha = if (video) 1f else 0.5f
        qualityButton.text = if (video) Prefs.quality.label + "   ⌄" else "Không áp dụng cho ${mode.label}"
        qualityHint.text = if (video) Prefs.quality.hint + "\n" + mode.hint else mode.hint
    }

    private fun clipboardText(): String? = try {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
    } catch (e: Exception) { null }

    private fun pasteFromClipboard() {
        val text = clipboardText()
        if (text.isNullOrBlank()) {
            toast("Bộ nhớ tạm đang trống")
            return
        }
        val cur = input.text.toString().trim()
        input.setText(if (cur.isEmpty() || Sites.extractUrls(cur).isEmpty()) text else "$cur\n$text")
        input.setSelection(input.text.length)
        Prefs.lastClip = text
        clipBanner.visibility = View.GONE
    }

    private fun checkClipboard() {
        val text = clipboardText() ?: return
        if (text == Prefs.lastClip) return
        val urls = Sites.extractUrls(text)
        if (urls.isEmpty() || input.text.toString().contains(urls[0])) return
        clipPending = text
        val names = urls.map { Sites.detect(it).name }.distinct().joinToString(", ")
        clipText.text = if (urls.size == 1) "Có link $names vừa sao chép:\n${urls[0]}"
        else "Có ${urls.size} link ($names) vừa sao chép."
        clipBanner.visibility = View.VISIBLE
    }

    private fun dismissClip() {
        Prefs.lastClip = clipPending
        clipBanner.visibility = View.GONE
    }

    private fun useClip(start: Boolean) {
        Prefs.lastClip = clipPending
        clipBanner.visibility = View.GONE
        input.setText(clipPending)
        if (start) startDownload()
    }

    private fun startDownload() {
        val urls = Sites.extractUrls(input.text.toString())
        if (urls.isEmpty()) {
            toast("Hãy dán ít nhất một link hợp lệ")
            return
        }
        askNotificationPermission()
        Engine.enqueue(urls, Prefs.mode, Prefs.quality)
        input.setText("")
        input.clearFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(input.windowToken, 0)
        if (urls.size > 1) toast("Đã thêm ${urls.size} link vào hàng đợi")
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getSharedPreferences("settings", MODE_PRIVATE).getBoolean("askedNotif", false)
        ) {
            getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("askedNotif", true).apply()
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // ---------------------------------------------------------------- Hàng đợi

    private inner class TaskRow(val task: Task) {
        val root = ui.card().apply { setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12)) }
        val badge = ui.badge("")
        val title = ui.body("", 14f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        val msg = ui.body("", 12f, ui.sub).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }
        val bar: ProgressBar = ui.progress()
        val hint = ui.body("", 12f, ui.warn).apply { visibility = View.GONE }
        val thumbs = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
        val thumbScroll = android.widget.HorizontalScrollView(this@MainActivity).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(thumbs)
        }
        var thumbsShown = false
        val actions = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        var shownState: TaskState? = null
        var shownLogin = false

        init {
            val top = ui.row()
            top.addView(badge, ui.wrapLp())
            top.addView(View(this@MainActivity), ui.weightLp())
            root.addView(top)
            root.addView(title, ui.lp(6))
            root.addView(msg, ui.lp(2))
            root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(4)).apply { topMargin = ui.dp(8) })
            root.addView(hint, ui.lp(6))
            root.addView(thumbScroll, ui.lp(10))
            root.addView(actions, ui.lp(8))
        }

        fun update() {
            val t = task
            val kind = when (t.mode) {
                Mode.VIDEO -> t.quality.label.substringBefore(" (")
                else -> t.mode.label
            }
            badge.text = "${t.site.name} · $kind"
            if (t.state == TaskState.DONE && !thumbsShown) {
                thumbsShown = true
                showThumbs(t.results)
            }
            title.text = t.title?.takeIf { it.isNotBlank() } ?: t.url
            msg.text = t.message
            msg.setTextColor(
                when (t.state) {
                    TaskState.DONE -> ui.success
                    TaskState.FAILED -> ui.danger
                    else -> ui.sub
                }
            )
            when (t.state) {
                TaskState.RUNNING -> {
                    bar.visibility = View.VISIBLE
                    bar.isIndeterminate = t.progress < 0
                    if (t.progress >= 0) bar.progress = t.progress
                }
                TaskState.QUEUED -> { bar.visibility = View.VISIBLE; bar.isIndeterminate = false; bar.progress = 0 }
                else -> bar.visibility = View.GONE
            }
            hint.visibility = if (t.state == TaskState.FAILED && t.hint != null) View.VISIBLE else View.GONE
            hint.text = t.hint ?: ""
            if (shownState != t.state || shownLogin != t.needsLogin) {
                shownState = t.state
                shownLogin = t.needsLogin
                buildActions()
            }
        }

        private fun add(b: Button) = actions.addView(b, ui.wrapLp().apply { marginStart = ui.dp(6) })

        /** Ảnh thu nhỏ của các file vừa tải (tối đa 12); bấm để mở. */
        private fun showThumbs(items: List<FileItem>) {
            val shown = items.filter { it.kind != Kind.AUDIO }.take(12)
            if (shown.isEmpty()) return
            thumbScroll.visibility = View.VISIBLE
            val size = ui.dp(if (shown.size == 1) 96 else 64)
            for (item in shown) {
                val iv = ImageView(this@MainActivity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = ui.rounded(ui.control, 6)
                    clipToOutline = true
                    outlineProvider = ViewOutlineProvider.BACKGROUND
                    contentDescription = item.name
                    setOnClickListener { playItem(item) }
                }
                thumbs.addView(iv, LinearLayout.LayoutParams(size, size).apply { marginEnd = ui.dp(6) })
                loadThumb(item, iv, 200)
            }
            val more = items.count { it.kind != Kind.AUDIO } - shown.size
            if (more > 0) thumbs.addView(ui.body("+$more", 13f, ui.sub).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(size, size))
        }

        private fun buildActions() {
            actions.removeAllViews()
            val t = task
            when (t.state) {
                TaskState.QUEUED, TaskState.RUNNING -> add(ui.smallButton("Dừng", ui.danger) { Engine.cancel(t) })
                TaskState.DONE -> {
                    val items = t.results.ifEmpty { listOfNotNull(t.result) }
                    val first = t.result ?: items.firstOrNull()
                    if (first != null) {
                        add(ui.smallButton(if (first.kind == Kind.IMAGE) "Xem" else "Phát") { playItem(first) })
                        add(ui.smallButton("Chia sẻ") { shareItems(items) })
                        if (items.size > 1) add(ui.smallButton("Thư mục") { openFolder(first.kind) })
                    }
                    add(ui.smallButton("Ẩn", ui.sub) { Engine.remove(t) })
                }
                TaskState.FAILED -> {
                    add(ui.smallButton("Chi tiết", ui.sub) { showDetail(t) })
                    if (t.needsLogin) add(ui.smallButton("Đăng nhập") { openLogin(t.site, t.url) { Engine.retry(t) } })
                    add(ui.smallButton("Thử lại", ui.accent) { Engine.retry(t) })
                    add(ui.smallButton("Ẩn", ui.sub) { Engine.remove(t) })
                }
                TaskState.CANCELLED -> {
                    add(ui.smallButton("Thử lại", ui.accent) { Engine.retry(t) })
                    add(ui.smallButton("Ẩn", ui.sub) { Engine.remove(t) })
                }
            }
        }
    }

    private fun renderQueue() {
        val tasks = Engine.tasks.toList()
        val ids = tasks.map { it.id }.toSet()
        rows.keys.retainAll(ids)
        val wanted = tasks.map { t -> rows.getOrPut(t.id) { TaskRow(t) } }
        // Chỉ dựng lại danh sách khi thứ tự thay đổi; tiến độ thì cập nhật tại chỗ
        val same = wanted.isNotEmpty() && queueList.childCount == wanted.size &&
            wanted.indices.all { queueList.getChildAt(it) === wanted[it].root }
        if (!same) {
            queueList.removeAllViews()
            for (r in wanted) {
                (r.root.parent as? ViewGroup)?.removeView(r.root)
                queueList.addView(r.root, ui.lp(8))
            }
            if (tasks.isEmpty()) {
                queueList.addView(ui.body(
                    "Chưa có lượt tải nào. Dán link rồi bấm Tải xuống — có thể dán nhiều link cùng lúc. " +
                        "Việc tải vẫn chạy khi bạn chuyển sang app khác.", 13f, ui.sub
                ), ui.lp(4))
            }
        }
        wanted.forEach { it.update() }
        val active = tasks.count { !it.finished }
        val finished = tasks.size - active
        queueTitle.text = if (active > 0) "Hàng đợi · đang xử lý $active" else "Hàng đợi"
        when {
            active > 1 -> {
                queueAction.visibility = View.VISIBLE
                queueAction.text = "Dừng tất cả"
                queueAction.setTextColor(ui.danger)
                queueAction.setOnClickListener { Engine.cancelAll() }
            }
            finished > 0 -> {
                queueAction.visibility = View.VISIBLE
                queueAction.text = "Xóa mục đã xong"
                queueAction.setTextColor(ui.accent)
                queueAction.setOnClickListener { Engine.clearFinished() }
            }
            else -> queueAction.visibility = View.GONE
        }
    }

    private fun showDetail(t: Task) {
        AlertDialog.Builder(this)
            .setTitle("Chi tiết lỗi · ${t.site.name}")
            .setMessage(t.url + "\n\n" + (t.detail ?: "(không có)"))
            .setPositiveButton("Đóng", null)
            .setNeutralButton("Sao chép") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("lỗi", t.url + "\n" + (t.detail ?: "")))
                toast("Đã sao chép")
            }
            .show()
    }

    // ---------------------------------------------------------------- Trang "Đã tải"

    private fun buildFilesPage(): LinearLayout {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = ui.row()
        filesSummary = ui.title("", 14f)
        top.addView(filesSummary, ui.weightLp())
        top.addView(ui.smallButton("Làm mới") { refreshFiles() }, ui.wrapLp())
        page.addView(top, ui.lp())

        filterSeg = ui.Segmented(listOf("Tất cả", "Video", "Ảnh", "Âm thanh")) { i -> filter = i; renderFiles() }
        filterSeg.select(0)
        page.addView(filterSeg.view, ui.lp(12))

        searchBox = EditText(this).apply {
            hint = "Tìm theo tên file"
            setHintTextColor(ui.sub)
            setTextColor(ui.ink)
            textSize = 14f
            isSingleLine = true
            background = ui.rounded(ui.control, 4, ui.stroke)
            setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = renderFiles()
            })
        }
        page.addView(searchBox, ui.lp(8))

        val folders = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        folders.addView(ui.subtleButton("Thư mục Video", 36, 13f) { openFolder(Kind.VIDEO) }, ui.weightLp(6))
        folders.addView(ui.subtleButton("Thư mục Ảnh", 36, 13f) { openFolder(Kind.IMAGE) }, ui.weightLp(6))
        folders.addView(ui.subtleButton("Thư mục Nhạc", 36, 13f) { openFolder(Kind.AUDIO) }, ui.weightLp())
        page.addView(folders, ui.lp(8))

        filesList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(filesList, ui.lp(8))
        return page
    }

    private fun mediaPerms(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(
            Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.READ_MEDIA_IMAGES
        )
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    private fun ensureMediaPermission() {
        val missing = mediaPerms().any { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing && !askedPerm) {
            askedPerm = true
            permLauncher.launch(mediaPerms())
        }
    }

    private fun refreshFiles() {
        if (!::filesList.isInitialized) return
        lifecycleScope.launch(Dispatchers.IO) {
            val items = try { Gallery.query(this@MainActivity) } catch (e: Exception) { emptyList() }
            withContext(Dispatchers.Main) {
                allFiles = items
                renderFiles()
            }
        }
    }

    private fun renderFiles() {
        if (!::filterSeg.isInitialized) return
        val q = searchBox.text.toString().trim()
        val items = allFiles.filter { f ->
            when (filter) {
                1 -> f.kind == Kind.VIDEO
                2 -> f.kind == Kind.IMAGE
                3 -> f.kind == Kind.AUDIO
                else -> true
            } && (q.isEmpty() || f.name.contains(q, ignoreCase = true))
        }
        filesList.removeAllViews()
        val total = allFiles.sumOf { it.size }
        filesSummary.text =
            if (allFiles.isEmpty()) "Chưa có file nào"
            else Kind.values().mapNotNull { k ->
                val n = allFiles.count { it.kind == k }
                if (n == 0) null else "$n ${k.label.lowercase()}"
            }.joinToString(" · ") + " · " + Formatter.formatFileSize(this, total)
        if (items.isEmpty()) {
            val empty = ui.card()
            empty.addView(ui.body(
                if (allFiles.isEmpty()) "Video, ảnh và nhạc bạn tải sẽ xuất hiện ở đây.\n\nNếu vừa cài lại app mà không thấy file cũ, " +
                    "hãy bấm \"Làm mới\" và cấp quyền truy cập ảnh/video khi được hỏi."
                else "Không có file nào khớp.", 13f, ui.sub
            ))
            filesList.addView(empty, ui.lp())
            return
        }
        val shown = items.take(150)
        for (item in shown) filesList.addView(fileRow(item), ui.lp(8))
        if (items.size > shown.size) {
            filesList.addView(ui.body("Đang hiện ${shown.size}/${items.size} file mới nhất. Mở thư mục để xem tất cả.", 12f, ui.sub), ui.lp(8))
        }
    }

    private fun loadThumb(item: FileItem, into: ImageView, px: Int) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val bmp = contentResolver.loadThumbnail(item.uri, Size(px, px), null)
                withContext(Dispatchers.Main) { into.setImageBitmap(bmp) }
            } catch (_: Exception) {}
        }
    }

    private fun fileRow(item: FileItem): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = ui.rounded(ui.card, 8, ui.stroke)
            setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12))
        }
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = ui.rounded(ui.control, 4)
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            contentDescription = item.name
            setOnClickListener { playItem(item) }
        }
        row.addView(thumb, LinearLayout.LayoutParams(ui.dp(72), ui.dp(72)))

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(ui.body(item.name, 14f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        col.addView(ui.body(
            Formatter.formatFileSize(this, item.size) + " · " +
                DateFormat.format("dd/MM HH:mm", item.added * 1000) + " · " + item.kind.label,
            12f, ui.sub
        ), ui.lp(2))
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(ui.smallButton(if (item.kind == Kind.IMAGE) "Xem" else "Phát") { playItem(item) }, ui.weightLp(6))
        actions.addView(ui.smallButton("Chia sẻ") { shareItems(listOf(item)) }, ui.weightLp(6))
        actions.addView(ui.smallButton("Xóa", ui.danger) { confirmDelete(item) }, ui.weightLp())
        col.addView(actions, ui.lp(8))
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(12) })
        loadThumb(item, thumb, 200)
        return row
    }

    private fun playItem(item: FileItem) {
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(item.uri, item.mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: Exception) {
            toast("Không có ứng dụng nào mở được file này")
        }
    }

    /** Chia sẻ một hoặc nhiều file (vd. cả bộ ảnh của một bài đăng) trong một lần. */
    private fun shareItems(items: List<FileItem>) {
        if (items.isEmpty()) return
        try {
            val i = if (items.size == 1) {
                Intent(Intent.ACTION_SEND).setType(items[0].mime).putExtra(Intent.EXTRA_STREAM, items[0].uri)
            } else {
                val types = items.map { it.mime.substringBefore('/') }.distinct()
                Intent(Intent.ACTION_SEND_MULTIPLE)
                    .setType(if (types.size == 1) types[0] + "/*" else "*/*")
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(items.map { it.uri }))
            }
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, "Chia sẻ"))
        } catch (e: Exception) {
            toast("Không chia sẻ được")
        }
    }

    private fun confirmDelete(item: FileItem) {
        AlertDialog.Builder(this)
            .setTitle("Xóa file?")
            .setMessage(item.name)
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Xóa") { _, _ -> deleteItem(item) }
            .show()
    }

    private fun deleteItem(item: FileItem) {
        try {
            contentResolver.delete(item.uri, null, null)
            refreshFiles()
        } catch (e: SecurityException) {
            // File do bản cài trước tạo ra: cần người dùng xác nhận xóa
            try {
                val sender = if (Build.VERSION.SDK_INT >= 30) {
                    MediaStore.createDeleteRequest(contentResolver, listOf(item.uri)).intentSender
                } else {
                    (e as? RecoverableSecurityException)?.userAction?.actionIntent?.intentSender
                }
                if (sender != null) deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
                else toast("Không xóa được file này")
            } catch (e2: Exception) {
                toast("Không xóa được file này")
            }
        }
    }

    /** Mở thư mục Movies/VideoDL, Pictures/VideoDL hoặc Music/VideoDL bằng ứng dụng quản lý file của máy. */
    private fun openFolder(kind: Kind) {
        val rel = kind.folder
        val docUri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$rel")
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(docUri, DocumentsContract.Document.MIME_TYPE_DIR)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(DocumentsContract.EXTRA_INITIAL_URI, docUri))
            } catch (e2: Exception) {
                toast("Thư mục: $rel (trong bộ nhớ trong của máy)", true)
            }
        }
    }

    // ---------------------------------------------------------------- Trang "Cài đặt"

    private fun buildSettingsPage(): LinearLayout {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val acc = ui.card()
        acc.addView(ui.title("Đăng nhập trang web"))
        acc.addView(ui.body(
            "Một số trang (Instagram, Facebook, X, Threads, Xiaohongshu...) chỉ cho tải khi đã đăng nhập, " +
                "hoặc với video riêng tư. Đăng nhập một lần ở đây, app dùng phiên đó khi tải. " +
                "Phiên chỉ lưu trên máy này.", 12f, ui.sub
        ), ui.lp(4))
        accountsList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        acc.addView(accountsList, ui.lp(8))
        page.addView(acc, ui.lp())

        val opt = ui.card()
        opt.addView(ui.title("Tùy chọn"))
        opt.addView(ui.switchRow(
            "Lưu cả chuyển động của ảnh động",
            "Ảnh động (live photo) trên Douyin: lưu ảnh tĩnh kèm một đoạn video ngắn của phần chuyển động.",
            Prefs.liveVideo
        ) { Prefs.liveVideo = it }, ui.lp(12))
        opt.addView(ui.switchRow(
            "Tự tải khi chia sẻ link vào app",
            "Bấm Chia sẻ → Video Downloader trong TikTok, Douyin... là tải luôn, không cần bấm nút Tải.",
            Prefs.autoStartShare
        ) { Prefs.autoStartShare = it }, ui.lp(12))
        opt.addView(ui.switchRow(
            "Gợi ý link vừa sao chép",
            "Khi mở app, hỏi có muốn tải link đang nằm trong bộ nhớ tạm không.",
            Prefs.clipboardWatch
        ) { Prefs.clipboardWatch = it }, ui.lp(12))
        opt.addView(ui.switchRow(
            "Dò video bằng trình duyệt",
            "Khi yt-dlp không tải được, mở trang trong trình duyệt nhúng để tìm link video. " +
                "Giúp tải được nhiều trang chặn tải hơn.",
            Prefs.sniffer
        ) { Prefs.sniffer = it }, ui.lp(12))
        page.addView(opt, ui.lp(12))

        val sys = ui.card()
        sys.addView(ui.title("Hệ thống"))
        systemText = ui.body("", 12f, ui.sub).apply { setTextIsSelectable(true) }
        sys.addView(systemText, ui.lp(4))
        val sysRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        sysRow.addView(ui.subtleButton("Cập nhật yt-dlp", 36, 13f) {
            toast("Đang cập nhật yt-dlp...")
            Engine.launchUpdate()
        }, ui.weightLp(8))
        sysRow.addView(ui.subtleButton("Tải lại cấu hình", 36, 13f) {
            Engine.reloadConfig()
            toast("Đang tải lại cấu hình...")
        }, ui.weightLp())
        sys.addView(sysRow, ui.lp(10))
        page.addView(sys, ui.lp(12))

        val about = ui.card()
        about.addView(ui.title("Trang được hỗ trợ"))
        about.addView(ui.body(
            Sites.all.joinToString(" · ") { it.name } +
                "\n\nCùng hơn 1.000 trang khác mà yt-dlp hỗ trợ. Với trang lạ, app mở trang trong trình duyệt nhúng " +
                "và bắt link video trang tải về.", 12f, ui.sub
        ), ui.lp(4))
        about.addView(ui.body(
            "Chỉ tải video của bạn hoặc video được phép tải. Tải lại nội dung của người khác để đăng lại " +
                "có thể vi phạm điều khoản nền tảng và bản quyền.", 12f, ui.warn
        ), ui.lp(10))
        page.addView(about, ui.lp(12))
        return page
    }

    private fun renderSystem() {
        if (!::systemText.isInitialized) return
        val cfg = ConfigRepo.cfg
        val last = Prefs.lastYtdlpUpdate
        systemText.text = buildString {
            append(Engine.status.value)
            append("\nyt-dlp: ").append(Prefs.ytdlpVersion.ifEmpty { "?" })
            if (last > 0) append(" (kiểm tra lúc ").append(DateFormat.format("dd/MM HH:mm", last)).append(")")
            append("\nCấu hình từ xa: ").append(ConfigRepo.source)
            if (cfg.message.isNotEmpty()) append("\nThông báo: ").append(cfg.message)
        }
    }

    private fun renderAccounts() {
        if (!::accountsList.isInitialized) return
        accountsList.removeAllViews()
        for (site in Sites.loginSites) {
            val logged = try { CookieJar.isLoggedIn(site) } catch (e: Exception) { false }
            val r = ui.row().apply { setPadding(0, ui.dp(6), 0, ui.dp(6)) }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(ui.body(site.name, 14f))
            col.addView(ui.body(if (logged) "Đã đăng nhập" else "Chưa đăng nhập", 12f, if (logged) ui.success else ui.sub))
            r.addView(col, ui.weightLp())
            if (logged) {
                r.addView(ui.smallButton("Đăng xuất", ui.danger) {
                    AlertDialog.Builder(this)
                        .setTitle("Đăng xuất ${site.name}?")
                        .setMessage("App sẽ xóa phiên đăng nhập ${site.name} lưu trên máy này.")
                        .setNegativeButton("Hủy", null)
                        .setPositiveButton("Đăng xuất") { _, _ ->
                            CookieJar.logout(this, site)
                            renderAccounts()
                        }
                        .show()
                }, ui.wrapLp())
            } else {
                r.addView(ui.smallButton("Đăng nhập", ui.accent) { openLogin(site) }, ui.wrapLp())
            }
            accountsList.addView(r, ui.lp())
        }
    }

    /** Mở trang đăng nhập trong trình duyệt nhúng; phiên được lưu để yt-dlp và bộ dò video dùng. */
    private fun openLogin(site: Site, startUrl: String? = null, onLoggedIn: (() -> Unit)? = null) {
        val cfg = ConfigRepo.cfg
        val web = WebUi.newWebView(this, if (site.desktopUa) cfg.desktopUa else cfg.mobileUa)
        val note = site.note?.let { "\n$it" } ?: ""
        val panel = WebUi.panel(
            this, web,
            "Đăng nhập ${site.name} trên trang này (hoặc hoàn thành xác minh nếu có). Xong thì bấm \"Xong\".$note",
            listOf(
                WebAction("Tải lại") { web.reload() },
                WebAction("Xong", primary = true) { d ->
                    CookieManager.getInstance().flush()
                    lifecycleScope.launch(Dispatchers.IO) {
                        try { CookieJar.export(this@MainActivity) } catch (_: Exception) {}
                        val ok = CookieJar.isLoggedIn(site)
                        withContext(Dispatchers.Main) {
                            toast(
                                if (ok) "Đã lưu phiên ${site.name}." + (if (onLoggedIn != null) " Đang tải lại..." else "")
                                else "Đã lưu dữ liệu trang. Nếu chưa đăng nhập, video riêng tư vẫn có thể không tải được.",
                                true
                            )
                            renderAccounts()
                            if (ok) onLoggedIn?.invoke()
                        }
                    }
                    d.dismiss()
                }
            )
        )
        panel.dialog.setOnDismissListener { WebUi.dispose(web) }
        web.loadUrl(if (site.id == "douyin" && startUrl != null) startUrl else site.loginUrl ?: startUrl ?: "about:blank")
        panel.dialog.show()
    }
}
