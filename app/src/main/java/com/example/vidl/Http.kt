package com.example.vidl

import android.webkit.CookieManager
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object Http {

    fun fetchText(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.setRequestProperty("User-Agent", "VideoDL")
        conn.setRequestProperty("Cache-Control", "no-cache")
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Mở URL, tự theo dõi chuyển hướng (kể cả https -> http).
     * cookie = null thì gửi kèm cookie của trình duyệt nhúng (phiên đăng nhập) cho đúng tên miền.
     */
    fun open(
        url: String, referer: String? = null, ua: String = ConfigRepo.cfg.mobileUa,
        cookie: String? = null, task: Task? = null
    ): HttpURLConnection {
        var current = url
        repeat(8) {
            task?.check()
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 25000
            conn.setRequestProperty("User-Agent", ua)
            conn.setRequestProperty("Accept-Language", "vi-VN,vi;q=0.9,zh-CN;q=0.8,en;q=0.7")
            if (referer != null) conn.setRequestProperty("Referer", referer)
            val ck = cookie ?: CookieJar.header(current)
            if (!ck.isNullOrEmpty()) conn.setRequestProperty("Cookie", ck)
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: throw IOException("Chuyển hướng thiếu Location")
                current = URL(URL(current), loc).toString()
                conn.disconnect()
            } else {
                if (code !in 200..299) {
                    conn.disconnect()
                    throw IOException("HTTP $code")
                }
                return conn
            }
        }
        throw IOException("Quá nhiều lần chuyển hướng")
    }

    /** URL cuối cùng sau khi theo hết chuyển hướng (dùng cho link rút gọn). */
    fun finalUrl(url: String, task: Task? = null, ua: String = ConfigRepo.cfg.mobileUa): String {
        val c = open(url, ua = ua, task = task)
        val u = c.url.toString()
        c.disconnect()
        return u
    }

    class Probe(val size: Long, val type: String)

    /** Hỏi dung lượng và loại nội dung mà không tải hết file. Lỗi thì trả null. */
    fun probe(url: String, referer: String?, ua: String, cookie: String?, task: Task?): Probe? = try {
        val conn = open(url, referer, ua, cookie, task)
        val p = Probe(conn.contentLengthLong, (conn.contentType ?: "").lowercase())
        conn.disconnect()
        p
    } catch (e: CancelledException) {
        throw e
    } catch (e: Exception) {
        task?.check()
        null
    }

    fun download(
        url: String, target: File, referer: String?, ua: String, cookie: String?, task: Task,
        onProgress: (Int) -> Unit
    ) {
        val conn = open(url, referer, ua, cookie, task)
        val total = conn.contentLengthLong
        try {
            conn.inputStream.use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastPct = -1
                    while (true) {
                        task.check()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                        }
                    }
                    if (total > 0 && done < total) throw IOException("Mất kết nối giữa chừng ($done/$total byte)")
                }
            }
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * Phiên đăng nhập của các trang, lấy từ trình duyệt nhúng.
 * Xuất ra file cookies.txt (định dạng Netscape) để yt-dlp dùng.
 */
object CookieJar {
    private fun cm(): CookieManager? = try { CookieManager.getInstance() } catch (e: Exception) { null }

    fun file(ctx: android.content.Context) = File(ctx.filesDir, "cookies.txt")

    fun header(url: String): String? = try { cm()?.getCookie(url) } catch (e: Exception) { null }

    private fun pairs(raw: String?): List<Pair<String, String>> =
        (raw ?: "").split(";").mapNotNull { part ->
            val kv = part.trim()
            val i = kv.indexOf('=')
            if (i > 0) Pair(kv.substring(0, i), kv.substring(i + 1)) else null
        }

    private fun baseDomain(url: String): String = Sites.host(url).removePrefix("www.").removePrefix("m.")

    /** Ghi lại toàn bộ cookie của các trang đã biết. Trả về số cookie đã ghi. */
    fun export(ctx: android.content.Context): Int {
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        val seen = HashSet<String>()
        var n = 0
        for (site in Sites.all) for (u in site.cookieUrls) {
            val domain = "." + baseDomain(u)
            for ((k, v) in pairs(header(u))) {
                if (!seen.add("$domain|$k")) continue
                sb.append(domain).append("\tTRUE\t/\tFALSE\t2147483647\t")
                    .append(k).append('\t').append(v).append('\n')
                n++
            }
        }
        val f = file(ctx)
        if (n > 0) f.writeText(sb.toString()) else f.delete()
        return n
    }

    fun isLoggedIn(site: Site): Boolean {
        val name = site.sessionCookie ?: return false
        return site.cookieUrls.any { u -> pairs(header(u)).any { it.first == name && it.second.isNotBlank() } }
    }

    /** Xóa phiên của một trang (đặt mọi cookie của nó hết hạn). */
    fun logout(ctx: android.content.Context, site: Site) {
        val m = cm() ?: return
        for (u in site.cookieUrls) {
            val domain = baseDomain(u)
            for ((k, _) in pairs(header(u))) {
                m.setCookie(u, "$k=; Max-Age=0; Path=/")
                m.setCookie(u, "$k=; Max-Age=0; Path=/; Domain=.$domain")
            }
        }
        m.flush()
        export(ctx)
    }
}
