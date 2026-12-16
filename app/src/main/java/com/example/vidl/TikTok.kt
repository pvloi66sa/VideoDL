package com.example.vidl

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Đọc JSON dữ liệu trang TikTok (thẻ script __UNIVERSAL_DATA_FOR_REHYDRATION__). */
private const val JS_TT_DATA = """
(function(){
  try{
    var e=document.getElementById('__UNIVERSAL_DATA_FOR_REHYDRATION__')||document.getElementById('SIGI_STATE');
    return e?e.textContent:'';
  }catch(x){return '';}
})()
"""

/**
 * TikTok: yt-dlp tải video tốt nhưng không tải được bài đăng ảnh (photo mode).
 * Ở đây đọc thẳng dữ liệu bài đăng trong trang: danh sách ảnh, nhạc nền, ảnh bìa, link video.
 * Thử tải trang trực tiếp trước; bị chặn thì mở trang bằng trình duyệt nhúng chạy ngầm.
 */
object TikTok {
    private val cfg get() = ConfigRepo.cfg
    private const val REFERER = "https://www.tiktok.com/"

    /** Dữ liệu đã đọc của một bài, giữ lại để bước sau khỏi đọc lại. */
    private class Item(val json: JSONObject, val cookie: String?, val ua: String)

    private fun status(t: Task, s: String) {
        t.message = s
        Engine.changed()
    }

    /** Link đầy đủ sau khi mở link rút gọn (vt.tiktok.com, vm.tiktok.com). */
    fun resolve(t: Task): String {
        t.resolvedUrl?.let { return it }
        val u = if (Regex("/(video|photo)/\\d+").containsMatchIn(t.url)) t.url
        else try { Http.finalUrl(t.url, t, cfg.desktopUa) } catch (e: CancelledException) { throw e } catch (e: Exception) { t.url }
        t.resolvedUrl = u
        return u
    }

    /** Có phải bài đăng ảnh không, đoán từ link (không tốn thêm yêu cầu nào nếu link đã đầy đủ). */
    fun looksLikePhoto(t: Task): Boolean = try { resolve(t).contains("/photo/") } catch (e: Exception) { false }

    private fun itemId(url: String): String? =
        Regex("/(?:video|photo|v)/(\\d{8,})").find(url)?.groupValues?.get(1)
            ?: Regex("(\\d{15,})").find(url)?.groupValues?.get(1)

    /**
     * Bước "TikTok · trang".
     * @param allowVideo false: chỉ xử lý bài ảnh (và ảnh bìa), bài video thì nhường cho yt-dlp.
     */
    suspend fun viaPage(t: Task, dir: File, allowVideo: Boolean) {
        val item = load(t)
        val j = item.json
        val post = parsePost(j)
        val id = j.optString("id").ifEmpty { itemId(resolve(t)) ?: "tiktok" }
        val name = Engine.safeName(post.title ?: "").take(50).trim().ifEmpty { "tiktok" } + " [$id]"
        if (post.isImagePost || t.cover) {
            Images.downloadPost(t, post, dir, name, REFERER, item.ua, item.cookie)
            return
        }
        if (!allowVideo) throw SkipStepException("bài video, để yt-dlp tải")

        // Dự phòng khi yt-dlp lỗi: tải thẳng link phát (không watermark) trong dữ liệu trang
        val video = j.optJSONObject("video") ?: throw IOException("bài không có video")
        val urls = mutableListOf<String>()
        video.optString("playAddr").takeIf { it.startsWith("http") }?.let { urls += it }
        video.optJSONArray("bitrateInfo")?.let { arr ->
            for (i in 0 until arr.length()) {
                urls += Images.urlList(arr.optJSONObject(i)?.optJSONObject("PlayAddr"))
            }
        }
        if (urls.isEmpty()) throw IOException("dữ liệu trang không có link video")
        post.title?.let { t.title = it }
        if (t.audio) {
            Engine.runYtdlp(t, dir, urls.first(), REFERER, item.ua, item.cookie, name)
            return
        }
        var last: Exception? = null
        for (u in urls.distinct().take(4)) {
            t.check()
            try {
                status(t, "TikTok: đang tải video từ trang...")
                Http.download(u, File(dir, "$name.mp4"), REFERER, item.ua, item.cookie, t) { p ->
                    t.progress = p
                    t.message = "Đang tải $p%"
                    Engine.changed(false)
                }
                return
            } catch (e: CancelledException) {
                throw e
            } catch (e: Exception) {
                last = e
            }
        }
        throw IOException("không tải được link video: ${last?.message}")
    }

    private fun parsePost(j: JSONObject): PostInfo {
        val imgs = mutableListOf<PostImage>()
        val arr = j.optJSONObject("imagePost")?.optJSONArray("images")
        if (arr != null) for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val urls = Images.urlList(o.optJSONObject("imageURL")) + Images.urlList(o.optJSONObject("displayImage"))
            if (urls.isNotEmpty()) imgs += PostImage(urls.distinct())
        }
        val music = mutableListOf<String>()
        j.optJSONObject("music")?.optString("playUrl")?.takeIf { it.startsWith("http") }?.let { music += it }
        val cover = mutableListOf<String>()
        j.optJSONObject("video")?.let { v ->
            for (k in listOf("originCover", "cover", "dynamicCover")) {
                v.optString(k).takeIf { it.startsWith("http") }?.let { cover += it }
            }
        }
        j.optJSONObject("imagePost")?.optJSONObject("cover")?.let { cover += Images.urlList(it.optJSONObject("imageURL")) }
        return PostInfo(j.optString("desc").takeIf { it.isNotBlank() }, imgs, music.distinct(), cover.distinct())
    }

    // ---------------------------------------------------------------- Đọc dữ liệu trang

    @Suppress("UNCHECKED_CAST")
    private fun load(t: Task): Item {
        (t.cache as? Item)?.let { return it }
        val url = resolve(t)
        val id = itemId(url) ?: throw IOException("không tìm thấy mã bài trong $url")
        val page = "https://www.tiktok.com/@_/video/$id"
        status(t, "TikTok: đang đọc trang bài đăng...")
        val item = try {
            fetchDirect(t, page, id)
        } catch (e: CancelledException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: run {
            status(t, "TikTok: trang bị chặn, mở bằng trình duyệt ngầm...")
            fetchViaWebView(t, page, id)
        }
        t.cache = item
        return item
    }

    /** Tải HTML trang; lần đầu TikTok thường chỉ cấp cookie, nên lặp lại một lần kèm cookie vừa nhận. */
    private fun fetchDirect(t: Task, page: String, id: String): Item? {
        val ua = cfg.desktopUa
        var cookie = CookieJar.header(page) ?: ""
        repeat(2) {
            t.check()
            val conn = URL(page).openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 15000
                conn.readTimeout = 25000
                conn.setRequestProperty("User-Agent", ua)
                conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9,vi;q=0.8")
                conn.setRequestProperty("Referer", REFERER)
                if (cookie.isNotEmpty()) conn.setRequestProperty("Cookie", cookie)
                val html = conn.inputStream.bufferedReader().use { it.readText() }
                // Gom cookie máy chủ vừa cấp (tt_chain_token, ttwid...) — cần cho cả link ảnh/video
                val got = conn.headerFields.entries
                    .filter { it.key != null && it.key.equals("set-cookie", true) }
                    .flatMap { it.value }
                    .map { it.substringBefore(';').trim() }
                    .filter { it.contains('=') }
                if (got.isNotEmpty()) {
                    val map = LinkedHashMap<String, String>()
                    (cookie.split(";") + got).map { it.trim() }.filter { it.contains('=') }
                        .forEach { map[it.substringBefore('=')] = it.substringAfter('=') }
                    cookie = map.entries.joinToString("; ") { "${it.key}=${it.value}" }
                }
                extractItem(scriptJson(html), id)?.let { return Item(it, cookie.ifEmpty { null }, ua) }
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    private fun scriptJson(html: String): String {
        for (key in listOf("__UNIVERSAL_DATA_FOR_REHYDRATION__", "SIGI_STATE")) {
            val i = html.indexOf("id=\"$key\"")
            if (i < 0) continue
            val s = html.indexOf('>', i) + 1
            val e = html.indexOf("</script>", s)
            if (s > 0 && e > s) return html.substring(s, e)
        }
        return ""
    }

    /** Lấy object bài đăng: webapp.video-detail → itemInfo.itemStruct (hoặc ItemModule[id] kiểu cũ). */
    private fun extractItem(raw: String, id: String): JSONObject? {
        if (raw.isBlank()) return null
        val root = try { JSONObject(raw) } catch (e: Exception) { return null }
        root.optJSONObject("__DEFAULT_SCOPE__")?.optJSONObject("webapp.video-detail")
            ?.optJSONObject("itemInfo")?.optJSONObject("itemStruct")
            ?.takeIf { it.optString("id").isEmpty() || it.optString("id") == id }
            ?.let { return it }
        root.optJSONObject("ItemModule")?.optJSONObject(id)?.let { return it }
        return findById(root, id)
    }

    private fun findById(node: Any?, id: String): JSONObject? {
        when (node) {
            is JSONObject -> {
                if (node.optString("id") == id && (node.has("imagePost") || node.has("video"))) return node
                for (k in node.keys()) findById(node.opt(k), id)?.let { return it }
            }
            is JSONArray -> for (i in 0 until node.length()) findById(node.opt(i), id)?.let { return it }
        }
        return null
    }

    private fun jsString(raw: String?): String = try {
        (JSONTokener(raw ?: "\"\"").nextValue() as? String) ?: ""
    } catch (e: Exception) { "" }

    /** Mở trang bằng trình duyệt nhúng chạy ngầm (qua được kiểm tra chống bot), đọc dữ liệu trang. */
    private fun fetchViaWebView(t: Task, page: String, id: String): Item {
        val act = Engine.host() ?: throw IOException("cần mở app để dùng trình duyệt nhúng")
        val ua = cfg.desktopUa
        val latch = CountDownLatch(1)
        var found: JSONObject? = null
        var webRef: WebView? = null
        val endAt = System.currentTimeMillis() + 25_000
        act.runOnUiThread {
            val web = WebUi.newWebView(act, ua)
            webRef = web
            WebUi.attachHidden(act, web, 1280, 900)
            web.loadUrl(page)
            val handler = Handler(Looper.getMainLooper())
            val poll = object : Runnable {
                override fun run() {
                    if (t.cancelled || latch.count == 0L || System.currentTimeMillis() > endAt) { latch.countDown(); return }
                    web.evaluateJavascript(JS_TT_DATA) { raw ->
                        found = extractItem(jsString(raw), id)
                        if (found != null) latch.countDown() else handler.postDelayed(this, 1000)
                    }
                }
            }
            handler.postDelayed(poll, 2000)
        }
        latch.await(40, TimeUnit.SECONDS)
        act.runOnUiThread {
            try { CookieJar.export(act) } catch (_: Exception) {}
            WebUi.dispose(webRef)
        }
        t.check()
        val j = found ?: throw IOException("không đọc được dữ liệu bài đăng TikTok")
        return Item(j, CookieJar.header(page), ua)
    }
}
