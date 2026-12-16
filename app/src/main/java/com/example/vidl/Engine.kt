package com.example.vidl

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Bộ máy tải: hàng đợi chạy lần lượt từng link, sống theo tiến trình app (không theo màn hình),
 * nên xoay máy hay chuyển sang app khác vẫn tải tiếp. Một dịch vụ nền giữ app không bị hệ thống tắt.
 */
object Engine {
    lateinit var app: Application
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<Task>(Channel.UNLIMITED)
    private val ids = AtomicInteger(1)
    private val counter = AtomicLong()
    private val ytdlpLock = Mutex()
    private val initDone = CompletableDeferred<Boolean>()
    @Volatile private var started = false
    @Volatile private var lastEmit = 0L
    @Volatile private var lastNotif = 0L
    @Volatile private var serviceOn = false
    @Volatile var updating = false
        private set

    /** Mới nhất ở đầu danh sách. */
    val tasks = CopyOnWriteArrayList<Task>()

    private val _changes = MutableStateFlow(0L)
    val changes: StateFlow<Long> = _changes
    private val _files = MutableStateFlow(0L)
    val filesChanged: StateFlow<Long> = _files
    private val _status = MutableStateFlow("Đang khởi tạo...")
    val status: StateFlow<String> = _status

    /** Màn hình đang mở; cần cho các bước dùng trình duyệt nhúng. */
    @Volatile private var hostRef: WeakReference<Activity> = WeakReference(null)

    fun attach(a: Activity) { hostRef = WeakReference(a) }
    fun detach(a: Activity) { if (hostRef.get() === a) hostRef = WeakReference(null) }
    fun host(): Activity? = hostRef.get()?.takeIf { !it.isFinishing && !it.isDestroyed }

    fun init(a: Application) {
        if (started) return
        started = true
        app = a
        scope.launch { setup() }
        scope.launch { worker() }
    }

    // ---------------------------------------------------------------- Khởi tạo & cập nhật yt-dlp

    private fun readyText(): String {
        val v = Prefs.ytdlpVersion.ifEmpty { "?" }
        return "Sẵn sàng · yt-dlp $v · cấu hình ${ConfigRepo.source}"
    }

    private suspend fun setup() {
        _status.value = "Đang tải cấu hình..."
        ConfigRepo.load(app)
        try {
            YoutubeDL.getInstance().init(app)
            FFmpeg.getInstance().init(app)
            refreshVersion()
            initDone.complete(true)
        } catch (e: Exception) {
            initDone.complete(false)
            _status.value = "Lỗi khởi tạo yt-dlp: ${e.message}. Douyin vẫn tải được."
            return
        }
        try { CookieJar.export(app) } catch (_: Exception) {}
        _status.value = readyText()
        val hours = ConfigRepo.cfg.ytdlpUpdateHours
        val due = System.currentTimeMillis() - Prefs.lastYtdlpUpdate > hours * 3_600_000L
        if (hours > 0 && due) updateYtdlp()
    }

    private fun refreshVersion() {
        try {
            YoutubeDL.getInstance().version(app)?.let { Prefs.ytdlpVersion = it }
        } catch (_: Exception) {}
    }

    /** Tải bản yt-dlp nightly mới nhất. Không chạy cùng lúc với một lượt tải dùng yt-dlp. */
    suspend fun updateYtdlp(): String {
        if (!initDone.await()) return "yt-dlp chưa khởi tạo được"
        return ytdlpLock.withLock {
            updating = true
            _status.value = "Đang cập nhật yt-dlp..."
            try {
                val r = YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel.NIGHTLY)
                Prefs.lastYtdlpUpdate = System.currentTimeMillis()
                refreshVersion()
                _status.value = readyText()
                if (r == YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE) "yt-dlp đã là bản mới nhất" else "Đã cập nhật yt-dlp"
            } catch (e: Exception) {
                val m = "Không cập nhật được yt-dlp: ${e.message}"
                _status.value = readyText() + " · " + m
                m
            } finally {
                updating = false
            }
        }
    }

    fun reloadConfig() = scope.launch {
        ConfigRepo.load(app)
        _status.value = readyText()
        changed()
    }

    fun launchUpdate() = scope.launch { updateYtdlp(); changed() }

    // ---------------------------------------------------------------- Hàng đợi

    fun enqueue(urls: List<String>, mode: Mode, quality: Quality): List<Task> {
        val list = urls.map { Task(ids.getAndIncrement(), it, Sites.detect(it), mode, quality) }
        tasks.addAll(0, list.reversed())
        startService()
        list.forEach { queue.trySend(it) }
        changed()
        return list
    }

    fun cancel(t: Task) {
        t.cancelled = true
        if (t.state == TaskState.QUEUED) {
            t.state = TaskState.CANCELLED
            t.message = "Đã hủy"
        } else if (t.state == TaskState.RUNNING) {
            t.message = "Đang dừng..."
            val pid = t.processId
            if (pid != null) scope.launch {
                try { YoutubeDL.getInstance().destroyProcessById(pid) } catch (_: Exception) {}
            }
        }
        changed()
    }

    fun cancelAll() = tasks.filter { !it.finished }.forEach { cancel(it) }

    fun retry(t: Task) {
        if (!t.finished) return
        tasks.remove(t)
        enqueue(listOf(t.url), t.mode, t.quality)
    }

    fun remove(t: Task) {
        if (t.finished) { tasks.remove(t); changed() }
    }

    fun clearFinished() {
        tasks.removeIf { it.finished }
        changed()
    }

    val active get() = tasks.count { !it.finished }

    private suspend fun worker() {
        for (t in queue) {
            if (t.cancelled) continue
            process(t)
            if (tasks.none { !it.finished }) stopService()
        }
    }

    /** Báo giao diện vẽ lại. force = false thì gộp các lần cập nhật dày (tiến độ). */
    fun changed(force: Boolean = true) {
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastEmit < 250) return
        lastEmit = now
        _changes.value = counter.incrementAndGet()
        if (force || now - lastNotif > 1000) {
            lastNotif = now
            updateOngoing()
        }
    }

    // ---------------------------------------------------------------- Dịch vụ nền + thông báo

    private fun startService() {
        if (serviceOn) return
        try {
            ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
            serviceOn = true
        } catch (_: Exception) {}
    }

    private fun stopService() {
        if (!serviceOn) return
        serviceOn = false
        // Không gọi stopService trực tiếp: nếu dịch vụ chưa kịp chạy startForeground, Android sẽ làm app lỗi.
        // Dịch vụ tự dừng khi thấy hàng đợi trống.
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (!serviceOn) {
                DownloadService.instance?.finish()
                Notifier.cancelOngoing(app)
            }
        }
    }

    fun ongoingText(): Pair<String, String> {
        val run = tasks.firstOrNull { it.state == TaskState.RUNNING }
        val waiting = tasks.count { it.state == TaskState.QUEUED }
        val title = run?.title?.takeIf { it.isNotBlank() } ?: run?.site?.name ?: "Video Downloader"
        val text = (run?.message ?: "Đang chuẩn bị...") + if (waiting > 0) " · còn $waiting link chờ" else ""
        return Pair(title, text)
    }

    private fun updateOngoing() {
        if (!serviceOn) return
        val (title, text) = ongoingText()
        val pct = tasks.firstOrNull { it.state == TaskState.RUNNING }?.progress ?: -1
        Notifier.ongoing(app, title, text, pct)
    }

    // ---------------------------------------------------------------- Xử lý một link

    private class Step(val name: String, val exec: suspend (Task, File) -> Unit)

    /** Thứ tự các cách thử cho từng trang. */
    private fun plan(t: Task): List<Step> {
        val cfg = ConfigRepo.cfg
        val steps = mutableListOf<Step>()
        if (t.site.id == "tiktok") {
            // yt-dlp không tải được bài đăng ảnh; đọc trang trước để nhận ra bài ảnh,
            // bài video thì nhường yt-dlp, yt-dlp lỗi mới tải video từ dữ liệu trang.
            steps += Step("TikTok · bài ảnh") { tk, d -> TikTok.viaPage(tk, d, allowVideo = false) }
            steps += Step("yt-dlp") { tk, d -> runYtdlp(tk, d, TikTok.resolve(tk)) }
            steps += Step("TikTok · trang") { tk, d -> TikTok.viaPage(tk, d, allowVideo = true) }
            if (Prefs.sniffer) steps += Step("Dò bằng trình duyệt") { tk, d -> Sniffer.run(tk, d) }
            return steps
        }
        if (t.site.id == "douyin") {
            steps += Step("Douyin · trang chia sẻ") { tk, d -> Douyin.viaShare(tk, d) }
            steps += Step("Douyin · trình duyệt") { tk, d -> Douyin.viaWeb(tk, d) }
        }
        val yt = Step("yt-dlp") { tk, d -> runYtdlp(tk, d, Douyin.ytdlpUrl(tk)) }
        val sniff = Step("Dò bằng trình duyệt") { tk, d -> Sniffer.run(tk, d) }
        val canSniff = Prefs.sniffer && t.site.sniff
        if (canSniff && t.site.id in cfg.sniffFirst) {
            steps += sniff
            steps += yt
        } else {
            steps += yt
            if (canSniff) steps += sniff
        }
        return steps
    }

    private val mediaExts = setOf("mp4", "mkv", "webm", "mov", "m4v", "mp3", "m4a", "opus", "ogg", "aac", "flac", "wav") +
        Gallery.imageExts

    /** File kết quả, xếp theo tên để ảnh giữ đúng thứ tự 01, 02... */
    fun mediaFiles(dir: File): List<File> =
        dir.walkTopDown().filter { it.isFile && it.extension.lowercase() in mediaExts && it.length() > 0 }
            .sortedBy { it.name }.toList()

    private suspend fun process(t: Task) {
        t.state = TaskState.RUNNING
        t.message = "Đang chuẩn bị..."
        t.progress = -1
        changed()
        val dir = File(app.cacheDir, "dl/${t.id}").apply { deleteRecursively(); mkdirs() }
        val errors = mutableListOf<String>()
        try {
            var ok = false
            for (s in plan(t)) {
                t.check()
                t.progress = -1
                try {
                    s.exec(t, dir)
                    t.check()
                    if (mediaFiles(dir).isNotEmpty()) {
                        ok = true
                        t.method = s.name
                        break
                    }
                    errors += "${s.name}: không có file nào được tải về"
                } catch (e: CancelledException) {
                    throw e
                } catch (e: SkipStepException) {
                    dir.listFiles()?.forEach { it.deleteRecursively() }
                } catch (e: Exception) {
                    if (t.cancelled) throw CancelledException()
                    val msg = Errors.clean(e.message)
                    errors += "${s.name}: $msg"
                    dir.listFiles()?.forEach { it.deleteRecursively() }
                    // Trang báo cần đăng nhập mà chưa đăng nhập: các cách sau cũng sẽ bị chặn,
                    // dừng luôn để hiện nút Đăng nhập thay vì bắt bạn chờ.
                    if (t.site.loginUrl != null && Errors.explain(msg, t.site).definite &&
                        !CookieJar.isLoggedIn(t.site)
                    ) {
                        errors += "(Bỏ qua các cách còn lại vì ${t.site.name} yêu cầu đăng nhập)"
                        break
                    }
                }
            }
            if (!ok) throw IOException("all-failed")

            t.message = "Đang lưu vào Thư viện..."
            t.progress = -1
            changed()
            val saved = mutableListOf<FileItem>()
            val files = dedupe(mediaFiles(dir))
            files.forEachIndexed { i, f ->
                if (files.size > 1) { t.message = "Đang lưu ${i + 1}/${files.size}..."; changed(false) }
                Gallery.save(app, Gallery.fixExt(f))?.let { saved += it }
            }
            if (saved.isEmpty()) {
                errors += "Lưu file: không ghi được vào Thư viện"
                throw IOException("save-failed")
            }
            t.results = saved
            t.result = saved.firstOrNull { it.kind != Kind.IMAGE } ?: saved.first()
            t.savedCount = saved.size
            t.state = TaskState.DONE
            t.progress = 100
            if (t.title.isNullOrBlank()) t.title = saved.first().name
            t.message = describe(saved) + (t.note?.let { "\n⚠ $it" } ?: "")
            _files.value = counter.incrementAndGet()
            Notifier.done(app, t)
        } catch (e: CancelledException) {
            t.state = TaskState.CANCELLED
            t.message = "Đã dừng"
            t.progress = 0
        } catch (e: Exception) {
            if (errors.isEmpty()) errors += Errors.clean(e.message)
            val detail = errors.joinToString("\n")
            val ex = Errors.explain(detail, t.site)
            t.detail = detail
            t.hint = ex.hint
            t.needsLogin = ex.needsLogin && t.site.loginUrl != null
            t.state = TaskState.FAILED
            t.message = "Không tải được"
            t.progress = 0
            Notifier.failed(app, t)
        } finally {
            t.processId = null
            dir.deleteRecursively()
            changed()
        }
    }

    /** Bỏ file trùng nội dung (cùng dung lượng và cùng mã băm), giữ file đầu tiên. */
    private fun dedupe(files: List<File>): List<File> {
        val seen = HashSet<String>()
        return files.filter { f ->
            val key = try {
                val md = java.security.MessageDigest.getInstance("SHA-1")
                f.inputStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
                }
                f.length().toString() + ":" + md.digest().joinToString("") { "%02x".format(it) }
            } catch (e: Exception) { f.name }
            if (seen.add(key)) true else { f.delete(); false }
        }
    }

    /** Vd. "Đã lưu 9 ảnh, 3 video · Pictures/VideoDL". */
    private fun describe(items: List<FileItem>): String {
        val parts = Kind.values().mapNotNull { k ->
            val n = items.count { it.kind == k }
            if (n == 0) null else when (k) {
                Kind.IMAGE -> "$n ảnh"
                Kind.VIDEO -> "$n video"
                Kind.AUDIO -> "$n file âm thanh"
            }
        }
        val folders = items.map { it.kind.folder }.distinct().joinToString(", ")
        return (if (items.size == 1) "Đã lưu" else "Đã lưu " + parts.joinToString(", ")) + " · " + folders
    }

    // ---------------------------------------------------------------- yt-dlp

    fun safeName(s: String): String =
        s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}#%]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim().take(70).trim()

    /** Thêm tham số kiểu ["--a", "giá trị", "--b"] vào lệnh yt-dlp. */
    private fun addArgs(req: YoutubeDLRequest, args: List<String>?) {
        if (args.isNullOrEmpty()) return
        var i = 0
        while (i < args.size) {
            val k = args[i]
            val v = args.getOrNull(i + 1)
            if (v != null && !v.startsWith("-")) {
                req.addOption(k, v); i += 2
            } else {
                req.addOption(k); i += 1
            }
        }
    }

    private val dlLine = Regex("\\[download]\\s+([\\d.]+)%(?:\\s+of\\s+~?\\s*([\\d.]+\\S+))?(?:.*?at\\s+(\\S+/s))?")

    private fun prettyLine(line: String): String {
        dlLine.find(line)?.let { m ->
            val parts = mutableListOf("Đang tải ${m.groupValues[1]}%")
            m.groupValues.getOrNull(2)?.takeIf { it.isNotEmpty() }?.let { parts += it }
            m.groupValues.getOrNull(3)?.takeIf { it.isNotEmpty() && !it.startsWith("Unknown") }?.let { parts += it }
            return parts.joinToString(" · ")
        }
        return when {
            line.startsWith("[Merger]") -> "Đang ghép hình và tiếng..."
            line.startsWith("[ExtractAudio]") -> "Đang chuyển sang MP3..."
            line.startsWith("[VideoConvertor]") || line.startsWith("[FixupM3u8]") -> "Đang xử lý video..."
            line.contains("Downloading webpage") || line.contains("Extracting URL") -> "Đang đọc thông tin video..."
            line.contains("Downloading m3u8") || line.contains("Downloading MPD") -> "Đang đọc danh sách luồng..."
            else -> line.take(140)
        }
    }

    /**
     * Tải bằng yt-dlp. Dùng cho trang yt-dlp hỗ trợ, và cho link video trực tiếp
     * (kể cả luồng m3u8/mpd) mà các bước khác tìm ra.
     */
    suspend fun runYtdlp(
        t: Task, dir: File, url: String,
        referer: String? = null, ua: String? = null, cookieHeader: String? = null, title: String? = null
    ) {
        if (!initDone.await()) throw IOException("yt-dlp chưa khởi tạo được")
        val cfg = ConfigRepo.cfg
        val req = YoutubeDLRequest(url)
        val name = title?.let { safeName(it) }?.takeIf { it.isNotEmpty() }
        val tmpl = if (name != null) "$name.%(ext)s" else "%(title).70s [%(id)s].%(ext)s"
        req.addOption("-o", "${dir.absolutePath}/$tmpl")
        req.addOption("--no-playlist")
        req.addOption("--no-mtime")
        req.addOption("--retries", "3")
        req.addOption("--fragment-retries", "5")
        req.addOption("--concurrent-fragments", "4")
        val cookies = CookieJar.file(app)
        if (cookies.exists()) req.addOption("--cookies", cookies.absolutePath)
        val agent = ua ?: if (t.site.desktopUa) cfg.desktopUa else null
        if (agent != null) req.addOption("--user-agent", agent)
        if (referer != null) req.addOption("--referer", referer)
        if (!cookieHeader.isNullOrEmpty()) req.addOption("--add-header", "Cookie:$cookieHeader")
        if (t.cover) {
            // Chỉ lấy ảnh bìa, đổi sang JPG cho dễ mở
            req.addOption("--write-thumbnail")
            req.addOption("--skip-download")
            req.addOption("--convert-thumbnails", "jpg")
        } else if (t.audio) {
            req.addOption("-x")
            req.addOption("--audio-format", "mp3")
            req.addOption("--audio-quality", "0")
        } else {
            val h = t.quality.maxRes
            req.addOption(
                "-f", when {
                    h > 0 -> "bv*[height<=$h]+ba/b[height<=$h]/bv*+ba/b"
                    h < 0 -> "wv*+wa/w"
                    else -> "bv*+ba/b"
                }
            )
            req.addOption("--merge-output-format", "mp4")
        }
        addArgs(req, cfg.ytdlpArgs)
        addArgs(req, cfg.siteArgs[t.site.id])

        execute(t, req)
    }

    /**
     * Tải hình và tiếng nằm ở hai link riêng (Instagram, Facebook phát kiểu DASH) rồi ghép lại.
     * Dựng sẵn thông tin video cho yt-dlp (--load-info-json) để nó tự tải cả hai và ghép bằng ffmpeg.
     */
    suspend fun runYtdlpPair(
        t: Task, dir: File, videoUrl: String, audioUrl: String,
        referer: String?, ua: String, title: String
    ) {
        if (!initDone.await()) throw IOException("yt-dlp chưa khởi tạo được")
        val headers = org.json.JSONObject().put("User-Agent", ua)
        if (referer != null) headers.put("Referer", referer)
        fun fmt(id: String, url: String, ext: String, v: String, a: String) = org.json.JSONObject()
            .put("format_id", id).put("url", url).put("ext", ext)
            .put("vcodec", v).put("acodec", a)
            .put("protocol", if (url.startsWith("https")) "https" else "http")
            .put("http_headers", headers)
        val name = safeName(title).ifEmpty { "video" }
        val info = org.json.JSONObject()
            .put("id", Integer.toHexString(videoUrl.hashCode()))
            .put("title", name)
            .put("ext", "mp4")
            .put("extractor", "generic")
            .put("extractor_key", "Generic")
            .put("webpage_url", referer ?: videoUrl)
            .put("http_headers", headers)
            .put(
                "formats", org.json.JSONArray()
                    .put(fmt("v", videoUrl, "mp4", "avc1", "none"))
                    .put(fmt("a", audioUrl, "m4a", "none", "mp4a"))
            )
        val infoFile = File(dir, "info.json").apply { writeText(info.toString()) }
        val req = YoutubeDLRequest(emptyList<String>())
        req.addOption("--load-info-json", infoFile.absolutePath)
        req.addOption("-o", "${dir.absolutePath}/$name.%(ext)s")
        req.addOption("--no-mtime")
        req.addOption("--retries", "3")
        if (t.audio) {
            req.addOption("-f", "a")
            req.addOption("-x")
            req.addOption("--audio-format", "mp3")
            req.addOption("--audio-quality", "0")
        } else {
            req.addOption("-f", "v+a/v")
            req.addOption("--merge-output-format", "mp4")
        }
        try {
            execute(t, req)
        } finally {
            infoFile.delete()
        }
    }

    private suspend fun execute(t: Task, req: YoutubeDLRequest) {
        if (updating) {
            t.message = "Chờ cập nhật yt-dlp xong..."
            changed()
        }
        ytdlpLock.withLock {
            t.check()
            t.message = "yt-dlp: đang đọc thông tin video..."
            changed()
            val pid = "t${t.id}-${System.nanoTime()}"
            t.processId = pid
            try {
                YoutubeDL.getInstance().execute(req, pid) { p, _, line ->
                    if (t.cancelled) {
                        // Bấm Dừng đúng lúc tiến trình vừa khởi động thì lệnh dừng đầu tiên có thể trượt
                        try { YoutubeDL.getInstance().destroyProcessById(pid) } catch (_: Exception) {}
                    } else {
                        if (p >= 0f) t.progress = p.toInt().coerceIn(0, 100)
                        if (line.isNotBlank()) t.message = prettyLine(line.trim())
                        changed(false)
                    }
                }
            } finally {
                t.processId = null
            }
        }
        t.check()
    }
}
