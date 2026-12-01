package com.example.vidl

import java.net.URI

/**
 * Mô tả một trang video.
 *
 * @param hosts tên miền (khớp cả tên miền con)
 * @param loginUrl trang đăng nhập; null nếu trang không cần đăng nhập để tải
 * @param sessionCookie tên cookie cho biết đã đăng nhập
 * @param cookieUrls các địa chỉ cần xuất cookie cho yt-dlp
 * @param desktopUa dùng User-Agent máy tính khi mở trang (mặc định dùng di động)
 * @param sniff cho phép dò video bằng trình duyệt khi yt-dlp thất bại
 */
class Site(
    val id: String,
    val name: String,
    private val hosts: List<String>,
    val loginUrl: String? = null,
    val sessionCookie: String? = null,
    val cookieUrls: List<String> = emptyList(),
    val desktopUa: Boolean = false,
    val sniff: Boolean = true,
    val note: String? = null
) {
    fun matches(host: String): Boolean = hosts.any { host == it || host.endsWith(".$it") }
}

object Sites {
    val all: List<Site> = listOf(
        Site(
            "tiktok", "TikTok", listOf("tiktok.com"),
            loginUrl = "https://www.tiktok.com/login", sessionCookie = "sessionid",
            cookieUrls = listOf("https://www.tiktok.com")
        ),
        Site(
            "douyin", "Douyin", listOf("douyin.com", "iesdouyin.com"),
            loginUrl = "https://www.douyin.com", sessionCookie = "sessionid",
            cookieUrls = listOf("https://www.douyin.com"), desktopUa = true, sniff = false
        ),
        Site(
            "youtube", "YouTube", listOf("youtube.com", "youtu.be", "youtube-nocookie.com"),
            loginUrl = "https://m.youtube.com", sessionCookie = "LOGIN_INFO",
            cookieUrls = listOf("https://www.youtube.com", "https://m.youtube.com"), sniff = false,
            note = "Google có thể chặn đăng nhập trong trình duyệt nhúng. Thường không cần đăng nhập."
        ),
        Site(
            "instagram", "Instagram", listOf("instagram.com", "instagr.am"),
            loginUrl = "https://www.instagram.com/accounts/login/", sessionCookie = "sessionid",
            cookieUrls = listOf("https://www.instagram.com")
        ),
        Site(
            "facebook", "Facebook", listOf("facebook.com", "fb.watch", "fb.com"),
            loginUrl = "https://m.facebook.com/login/", sessionCookie = "c_user",
            cookieUrls = listOf("https://www.facebook.com", "https://m.facebook.com")
        ),
        Site(
            "x", "X (Twitter)", listOf("x.com", "twitter.com", "t.co"),
            loginUrl = "https://x.com/i/flow/login", sessionCookie = "auth_token",
            cookieUrls = listOf("https://x.com", "https://twitter.com")
        ),
        Site(
            "threads", "Threads", listOf("threads.net", "threads.com"),
            loginUrl = "https://www.threads.net/login", sessionCookie = "sessionid",
            cookieUrls = listOf("https://www.threads.net", "https://www.threads.com")
        ),
        Site(
            "bilibili", "Bilibili", listOf("bilibili.com", "b23.tv", "bilibili.tv"),
            loginUrl = "https://passport.bilibili.com/login", sessionCookie = "SESSDATA",
            cookieUrls = listOf("https://www.bilibili.com"), desktopUa = true
        ),
        Site(
            "xiaohongshu", "Xiaohongshu (RedNote)", listOf("xiaohongshu.com", "xhslink.com"),
            loginUrl = "https://www.xiaohongshu.com/explore", sessionCookie = "web_session",
            cookieUrls = listOf("https://www.xiaohongshu.com")
        ),
        Site(
            "kuaishou", "Kuaishou", listOf("kuaishou.com", "kuaishou.cn", "gifshow.com", "chenzhongtech.com"),
            loginUrl = "https://www.kuaishou.com", sessionCookie = "userId",
            cookieUrls = listOf("https://www.kuaishou.com", "https://v.kuaishou.com")
        ),
        Site(
            "weibo", "Weibo", listOf("weibo.com", "weibo.cn"),
            loginUrl = "https://passport.weibo.com/sso/signin", sessionCookie = "SUB",
            cookieUrls = listOf("https://weibo.com", "https://m.weibo.cn")
        ),
        Site(
            "pinterest", "Pinterest", listOf("pinterest.com", "pin.it"),
            loginUrl = "https://www.pinterest.com/login/", sessionCookie = "_pinterest_sess",
            cookieUrls = listOf("https://www.pinterest.com")
        ),
        Site(
            "reddit", "Reddit", listOf("reddit.com", "redd.it"),
            loginUrl = "https://www.reddit.com/login/", sessionCookie = "reddit_session",
            cookieUrls = listOf("https://www.reddit.com")
        ),
        Site(
            "vimeo", "Vimeo", listOf("vimeo.com"),
            loginUrl = "https://vimeo.com/log_in", sessionCookie = "vimeo",
            cookieUrls = listOf("https://vimeo.com")
        ),
        Site(
            "twitch", "Twitch", listOf("twitch.tv"),
            loginUrl = "https://www.twitch.tv/login", sessionCookie = "auth-token",
            cookieUrls = listOf("https://www.twitch.tv")
        ),
        Site(
            "linkedin", "LinkedIn", listOf("linkedin.com", "lnkd.in"),
            loginUrl = "https://www.linkedin.com/login", sessionCookie = "li_at",
            cookieUrls = listOf("https://www.linkedin.com")
        ),
        Site("dailymotion", "Dailymotion", listOf("dailymotion.com", "dai.ly")),
        Site("snapchat", "Snapchat", listOf("snapchat.com")),
        Site("soundcloud", "SoundCloud", listOf("soundcloud.com"), sniff = false),
        Site("lemon8", "Lemon8", listOf("lemon8-app.com")),
        Site("likee", "Likee", listOf("likee.video", "l.likee.video")),
        Site("zingmp3", "Zing MP3", listOf("zingmp3.vn"))
    )

    val generic = Site("generic", "Trang khác", emptyList())

    /** Các trang có thể đăng nhập để mở khóa tải. */
    val loginSites get() = all.filter { it.loginUrl != null }

    fun byId(id: String): Site? = all.firstOrNull { it.id == id }

    fun host(url: String): String = try {
        URI(url).host?.lowercase() ?: ""
    } catch (e: Exception) { "" }

    fun detect(url: String): Site {
        val h = host(url)
        if (h.isEmpty()) return generic
        return all.firstOrNull { it.matches(h) } ?: generic
    }

    private val urlRegex = Regex("https?://[^\\s\"'<>\\u3000-\\u303f\\u4e00-\\u9fff\\uff00-\\uffef]+")
    private const val TRAILING = ".,;:!?)]}>»”’】」』"

    /** Lấy mọi link trong đoạn văn bản chia sẻ (thường lẫn chữ, emoji, chữ Hán). */
    fun extractUrls(text: String): List<String> =
        urlRegex.findAll(text)
            .map { it.value.trimEnd { ch -> TRAILING.indexOf(ch) >= 0 } }
            .filter { host(it).contains('.') }
            .distinct()
            .toList()
}
