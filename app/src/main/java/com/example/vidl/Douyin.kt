package com.example.vidl

import android.app.Dialog
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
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
              if((su.indexOf('aweme/detail')>=0||su.indexOf('slidesinfo')>=0) && t.length>50) window.__vdCap=t;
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
          if((u.indexOf('aweme/detail')>=0||u.indexOf('slidesinfo')>=0) && t.length>50) window.__vdCap=t;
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
  var vids=[];
  try{
    var vs=document.querySelectorAll('video, video source');
    for(var i=0;i<vs.length;i++){
      var s=vs[i].currentSrc||vs[i].src||'';
      if(s && s.indexOf('blob:')!==0 && vids.indexOf(s)<0) vids.push(s);
    }
  }catch(e){}
  return JSON.stringify({rd:!!document.getElementById('RENDER_DATA'),api:out,vids:vids});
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

/**
 * Ghép thẻ <video> với ảnh của bài (__KEYS__ = mã riêng của từng ảnh, có trong link ảnh).
 * Phần chuyển động của ảnh động luôn nằm CHỒNG LÊN đúng ảnh của nó; quảng cáo, video đề xuất nằm chỗ khác.
 * Nên chỉ nhận video có ảnh xem trước (poster) là ảnh của bài, hoặc trùng khít (≥ 50% diện tích) với ảnh đó
 * VÀ cùng nằm trong một khung nhỏ (khung cha chung không lớn quá 3 lần video/ảnh) — để một slide băng chuyền
 * bị đẩy ra ngoài màn hình không "trùng" nhầm với quảng cáo nằm đúng chỗ đó.
 * Ảnh có thể là thẻ <img> hoặc ảnh nền CSS.
 */
private const val JS_LIVE = """
(function(keys){
  var out=[];
  try{
    function keyOf(s){ s=s||''; var f=-1; for(var k=0;k<keys.length;k++){ if(keys[k]&&s.indexOf(keys[k])>=0){ if(f>=0&&f!==k) return -2; f=k; } } return f; }
    function ov(a,b){
      var x=Math.max(0,Math.min(a.right,b.right)-Math.max(a.left,b.left));
      var y=Math.max(0,Math.min(a.bottom,b.bottom)-Math.max(a.top,b.top));
      return x*y/Math.max(1,a.width*a.height);
    }
    function lca(a,b){ var seen=[]; for(var x=a;x;x=x.parentElement) seen.push(x); for(var y=b;y;y=y.parentElement){ if(seen.indexOf(y)>=0) return y; } return null; }
    function near(v,vr,h){
      var c=lca(v,h.e); if(!c) return false;
      var cr=c.getBoundingClientRect();
      return cr.width*cr.height <= 3*Math.max(vr.width*vr.height, h.r.width*h.r.height);
    }
    var holders=[];
    var els=document.querySelectorAll('img,[style*="url("]');
    for(var i=0;i<els.length;i++){
      var e=els[i];
      var k=keyOf((e.currentSrc||e.src||'')+' '+(e.getAttribute('style')||''));
      if(k<0) continue;
      var r=e.getBoundingClientRect();
      if(r.width>20&&r.height>20) holders.push({k:k,r:r,e:e});
    }
    var vs=document.querySelectorAll('video');
    for(var j=0;j<vs.length;j++){
      var v=vs[j]; var s=v.currentSrc||v.src||'';
      if(!s){ var so=v.querySelector('source'); if(so) s=so.src||''; }
      if(!s||s.indexOf('blob:')===0) continue;
      var hit=keyOf(v.getAttribute('poster')||'');
      if(hit<0){
        var vr=v.getBoundingClientRect();
        if(vr.width<=20||vr.height<=20) continue;
        var best=-1, bestOv=0, amb=false;
        for(var h=0;h<holders.length;h++){
          var o=ov(vr,holders[h].r);
          if(o>=0.5 && near(v,vr,holders[h])){ if(best>=0&&holders[h].k!==best) amb=true; if(o>bestOv){ bestOv=o; best=holders[h].k; } }
        }
        if(amb) continue;
        hit=best;
      }
      if(hit>=0) out.push({i:hit,s:s});
    }
  }catch(e){}
  return JSON.stringify(out);
})(__KEYS__)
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

/**
 * Douyin: API web nằm sau chữ ký a_bogus nên yt-dlp gần như luôn bị chặn.
 * Ba cách, thử lần lượt:
 *  1. Trang chia sẻ di động (iesdouyin.com) + cookie ttwid ẩn danh — chạy ngầm, không cần đăng nhập.
 *  2. Trình duyệt nhúng mở trang video và lắng nghe chính các yêu cầu trang gửi đi.
 *  3. yt-dlp (do Engine gọi).
 */
object Douyin {
    private val cfg get() = ConfigRepo.cfg
    private const val REFERER = "https://www.douyin.com/"

    /** res = cạnh dài của khung hình (0 = không rõ). */
    private class Cand(val url: String, val ua: String, val res: Int = 0)
    private class WebResult(
        val cands: List<Cand>, val videoIds: Set<String>, val title: String?, val post: PostInfo?,
        val domLive: Map<Int, String> = emptyMap()
    )

    private fun status(t: Task, s: String) {
        t.message = s
        Engine.changed()
    }

    fun ytdlpUrl(t: Task): String = t.douyinId?.let { cfg.videoPageUrl.replace("{id}", it) } ?: t.url

    private fun ttwidFile() = File(Engine.app.filesDir, "ttwid.txt")

    /** Mã video: lấy thẳng trong link nếu có, không thì theo dõi chuyển hướng của link rút gọn. */
    private fun videoId(t: Task): String {
        t.douyinId?.let { return it }
        val rx = Regex(cfg.shortLinkIdRegex)
        rx.find(t.url)?.let { t.douyinId = it.value; return it.value }
        status(t, "Douyin: đang mở link...")
        val fin = try {
            Http.finalUrl(t.url, t)
        } catch (e: CancelledException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Không mở được link Douyin: ${e.message}")
        }
        val id = rx.find(fin)?.value ?: throw IOException("Không tìm thấy mã video trong $fin")
        t.douyinId = id
        return id
    }

    // ---------------------------------------------------------------- Cách 1: trang chia sẻ + ttwid

    suspend fun viaShare(t: Task, dir: File) {
        val id = videoId(t)
        status(t, "Douyin: đọc trang chia sẻ...")
        try {
            val ck = "ttwid=" + ttwid()
            val web = resolveShare(t, id, ck)
            deliver(t, web, id, dir, ck, cfg.mobileUa)
        } catch (e: CancelledException) {
            throw e
        } catch (e: Exception) {
            // ttwid có thể đã hỏng/hết hạn: xóa để lần sau đăng ký lại
            ttwidFile().delete()
            throw e
        }
    }

    private fun registerTtwid(): String {
        val conn = URL(cfg.ttwidRegisterUrl).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", cfg.mobileUa)
            conn.outputStream.use { it.write(cfg.ttwidBody.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode != 200) throw IOException("đăng ký ttwid lỗi HTTP ${conn.responseCode}")
            try { conn.inputStream.use { it.readBytes() } } catch (_: Exception) {}
            for ((k, v) in conn.headerFields) {
                if (k != null && k.equals("set-cookie", true)) {
                    for (c in v) Regex("ttwid=([^;]+)").find(c)?.let { return it.groupValues[1] }
                }
            }
            throw IOException("máy chủ không trả ttwid")
        } finally {
            conn.disconnect()
        }
    }

    /** ttwid dùng được lâu; lưu lại để lần sau khỏi đăng ký. */
    private fun ttwid(): String {
        val f = ttwidFile()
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
     * Đọc trang chia sẻ. Bài video nằm ở /share/video/, bài đăng ảnh (图文) ở /share/note/;
     * thử lần lượt cho tới khi có dữ liệu dùng được.
     */
    private fun resolveShare(t: Task, id: String, cookie: String): WebResult {
        var lastErr: Exception? = null
        for (tpl in listOf(cfg.sharePageUrl, cfg.notePageUrl).distinct()) {
            t.check()
            try {
                val r = readSharePage(t, tpl.replace("{id}", id), cookie)
                if (r.cands.isNotEmpty() || r.post?.isImagePost == true ||
                    (t.cover && r.post?.coverUrls?.isNotEmpty() == true)
                ) return r
                lastErr = IOException("không có link phát trong dữ liệu")
            } catch (e: CancelledException) {
                throw e
            } catch (e: Exception) {
                lastErr = e
            }
        }
        throw lastErr ?: IOException("trang chia sẻ không có dữ liệu")
    }

    private fun readSharePage(t: Task, url: String, cookie: String): WebResult {
        val conn = Http.open(url, cfg.shareReferer, cfg.mobileUa, cookie, t)
        val html = try { conn.inputStream.bufferedReader().use { it.readText() } } finally { conn.disconnect() }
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
        // playwm = bản có watermark, play = bản gốc
        return WebResult(
            cands.map { Cand(it.url.replace(cfg.watermarkFrom, cfg.watermarkTo), it.ua, it.res) }.distinctBy { it.url },
            ids, title, parsePost(item)
        )
    }

    /** Chọn cách tải theo loại bài: bài ảnh / ảnh bìa thì tải ảnh, còn lại tải video. */
    private suspend fun deliver(t: Task, web: WebResult, id: String, dir: File, cookie: String?, ua: String) {
        var post = web.post
        if (post != null && post.isImagePost && !t.audio && !t.cover && Prefs.liveVideo &&
            post.images.none { it.liveUrls.isNotEmpty() }
        ) {
            post = withLivePhotos(t, id, post)
            if (post.images.none { it.liveUrls.isNotEmpty() }) {
                t.note = "chỉ lấy được ảnh tĩnh: Douyin không cho lấy phần chuyển động của ảnh động từ ngoài app Douyin"
            }
        }
        if (post != null && (post.isImagePost || t.cover)) {
            val name = Engine.safeName(post.title ?: web.title ?: "").take(50).trim().ifEmpty { "douyin" } + " [$id]"
            Images.downloadPost(t, post, dir, name, REFERER, ua, cookie)
            return
        }
        downloadBest(t, web, id, dir, cookie)
    }

    /**
     * Trang chia sẻ di động thường chỉ có ảnh tĩnh: phần chuyển động của ảnh động (实况) không nằm trong dữ liệu.
     * Mở trang bài trên douyin.com bằng trình duyệt ngầm để lấy nó — từ dữ liệu chi tiết trang tự tải,
     * hoặc từ chính các thẻ <video> trang gắn vào khi hiển thị ảnh động.
     */
    private fun withLivePhotos(t: Task, id: String, post: PostInfo): PostInfo {
        if (Engine.host() == null) return post
        status(t, "Douyin: tìm phần chuyển động của ảnh động...")
        val keys = post.images.map { imageKey(it.urls) }
        var r: WebResult? = null
        for ((page, ua) in listOf(
            cfg.slidesPageUrl.replace("{id}", id) to cfg.mobileUa,   // trang chia sẻ dành riêng cho ảnh động
            cfg.noteWebUrl.replace("{id}", id) to cfg.desktopUa      // trang bài trên douyin.com
        )) {
            t.check()
            val got = try {
                runWebStage(t, id, false, 15, pageUrl = page, needLive = true, ua = ua, liveKeys = keys)
            } catch (e: CancelledException) {
                throw e
            } catch (e: Exception) {
                null
            } ?: continue
            r = got
            val live = got.post?.images?.any { it.liveUrls.isNotEmpty() } == true
            if (live || got.domLive.isNotEmpty()) break
        }
        if (r == null) return post
        // Dữ liệu chi tiết có ảnh động: dùng luôn (đủ cả ảnh lẫn video từng ảnh)
        r.post?.takeIf { p -> p.images.any { it.liveUrls.isNotEmpty() } }?.let { p ->
            return PostInfo(p.title ?: post.title, p.images, p.musicUrls.ifEmpty { post.musicUrls }, p.coverUrls.ifEmpty { post.coverUrls })
        }
        if (r.domLive.isEmpty()) return post
        // Video lấy từ trang, đã ghép đúng ảnh (mỗi ảnh tối đa một video)
        val imgs = post.images.mapIndexed { i, img -> PostImage(img.urls, listOfNotNull(r.domLive[i])) }
        return PostInfo(post.title, imgs, post.musicUrls, post.coverUrls)
    }

    /** Mã riêng của ảnh trong link, vd. ".../tos-cn-i-0813c001/o0hEIAY5AfWtAIl...~tplv-..." → "o0hEIAY5AfWtAIl..." */
    private fun imageKey(urls: List<String>): String? =
        urls.firstNotNullOfOrNull { Regex("/([A-Za-z0-9_-]{16,})~").find(it)?.groupValues?.get(1) }

    /** Đọc ảnh, ảnh động, nhạc nền, ảnh bìa — chấp nhận cả kiểu tên trường của API (snake_case) và web (camelCase). */
    private fun parsePost(d: JSONObject): PostInfo {
        val imgs = mutableListOf<PostImage>()
        val arr = d.optJSONArray("images") ?: d.optJSONObject("image_post_info")?.optJSONArray("images")
        if (arr != null) for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            // url_list là ảnh gốc không watermark (download_url_list mới có watermark)
            val urls = Images.urlList(o) + Images.urlList(o.optJSONObject("display_image"))
            if (urls.isEmpty()) continue
            // Ảnh động (实况): mỗi ảnh có object "video" riêng chứa đoạn chuyển động
            val live = mutableListOf<Cand>()
            collectPlayUrls(o, live)   // thường ở images[i].video.play_addr, nhưng tên trường hay đổi
            val liveUrls = live.map { normUrl(it.url).replace(cfg.watermarkFrom, cfg.watermarkTo) }
                .filter { looksLikeVideoUrl(it) }.distinct()
            imgs += PostImage(urls.distinct(), liveUrls)
        }
        val music = mutableListOf<String>()
        d.optJSONObject("music")?.let { m ->
            for (k in listOf("play_url", "playUrl")) {
                val p = m.optJSONObject(k) ?: continue
                music += Images.urlList(p)
                p.optString("uri").takeIf { it.startsWith("http") }?.let { music += it }
            }
            m.optString("playUrl").takeIf { it.startsWith("http") }?.let { music += it }
        }
        val cover = mutableListOf<String>()
        val video = d.optJSONObject("video")
        if (video != null) for (k in listOf("origin_cover", "originCover", "cover", "dynamic_cover", "coverUrlList")) {
            when (val v = video.opt(k)) {
                is JSONObject -> cover += Images.urlList(v)
                is JSONArray -> cover += Images.strings(v)
                is String -> Images.normUrl(v).takeIf { it.startsWith("http") }?.let { cover += it }
            }
        }
        return PostInfo(d.optString("desc").takeIf { it.isNotBlank() }, imgs, music.distinct(), cover.distinct())
    }

    // ---------------------------------------------------------------- Đọc dữ liệu video

    /** Tìm đệ quy object "item" của video (có cả "video" và "desc"). */
    private fun findItem(node: Any?): JSONObject? {
        when (node) {
            is JSONObject -> {
                if (node.has("desc") && (node.optJSONObject("video") != null || node.optJSONArray("images") != null)) return node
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
            if (vi != null) sb.append("item_list=").append(vi.optJSONArray("item_list")?.length() ?: -1).append("; ")
            else sb.append("không có videoInfoRes; ")
        }
        return sb.toString().take(200)
    }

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

    /** Tìm object chi tiết video có đúng mã — để không nhầm sang video khác hay quảng cáo. */
    private fun findAwemeById(node: Any?, id: String): JSONObject? {
        when (node) {
            is JSONObject -> {
                val aid = node.optString("awemeId").ifEmpty { node.optString("aweme_id") }
                if (aid == id && (node.optJSONObject("video") != null || node.optJSONArray("images") != null)) return node
                for (k in node.keys()) findAwemeById(node.opt(k), id)?.let { return it }
            }
            is JSONArray -> for (i in 0 until node.length()) findAwemeById(node.opt(i), id)?.let { return it }
        }
        return null
    }

    /** Thu thập mọi link phát trong object "video", kèm độ phân giải khi Douyin có ghi. */
    private fun collectPlayUrls(node: Any?, out: MutableList<Cand>) {
        val ua = cfg.desktopUa
        when (node) {
            is JSONObject -> {
                for (k in node.keys()) {
                    val v = node.opt(k)
                    if (k == "playAddr" && v is JSONArray) {
                        for (i in 0 until v.length()) {
                            val src = v.optJSONObject(i)?.optString("src") ?: ""
                            if (src.isNotEmpty()) out.add(Cand(src, ua))
                        }
                    } else if (k == "play_addr" && v is JSONObject) {
                        val res = maxOf(v.optInt("width"), v.optInt("height"))
                        val a = v.optJSONArray("url_list")
                        if (a != null) for (i in 0 until a.length()) out.add(Cand(a.optString(i), ua, res))
                    } else if (k == "playApi" && v is String && v.isNotEmpty()) {
                        out.add(Cand(v, ua))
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
        val video = d.optJSONObject("video") ?: return d.optString("desc")
        val tmp = mutableListOf<Cand>()
        collectPlayUrls(video, tmp)
        for (c in tmp) {
            val u = normUrl(c.url)
            if (looksLikeVideoUrl(u)) out.add(Cand(u, c.ua, c.res))
        }
        collectUris(video, ids)
        return d.optString("desc")
    }

    // ---------------------------------------------------------------- Cách 2: trình duyệt nhúng

    @Volatile private var lastDiag = ""
    @Volatile private var lastGated = false
    @Volatile private var lastLoading = false

    suspend fun viaWeb(t: Task, dir: File) {
        val id = videoId(t)
        val web = fetchViaWebView(t, id)
        val ck = ttwidFile().takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() }?.let { "ttwid=$it" }
        deliver(t, web, id, dir, ck, cfg.desktopUa)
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
                return (0 until a.length()).joinToString(" ") { a.optString(it) }
            }
            lastDiag = ("cờ=" + fl.joinToString(",") + "; rd=" + o.optBoolean("rd") + "; api=" + o.optInt("st") +
                "; số yêu cầu=" + o.optInt("n") + "; detail=[" + list("det") + "]; cuối=[" + list("log") + "]" +
                "; đầu=\"" + o.optString("text") + "\"; đuôi=\"" + o.optString("tail") + "\"").take(560)
        } catch (e: Exception) {
            lastDiag = raw.take(200)
        }
    }

    /**
     * Bước 1 chạy NGẦM. Nếu Douyin không trả dữ liệu, bước 2 mở cửa sổ để bạn hoàn thành xác minh (nếu có);
     * app tự lấy video và đóng cửa sổ ngay khi dữ liệu về. Chỉ nhận dữ liệu có ĐÚNG mã video bạn dán.
     */
    private fun fetchViaWebView(t: Task, id: String): WebResult {
        status(t, "Douyin: mở trang video trong trình duyệt ngầm (~20 giây)...")
        runWebStage(t, id, false, 20)?.let { return it }
        t.check()
        status(t, "Douyin: cần bạn xác minh trong cửa sổ vừa mở; app sẽ tự lấy video khi xong...")
        var closed = false
        runWebStage(t, id, true, 180, onUserClose = { closed = true })?.let { return it }
        t.check()
        val msg = when {
            closed -> "Bạn đã đóng cửa sổ trước khi Douyin trả dữ liệu video."
            lastGated -> "Douyin yêu cầu xác minh nhưng chưa hoàn thành."
            lastLoading -> "Trang Douyin kẹt ở bước \"đang tải dữ liệu video\"."
            else -> "Douyin chưa trả dữ liệu video."
        }
        throw IOException("$msg [Chẩn đoán: $lastDiag]")
    }

    /**
     * @param pageUrl trang cần mở (mặc định trang video)
     * @param needLive chỉ đi tìm đoạn chuyển động của ảnh động: chờ tới khi thấy, thay vì dừng ngay khi có dữ liệu bài
     */
    private fun runWebStage(
        t: Task, id: String, visible: Boolean, timeoutSec: Long,
        pageUrl: String = cfg.videoPageUrl.replace("{id}", id), needLive: Boolean = false,
        ua: String = cfg.desktopUa, liveKeys: List<String?>? = null,
        onUserClose: (() -> Unit)? = null
    ): WebResult? {
        val act = Engine.host() ?: throw IOException("cần mở app để dùng trình duyệt nhúng")
        val latch = CountDownLatch(1)
        val urls = mutableListOf<Cand>()
        var post: PostInfo? = null
        // Đã có đủ dữ liệu: link video, hoặc bài đăng ảnh, hoặc ảnh bìa khi chỉ cần ảnh bìa
        val domLive = LinkedHashMap<Int, String>()
        var firstVidAt = 0L
        val wanted = liveKeys?.count { it != null } ?: 0
        val jsLive = liveKeys?.let { k ->
            JS_LIVE.replace("__KEYS__", org.json.JSONArray(k.map { it ?: "" }).toString())
        }
        var apiAt = 0L
        fun hasLive() = post?.images?.any { it.liveUrls.isNotEmpty() } == true
        fun got(): Boolean {
            if (needLive) {
                val now = System.currentTimeMillis()
                return hasLive() ||
                    (wanted > 0 && domLive.size >= wanted) ||        // đủ video cho mọi ảnh
                    (firstVidAt > 0 && now - firstVidAt > 5000) ||   // đã thấy video đúng ảnh, chờ gom thêm 5 giây
                    (apiAt > 0 && now - apiAt > 8000)                // dữ liệu bài đã về mà vẫn không có ảnh động
            }
            return urls.isNotEmpty() || post?.isImagePost == true || (t.cover && post?.coverUrls?.isNotEmpty() == true)
        }
        val videoIds = linkedSetOf<String>()
        var title: String? = null
        var rdDone = false
        var webRef: WebView? = null
        var dialogRef: Dialog? = null
        val endAt = System.currentTimeMillis() + timeoutSec * 1000
        lastDiag = ""
        lastGated = false
        lastLoading = false

        val hookOk = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        // Có hook thì chỉ lắng nghe yêu cầu của chính trang; không tự gọi API (dễ bị treo).
        val jsPoll = JS_POLL.replace("__FETCH__", cfg.detailApiPath.replace("{id}", id))
            .replace("__DOFETCH__", if (hookOk) "false" else "true")

        act.runOnUiThread {
            val web = WebUi.newWebView(act, ua)
            if (hookOk) {
                try { WebViewCompat.addDocumentStartJavaScript(web, JS_HOOK, setOf("*")) } catch (_: Exception) {}
            }
            web.loadUrl(pageUrl)
            webRef = web

            if (visible) {
                val p = WebUi.panel(
                    act, web,
                    "Douyin có thể yêu cầu xác minh (kéo thanh trượt / chọn hình). Hãy hoàn thành nếu thấy — " +
                        "app sẽ tự lấy video và đóng cửa sổ này.",
                    listOf(
                        WebAction("Tải lại trang") { web.reload() },
                        WebAction("Hủy", danger = true) { d -> d.dismiss() }
                    )
                )
                p.dialog.setOnDismissListener {
                    if (!got()) onUserClose?.invoke()
                    latch.countDown()
                }
                p.dialog.show()
                dialogRef = p.dialog
            } else {
                WebUi.attachHidden(act, web, 1280, 720)
            }

            val handler = Handler(Looper.getMainLooper())
            val poll = object : Runnable {
                override fun run() {
                    if (t.cancelled || latch.count == 0L) { latch.countDown(); return }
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
                                val aj = JSONObject(api)
                                val d = aj.optJSONObject("aweme_detail")
                                    ?: aj.optJSONArray("aweme_details")?.let { arr ->
                                        (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                                            .firstOrNull { it.optString("aweme_id") == id }
                                    }
                                if (d != null && d.optString("aweme_id") == id) {
                                    absorbDetail(d, urls, videoIds)?.let { title = it }
                                    post = parsePost(d)
                                    if (apiAt == 0L) apiAt = System.currentTimeMillis()
                                }
                            }
                        } catch (_: Exception) {}
                        if (jsLive != null) {
                            web.evaluateJavascript(jsLive) { raw3 ->
                                try {
                                    val a = org.json.JSONArray(jsString(raw3).ifEmpty { "[]" })
                                    for (i in 0 until a.length()) {
                                        val o3 = a.optJSONObject(i) ?: continue
                                        val idx = o3.optInt("i", -1)
                                        val v = normUrl(o3.optString("s"))
                                        // mỗi ảnh một video: băng chuyền hay nhân bản slide nên bỏ bản trùng
                                        if (idx >= 0 && v.startsWith("http") && !domLive.containsKey(idx)) {
                                            domLive[idx] = v
                                            if (firstVidAt == 0L) firstVidAt = System.currentTimeMillis()
                                        }
                                    }
                                } catch (_: Exception) {}
                            }
                        }

                        if (got()) {
                            latch.countDown()
                        } else if (hasRd && !rdDone) {
                            rdDone = true
                            web.evaluateJavascript(JS_RD) { raw2 ->
                                try {
                                    val d = findAwemeById(JSONObject(jsString(raw2)), id)
                                    if (d != null) {
                                        absorbDetail(d, urls, videoIds)?.let { title = it }
                                        post = parsePost(d)
                                        if (apiAt == 0L) apiAt = System.currentTimeMillis()
                                    }
                                } catch (_: Exception) {}
                                if (got()) latch.countDown() else handler.postDelayed(this, 1000)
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
        act.runOnUiThread {
            CookieManager.getInstance().flush()
            try { CookieJar.export(act) } catch (_: Exception) {}
            try { dialogRef?.setOnDismissListener(null); dialogRef?.dismiss() } catch (_: Exception) {}
            WebUi.dispose(webRef)
        }
        t.check()

        val all = synchronized(urls) { urls.distinctBy { it.url } }
        if (needLive) return WebResult(all, videoIds, title, post, LinkedHashMap(domLive))
        if (all.isEmpty() && !got()) return null
        all.forEach { c -> Regex("video_id=([0-9A-Za-z]{10,})").find(c.url)?.let { videoIds.add(it.groupValues[1]) } }
        return WebResult(all, videoIds, title, post)
    }

    // ---------------------------------------------------------------- Chọn bản và tải

    private fun buildCandidates(w: WebResult): List<Cand> {
        val list = mutableListOf<Cand>()
        list.addAll(w.cands)
        // Link dự phòng theo từng mức, dùng khi dữ liệu trang không có đủ bản
        for (vid in w.videoIds.take(2)) {
            for (r in listOf(1080, 720, 480)) {
                val u = cfg.playFallbackUrl.replace("{vid}", vid).replace("{res}", r.toString())
                list.add(Cand(u, cfg.mobileUa, r))
            }
        }
        return list.distinctBy { it.url }.take(14)
    }

    /**
     * Hỏi dung lượng từng bản rồi chọn theo mức chất lượng người dùng đặt.
     * Ưu tiên độ phân giải Douyin ghi kèm; nếu không có thì xếp theo dung lượng.
     */
    private fun pickForQuality(t: Task, cands: List<Cand>, cookie: String?): Pair<Cand, Long>? {
        val q = t.quality
        val ok = mutableListOf<Pair<Cand, Long>>()
        cands.forEachIndexed { i, c ->
            status(t, "Douyin: kiểm tra bản ${i + 1}/${cands.size}...")
            val size = Http.probe(c.url, REFERER, c.ua, cookie, t)?.size ?: -1L
            if (size > cfg.minFileSize) ok.add(Pair(c, size))
        }
        if (ok.isEmpty()) return null
        if (t.audio || q == Quality.BEST) return ok.maxByOrNull { it.second }
        if (q == Quality.SMALL) return ok.minByOrNull { it.second }

        val known = ok.filter { it.first.res > 0 }
        if (known.isNotEmpty()) {
            // bản nét nhất nhưng không vượt mức đã chọn; nếu mọi bản đều vượt thì lấy bản thấp nhất
            return known.filter { it.first.res <= q.maxRes }.maxByOrNull { it.first.res }
                ?: known.minByOrNull { it.first.res }
        }
        val sorted = ok.sortedByDescending { it.second }
        val idx = when (q) {
            Quality.P1080 -> 0
            Quality.P720 -> sorted.size / 2
            else -> sorted.size - 1
        }
        return sorted[idx.coerceIn(0, sorted.size - 1)]
    }

    private suspend fun downloadBest(t: Task, web: WebResult, id: String, dir: File, cookie: String?) {
        val best = pickForQuality(t, buildCandidates(web), cookie)
            ?: throw IOException("không tải được bản nào trong ${web.cands.size} link")
        web.title?.takeIf { it.isNotBlank() }?.let { t.title = it }
        val name = Engine.safeName(web.title ?: "").take(50).trim().ifEmpty { "douyin" } + " [$id]"
        if (t.audio) {
            // Tách tiếng ra MP3 bằng yt-dlp + ffmpeg, đọc thẳng từ link video đã chọn
            Engine.runYtdlp(t, dir, best.first.url, REFERER, best.first.ua, cookie, name)
            return
        }
        val res = best.first.res
        val resText = if (res > 0) "${res}p · " else ""
        status(t, "Đang tải ($resText${best.second / 1024 / 1024} MB)...")
        Http.download(best.first.url, File(dir, "$name.mp4"), REFERER, best.first.ua, cookie, t) { p ->
            t.progress = p
            t.message = "Đang tải $resText$p%"
            Engine.changed(false)
        }
    }
}
