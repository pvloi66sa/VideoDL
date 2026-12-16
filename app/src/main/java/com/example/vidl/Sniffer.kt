package com.example.vidl

import android.app.Dialog
import android.util.Base64
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Đọc thẻ <video>, thẻ og:video; tự bấm phát (tắt tiếng) để trang tải luồng video.
 * Link blob: bị bỏ qua vì luồng thật đã được bắt ở tầng mạng.
 */
private const val JS_SNIFF = """
(function(){
  var out=[];
  try{
    var vs=document.querySelectorAll('video');
    for(var i=0;i<vs.length;i++){
      var v=vs[i]; var s=v.currentSrc||v.src;
      if(s&&s.indexOf('blob:')!==0) out.push(s);
      var ss=v.querySelectorAll('source');
      for(var j=0;j<ss.length;j++){ if(ss[j].src) out.push(ss[j].src); }
      try{ if(v.paused && !v.__vdTried){ v.__vdTried=1; v.muted=true; var p=v.play(); if(p&&p.catch)p.catch(function(){}); } }catch(e){}
    }
    var ms=document.querySelectorAll('meta[property="og:video"],meta[property="og:video:url"],meta[property="og:video:secure_url"],meta[name="twitter:player:stream"]');
    for(var k=0;k<ms.length;k++){ var c=ms[k].getAttribute('content'); if(c) out.push(c); }
  }catch(e){}
  var t='', img='';
  try{
    var og=document.querySelector('meta[property="og:title"]');
    t=(og&&og.getAttribute('content'))||document.title||'';
    var oi=document.querySelector('meta[property="og:image"],meta[property="og:image:secure_url"],meta[name="twitter:image"]');
    img=(oi&&oi.getAttribute('content'))||'';
    if(!img){ var v0=document.querySelector('video[poster]'); if(v0) img=v0.poster||''; }
  }catch(e){}
  return JSON.stringify({t:t, u:out, img:img, n:document.querySelectorAll('video').length});
})()
"""

/**
 * Dò video cho mọi trang: mở trang trong trình duyệt nhúng (dùng phiên đăng nhập của bạn),
 * bắt mọi yêu cầu tải video/luồng m3u8 mà trang gửi đi, rồi tải bản lớn nhất bằng yt-dlp.
 * Đây là cách dự phòng cho những trang yt-dlp không hỗ trợ hoặc chặn tải.
 */
object Sniffer {
    private val cfg get() = ConfigRepo.cfg

    private class Found(val url: String, val referer: String?, val fromDom: Boolean)
    private class Result(val found: List<Found>, val title: String?, val ua: String, val pageUrl: String, val image: String?)

    private fun isManifest(u: String) = Regex("\\.(m3u8|mpd)(\\?|#|$)", RegexOption.IGNORE_CASE).containsMatchIn(u)

    suspend fun run(t: Task, dir: File) {
        t.message = "Dò video bằng trình duyệt (chạy ngầm)..."
        Engine.changed()
        var r = stage(t, false, cfg.sniffHiddenSec.toLong())
        t.check()
        if (t.cover) {
            // Chế độ ảnh bìa: lấy ảnh đại diện trang (og:image / poster của video)
            var img = r.image
            if (img.isNullOrEmpty()) {
                r = stage(t, true, cfg.sniffVisibleSec.toLong())
                img = r.image
            }
            if (img.isNullOrEmpty()) throw IOException("trang không có ảnh bìa")
            r.title?.takeIf { it.isNotBlank() }?.let { if (t.title.isNullOrBlank()) t.title = it }
            val name = Engine.safeName(r.title ?: "").ifEmpty { t.site.name } + " cover"
            Images.downloadAny(t, listOf(img), dir, name, "jpg", r.pageUrl, r.ua, CookieJar.header(img))
                ?: throw IOException("không tải được ảnh bìa")
            return
        }
        if (r.found.isEmpty()) {
            t.message = "Mở trang để bạn xem: bấm phát video hoặc đăng nhập nếu trang yêu cầu..."
            Engine.changed()
            r = stage(t, true, cfg.sniffVisibleSec.toLong())
            t.check()
        }
        if (r.found.isEmpty()) throw IOException("không thấy video nào trên trang")

        val pick = choose(t, r) ?: throw IOException("thấy ${r.found.size} link nhưng không link nào là video tải được")
        r.title?.takeIf { it.isNotBlank() }?.let { if (t.title.isNullOrBlank()) t.title = it }
        val video = pick.first
        val audio = pick.second
        val name = Engine.safeName(r.title ?: "").ifEmpty { t.site.name } + " [" + Integer.toHexString(video.url.hashCode()) + "]"
        t.message = "Đã tìm thấy video, đang tải..."
        Engine.changed()
        if (audio != null) {
            // Hình và tiếng ở hai link riêng: tải cả hai rồi ghép
            Engine.runYtdlpPair(t, dir, video.url, audio.url, video.referer ?: r.pageUrl, r.ua, name)
        } else {
            Engine.runYtdlp(
                t, dir, video.url,
                referer = video.referer ?: r.pageUrl,
                ua = r.ua,
                cookieHeader = CookieJar.header(video.url),
                title = name
            )
        }
    }

    /** Thẻ mã hóa Instagram/Facebook giấu trong tham số efg (base64 JSON), vd "...dash_baseline_1_v1" hay "..._audio". */
    private fun efgTag(u: String): String {
        val m = Regex("[?&]efg=([^&#]+)").find(u) ?: return ""
        val raw = try { URLDecoder.decode(m.groupValues[1], "UTF-8") } catch (e: Exception) { m.groupValues[1] }
        for (flags in intArrayOf(Base64.DEFAULT, Base64.URL_SAFE)) {
            try { return String(Base64.decode(raw, flags), Charsets.UTF_8) } catch (_: Exception) {}
        }
        return ""
    }

    private fun isAudio(u: String): Boolean =
        u.contains("mime_type=audio", true) || u.contains("/audio/", true) || efgTag(u).contains("audio", true)

    /** Link chỉ có hình, không có tiếng (luồng DASH của Instagram/Facebook). */
    private fun isVideoOnly(u: String): Boolean {
        val tag = efgTag(u)
        return tag.contains("dash", true) && !tag.contains("audio", true) && !tag.contains("progressive", true)
    }

    private fun probeBest(t: Task, r: Result, list: List<Found>, minSize: Long, label: String): Found? {
        var best: Found? = null
        var bestSize = -2L
        list.forEachIndexed { i, f ->
            t.message = "Kiểm tra $label ${i + 1}/${list.size}..."
            Engine.changed()
            val p = Http.probe(f.url, f.referer ?: r.pageUrl, r.ua, CookieJar.header(f.url), t) ?: return@forEachIndexed
            val okType = p.type.startsWith("video") || p.type.startsWith("audio") || p.type.contains("octet-stream") ||
                p.type.isEmpty() || p.type.contains("mpegurl") || p.type.contains("dash")
            if (!okType) return@forEachIndexed
            // Không biết dung lượng (luồng chunked, size = -1) vẫn nhận, nhưng xếp sau
            if (p.size in 0..minSize) return@forEachIndexed
            if (p.size > bestSize) { bestSize = p.size; best = f }
        }
        return best
    }

    /**
     * Ưu tiên luồng m3u8/mpd (chọn được chất lượng); không có thì lấy file video lớn nhất.
     * Nếu file đó chỉ có hình (DASH), tìm thêm link tiếng lớn nhất để ghép.
     */
    private fun choose(t: Task, r: Result): Pair<Found, Found?>? {
        val audios = r.found.filter { isAudio(it.url) }
        val videos = r.found.filter { !isAudio(it.url) }
        val manifests = videos.filter { isManifest(it.url) }
        if (manifests.isNotEmpty()) {
            return Pair(manifests.firstOrNull { it.url.contains("master", true) } ?: manifests.first(), null)
        }
        val video = probeBest(t, r, videos.take(12), cfg.minFileSize, "link video")
        if (video == null) {
            // Chỉ bắt được tiếng: vẫn dùng được khi người dùng chỉ cần MP3
            if (t.audio) probeBest(t, r, audios.take(6), 10_000L, "link âm thanh")?.let { return Pair(it, null) }
            return null
        }
        if (isVideoOnly(video.url) && audios.isNotEmpty()) {
            val audio = probeBest(t, r, audios.take(6), 10_000L, "link âm thanh")
            return Pair(video, audio)
        }
        return Pair(video, null)
    }

    private val rangeKeys = setOf("bytestart", "byteend", "range", "_nc_range")

    /** Instagram/Facebook tải video thành từng đoạn (bytestart/byteend); bỏ các tham số đó để lấy cả file. */
    private fun stripRange(u: String): String {
        val q = u.indexOf('?')
        if (q < 0) return u
        val h = u.indexOf('#', q).let { if (it < 0) u.length else it }
        val params = u.substring(q + 1, h).split('&')
            .filter { it.isNotEmpty() && it.substringBefore('=').lowercase() !in rangeKeys }
        return u.substring(0, q) + (if (params.isEmpty()) "" else "?" + params.joinToString("&")) + u.substring(h)
    }

    private fun jsString(raw: String?): String = try {
        (JSONTokener(raw ?: "\"\"").nextValue() as? String) ?: ""
    } catch (e: Exception) { "" }

    private fun stage(t: Task, visible: Boolean, timeoutSec: Long): Result {
        val act = Engine.host() ?: throw IOException("cần mở app để dùng trình duyệt nhúng")
        val ua = if (t.site.desktopUa) cfg.desktopUa else cfg.mobileUa
        val inc = try { Regex(cfg.sniffInclude, RegexOption.IGNORE_CASE) } catch (e: Exception) { Regex("\\.(mp4|m3u8)") }
        val exc = try { Regex(cfg.sniffExclude, RegexOption.IGNORE_CASE) } catch (e: Exception) { Regex("\\.(ts|m4s)(\\?|$)") }
        val found = LinkedHashMap<String, Found>()
        val latch = CountDownLatch(1)
        var title: String? = null
        var image: String? = null
        var firstAt = 0L
        var webRef: WebView? = null
        var dialogRef: Dialog? = null
        val endAt = System.currentTimeMillis() + timeoutSec * 1000

        fun consider(raw: String, ref: String?, fromDom: Boolean) {
            if (!(raw.startsWith("http://") || raw.startsWith("https://"))) return
            val u = stripRange(raw)
            if (exc.containsMatchIn(u)) return
            if (!fromDom && !inc.containsMatchIn(u)) return
            synchronized(found) {
                if (!found.containsKey(u)) {
                    found[u] = Found(u, ref, fromDom)
                    if (firstAt == 0L) firstAt = System.currentTimeMillis()
                }
            }
        }

        act.runOnUiThread {
            val web = WebUi.newWebView(act, ua, autoplay = true)
            web.webViewClient = object : WebUi.SafeClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    if (!request.isForMainFrame) consider(request.url.toString(), request.requestHeaders["Referer"], false)
                    return null
                }
            }
            web.loadUrl(t.url)
            webRef = web
            var info: android.widget.TextView? = null
            if (visible) {
                val p = WebUi.panel(
                    act, web,
                    "Đang dò video trên trang. Nếu video chưa tự phát, hãy bấm phát. " +
                        "Nếu trang yêu cầu đăng nhập, hãy đăng nhập ngay tại đây.",
                    listOf(
                        WebAction("Tải lại") { web.reload() },
                        WebAction("Dùng video này", primary = true) { d -> d.dismiss() },
                        WebAction("Hủy", danger = true) { d ->
                            synchronized(found) { found.clear() }
                            d.dismiss()
                        }
                    )
                )
                p.dialog.setOnDismissListener { latch.countDown() }
                p.dialog.show()
                dialogRef = p.dialog
                info = p.info
            } else {
                WebUi.attachHidden(act, web)
            }

            val handler = Handler(Looper.getMainLooper())
            val poll = object : Runnable {
                override fun run() {
                    if (t.cancelled || latch.count == 0L) { latch.countDown(); return }
                    val now = System.currentTimeMillis()
                    if (now > endAt) { latch.countDown(); return }
                    web.evaluateJavascript(JS_SNIFF) { raw ->
                        try {
                            val o = JSONObject(jsString(raw).ifEmpty { "{}" })
                            o.optString("t").takeIf { it.isNotBlank() }?.let { title = it }
                            o.optString("img").takeIf { it.startsWith("http") || it.startsWith("//") }?.let {
                                image = Images.normUrl(it)
                                // Chỉ cần ảnh bìa: có ảnh là xong
                                if (t.cover && firstAt == 0L) firstAt = System.currentTimeMillis() - 10_000
                            }
                            val a = o.optJSONArray("u")
                            if (a != null) for (i in 0 until a.length()) consider(a.optString(i), web.url, true)
                        } catch (_: Exception) {}
                        val n = synchronized(found) { found.size }
                        info?.text = if (n == 0) "Đang dò video trên trang. Nếu video chưa tự phát, hãy bấm phát. " +
                            "Nếu trang yêu cầu đăng nhập, hãy đăng nhập ngay tại đây."
                        else "Đã thấy $n link video. App sẽ tự tải sau vài giây, hoặc bấm \"Dùng video này\"."
                        // Đợi thêm một chút sau link đầu tiên để gom đủ các bản chất lượng
                        val wait = if (visible) 6000 else 4000
                        if (firstAt > 0 && System.currentTimeMillis() - firstAt > wait) latch.countDown()
                        else handler.postDelayed(this, 1000)
                    }
                }
            }
            handler.postDelayed(poll, 2500)
        }

        latch.await(timeoutSec + 15, TimeUnit.SECONDS)
        val pageUrl = t.url
        act.runOnUiThread {
            CookieManager.getInstance().flush()
            try { CookieJar.export(act) } catch (_: Exception) {}
            try { dialogRef?.setOnDismissListener(null); dialogRef?.dismiss() } catch (_: Exception) {}
            WebUi.dispose(webRef)
        }
        t.check()
        val list = synchronized(found) { found.values.toList() }
        return Result(list, title, ua, pageUrl, image)
    }
}
