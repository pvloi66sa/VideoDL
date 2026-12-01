package com.example.vidl

import android.content.Context
import android.content.SharedPreferences

/** Cài đặt được nhớ giữa các lần mở app. */
object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    }

    var quality: Quality
        get() = Quality.values().getOrNull(sp.getInt("quality", 0)) ?: Quality.BEST
        set(v) = sp.edit().putInt("quality", v.ordinal).apply()

    var audioOnly: Boolean
        get() = sp.getBoolean("audioOnly", false)
        set(v) = sp.edit().putBoolean("audioOnly", v).apply()

    /** Tự phát hiện link trong bộ nhớ tạm khi quay lại app. */
    var clipboardWatch: Boolean
        get() = sp.getBoolean("clipboardWatch", true)
        set(v) = sp.edit().putBoolean("clipboardWatch", v).apply()

    /** Dò video bằng trình duyệt nhúng khi các cách khác thất bại. */
    var sniffer: Boolean
        get() = sp.getBoolean("sniffer", true)
        set(v) = sp.edit().putBoolean("sniffer", v).apply()

    var lastClip: String
        get() = sp.getString("lastClip", "") ?: ""
        set(v) = sp.edit().putString("lastClip", v).apply()

    var lastYtdlpUpdate: Long
        get() = sp.getLong("lastYtdlpUpdate", 0L)
        set(v) = sp.edit().putLong("lastYtdlpUpdate", v).apply()

    var ytdlpVersion: String
        get() = sp.getString("ytdlpVersion", "") ?: ""
        set(v) = sp.edit().putString("ytdlpVersion", v).apply()
}
