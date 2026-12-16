package com.example.vidl

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Mọi thông số hay thay đổi khi các trang chỉnh sửa đều nằm ở đây.
 * App tải app-config.json từ GitHub mỗi lần mở; sửa file đó rồi push là mọi máy
 * đã cài dùng được ngay, không phải cài lại APK. Thiếu mạng thì dùng bản đã lưu,
 * không có bản lưu thì dùng các giá trị mặc định bên dưới.
 */
class Config {
    var configVersion = 0
    var message = ""
    var desktopUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    var mobileUa = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 " +
        "(KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1"

    // Douyin
    var ttwidRegisterUrl = "https://ttwid.bytedance.com/ttwid/union/register/"
    var ttwidBody = "{\"region\":\"cn\",\"aid\":1768,\"needFid\":false,\"service\":\"www.ixigua.com\"," +
        "\"migrate_info\":{\"ticket\":\"\",\"source\":\"node\"},\"cbUrlProtocol\":\"https\",\"union\":true}"
    var ttwidMaxAgeDays = 150
    var sharePageUrl = "https://www.iesdouyin.com/share/video/{id}/"
    var shareReferer = "https://www.iesdouyin.com/"
    var notePageUrl = "https://www.iesdouyin.com/share/note/{id}/"
    var noteWebUrl = "https://www.douyin.com/note/{id}"
    var slidesPageUrl = "https://www.iesdouyin.com/share/slides/{id}/"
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

    // yt-dlp
    var ytdlpUpdateHours = 12
    var ytdlpArgs: List<String> = emptyList()
    var siteArgs: Map<String, List<String>> = emptyMap()

    // Dò video bằng trình duyệt (dùng cho mọi trang)
    var sniffInclude = "\\.(mp4|m3u8|mpd|webm|mov|m4v)(\\?|#|$)|mime_type=video|video/mp4|/playlist\\.m3u8"
    var sniffExclude = "\\.(m4s|ts|jpe?g|png|gif|webp|svg|css|js|woff2?|ico)(\\?|#|$)|^blob:|^data:"
    var sniffFirst: List<String> = listOf("kuaishou", "threads")
    var sniffHiddenSec = 25
    var sniffVisibleSec = 150
}

object ConfigRepo {
    @Volatile var cfg = Config()
        private set
    @Volatile var source = "mặc định"
        private set

    private val urls = listOf(
        "https://raw.githubusercontent.com/pvloi66sa/VideoDL/main/app-config.json",
        "https://cdn.jsdelivr.net/gh/pvloi66sa/VideoDL@main/app-config.json"
    )

    /** Đọc JSON vào Config. Trường nào thiếu hoặc sai thì giữ nguyên mặc định. */
    fun parse(text: String): Config {
        val o = JSONObject(text)
        val c = Config()
        fun str(key: String, cur: String): String = o.optString(key, "").ifEmpty { cur }
        fun rx(key: String, cur: String): String {
            val v = o.optString(key, "")
            if (v.isEmpty()) return cur
            return try { Regex(v); v } catch (e: Exception) { cur }   // mẫu sai thì bỏ qua
        }
        fun list(key: String, cur: List<String>): List<String> {
            val a = o.optJSONArray(key) ?: return cur
            return (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() }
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
        c.notePageUrl = str("notePageUrl", c.notePageUrl)
        c.noteWebUrl = str("noteWebUrl", c.noteWebUrl)
        c.slidesPageUrl = str("slidesPageUrl", c.slidesPageUrl)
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

        c.ytdlpUpdateHours = o.optInt("ytdlpUpdateHours", c.ytdlpUpdateHours).coerceIn(0, 24 * 30)
        c.ytdlpArgs = list("ytdlpArgs", c.ytdlpArgs)
        o.optJSONObject("siteArgs")?.let { m ->
            val out = mutableMapOf<String, List<String>>()
            for (k in m.keys()) {
                val a = m.optJSONArray(k) ?: continue
                out[k] = (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() }
            }
            c.siteArgs = out
        }
        c.sniffInclude = rx("sniffInclude", c.sniffInclude)
        c.sniffExclude = rx("sniffExclude", c.sniffExclude)
        c.sniffFirst = list("sniffFirst", c.sniffFirst)
        c.sniffHiddenSec = o.optInt("sniffHiddenSec", c.sniffHiddenSec).coerceIn(5, 120)
        c.sniffVisibleSec = o.optInt("sniffVisibleSec", c.sniffVisibleSec).coerceIn(20, 600)
        return c
    }

    /** Tải cấu hình mới; hỏng thì dùng bản đã lưu lần trước. */
    fun load(ctx: Context) {
        val cache = File(ctx.filesDir, "app-config.json")
        for (u in urls) {
            try {
                val text = Http.fetchText(u)
                val c = parse(text)       // phải đọc được rồi mới lưu
                cfg = c
                source = "bản ${c.configVersion} trên mạng"
                cache.writeText(text)
                return
            } catch (_: Exception) {}
        }
        if (cache.exists()) {
            try {
                val c = parse(cache.readText())
                cfg = c
                source = "bản ${c.configVersion} đã lưu"
                return
            } catch (_: Exception) { cache.delete() }
        }
        source = "mặc định"
    }
}
