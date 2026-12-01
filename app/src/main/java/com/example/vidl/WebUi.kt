package com.example.vidl

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView

/** Nút ở chân cửa sổ trình duyệt. */
class WebAction(val label: String, val primary: Boolean = false, val danger: Boolean = false, val onClick: (Dialog) -> Unit)

class WebPanel(val dialog: Dialog, val info: TextView)

object WebUi {

    /** Chặn trang tự mở app khác (intent://, snssdk://...), chỉ cho http/https. */
    open class SafeClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val s = request.url.scheme ?: return true
            return !(s == "http" || s == "https")
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun newWebView(act: Activity, ua: String, autoplay: Boolean = false): WebView = WebView(act).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = !autoplay
        settings.userAgentString = ua
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        webViewClient = SafeClient()
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
    }

    /** Cửa sổ toàn màn hình: dòng hướng dẫn ở trên, trình duyệt ở giữa, các nút ở dưới. */
    fun panel(act: Activity, web: WebView, infoText: String, actions: List<WebAction>): WebPanel {
        val ui = Ui(act)
        val dialog = Dialog(act, android.R.style.Theme_DeviceDefault_NoActionBar)
        val layout = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ui.bg)
        }
        val info = ui.body(infoText, 13f).apply {
            setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
        }
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(12))
            setBackgroundColor(ui.bg)
        }
        actions.forEachIndexed { i, a ->
            val b = when {
                a.primary -> ui.accentButton(a.label, 44) { a.onClick(dialog) }
                else -> ui.subtleButton(a.label, 44, color = if (a.danger) ui.danger else ui.ink) { a.onClick(dialog) }
            }
            row.addView(b, ui.weightLp(if (i < actions.size - 1) 8 else 0))
        }
        layout.addView(info)
        layout.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        layout.addView(row, ui.lp())
        dialog.setContentView(layout)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        return WebPanel(dialog, info)
    }

    /** Gắn trình duyệt vào màn hình nhưng đặt ngoài vùng nhìn thấy (chạy ngầm). */
    fun attachHidden(act: Activity, web: WebView, w: Int = 1080, h: Int = 1920) {
        act.addContentView(web, ViewGroup.LayoutParams(w, h))
        web.translationX = -10000f
    }

    fun dispose(web: WebView?) {
        if (web == null) return
        try {
            (web.parent as? ViewGroup)?.removeView(web)
            web.stopLoading()
            web.destroy()
        } catch (_: Exception) {}
    }
}
