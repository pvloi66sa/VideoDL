package com.example.vidl

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView

/** Bộ màu và các khối giao diện kiểu Fluent (Windows 11), tự đổi theo chế độ sáng/tối. */
class Ui(private val ctx: Context) {
    val dark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES

    private fun c(light: String, dark: String): Int = Color.parseColor(if (this.dark) dark else light)

    val bg = c("#F3F3F3", "#202020")        // nền cửa sổ
    val card = c("#FFFFFF", "#2B2B2B")      // nền thẻ
    val control = c("#FBFBFB", "#323232")   // nền ô nhập / nút phụ
    val stroke = c("#E0E0E0", "#3D3D3D")    // viền mảnh
    val ink = c("#1B1B1B", "#FFFFFF")      // màu chữ chính
    val sub = c("#5D5D5D", "#C5C5C5")
    val accent = c("#0067C0", "#60CDFF")    // màu nhấn Windows 11
    val onAccent = c("#FFFFFF", "#003A5C")  // chữ nằm trên màu nhấn
    val accentSoft = c("#E5F0FA", "#1F3446")
    val danger = c("#C42B1C", "#FF99A4")
    val success = c("#0F7B0F", "#6CCB5F")
    val warn = c("#9D5D00", "#FCE100")
    private val rippleColor = if (dark) 0x22FFFFFF else 0x14000000

    val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    fun rounded(fill: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    fun ripple(content: Drawable, radiusDp: Int): Drawable =
        RippleDrawable(ColorStateList.valueOf(rippleColor), content, rounded(Color.WHITE, radiusDp))

    fun styleButton(b: Button, bgd: Drawable, textColor: Int, radiusDp: Int, heightDp: Int, textSp: Float = 14f) {
        b.isAllCaps = false
        b.setTextColor(textColor)
        b.textSize = textSp
        b.typeface = Typeface.DEFAULT
        b.stateListAnimator = null
        b.background = ripple(bgd, radiusDp)
        b.minHeight = dp(heightDp)
        b.minimumHeight = dp(heightDp)
        b.minWidth = 0
        b.minimumWidth = 0
        b.setPadding(dp(12), 0, dp(12), 0)
    }

    /** Nút phụ: nền rất nhạt + viền mảnh. */
    fun subtleButton(label: String, heightDp: Int = 36, textSp: Float = 14f, color: Int = ink, onClick: () -> Unit): Button =
        Button(ctx).apply {
            text = label
            setOnClickListener { onClick() }
            styleButton(this, rounded(control, 4, stroke), color, 4, heightDp, textSp)
        }

    /** Nút chính: nền màu nhấn. */
    fun accentButton(label: String, heightDp: Int = 40, textSp: Float = 14f, onClick: () -> Unit): Button =
        Button(ctx).apply {
            text = label
            setOnClickListener { onClick() }
            styleButton(this, rounded(accent, 4), onAccent, 4, heightDp, textSp)
        }

    fun smallButton(label: String, color: Int = ink, onClick: () -> Unit): Button =
        Button(ctx).apply {
            text = label
            setOnClickListener { onClick() }
            styleButton(this, rounded(control, 4, stroke), color, 4, 32, 13f)
            setPadding(dp(10), 0, dp(10), 0)
        }

    /** Nút chỉ có chữ, không nền (kiểu hyperlink). */
    fun textButton(label: String, color: Int = accent, onClick: () -> Unit): Button =
        Button(ctx).apply {
            text = label
            setOnClickListener { onClick() }
            styleButton(this, rounded(Color.TRANSPARENT, 4), color, 4, 32, 13f)
            setPadding(dp(8), 0, dp(8), 0)
        }

    fun label(s: String): TextView = TextView(ctx).apply {
        text = s
        setTextColor(sub)
        textSize = 12f
    }

    fun title(s: String, sp: Float = 15f): TextView = TextView(ctx).apply {
        text = s
        setTextColor(ink)
        textSize = sp
        typeface = medium
    }

    fun body(s: String, sp: Float = 13f, color: Int = ink): TextView = TextView(ctx).apply {
        text = s
        setTextColor(color)
        textSize = sp
    }

    /** Nhãn nhỏ có nền (tên trang, trạng thái). */
    fun badge(s: String, fg: Int = accent, bgc: Int = accentSoft): TextView = TextView(ctx).apply {
        text = s
        setTextColor(fg)
        textSize = 11f
        typeface = medium
        background = rounded(bgc, 10)
        setPadding(dp(8), dp(2), dp(8), dp(2))
    }

    /** Thẻ nền: bo 8dp, viền mảnh. */
    fun card(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(card, 8, stroke)
        setPadding(dp(16), dp(14), dp(16), dp(14))
    }

    fun row(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun progress(): ProgressBar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressTintList = ColorStateList.valueOf(accent)
        progressBackgroundTintList = ColorStateList.valueOf(stroke)
        indeterminateTintList = ColorStateList.valueOf(accent)
    }

    /** Dòng bật/tắt có tiêu đề và mô tả. */
    fun switchRow(t: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val r = row()
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(body(t, 14f))
        col.addView(body(desc, 12f, sub), lp(2))
        r.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sw = Switch(ctx).apply {
            isChecked = checked
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(accent, sub)
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(accentSoft, stroke)
            )
            setOnCheckedChangeListener { _, v -> onChange(v) }
        }
        r.addView(sw, wrapLp().apply { marginStart = dp(12) })
        return r
    }

    /** Nút chọn kiểu phân đoạn (segmented control): một hàng nút, nút đang chọn nổi lên. */
    inner class Segmented(labels: List<String>, private val onSelect: (Int) -> Unit) {
        val view = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(control, 6, stroke)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        var selected = -1
            private set
        private val buttons: List<Button> = labels.mapIndexed { i, l ->
            Button(ctx).also { b ->
                b.text = l
                styleButton(b, rounded(Color.TRANSPARENT, 4), ink, 4, 34, 13f)
                b.setOnClickListener { if (i != selected) { select(i); onSelect(i) } }
                view.addView(b, weightLp())
            }
        }

        fun select(i: Int) {
            selected = i
            buttons.forEachIndexed { k, b ->
                val on = k == i
                b.background = ripple(rounded(if (on) card else Color.TRANSPARENT, 4, if (on) stroke else null), 4)
                b.setTextColor(if (on) ink else sub)
                b.typeface = if (on) medium else Typeface.DEFAULT
            }
        }
    }

    fun lp(top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(top) }

    fun weightLp(endMarginDp: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(endMarginDp) }

    fun wrapLp(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}
