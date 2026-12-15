package com.v2ray.ang.update

import android.app.AlertDialog
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import android.content.res.ColorStateList
import kotlin.math.ceil

/** A presentation-only card shared by phone and TV. */
internal class UpdateCard(private val activity: ComponentActivity) {
    private val metrics = activity.resources.displayMetrics
    private val config = activity.resources.configuration
    private val tv = config.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
    private val wide = config.screenWidthDp > config.screenHeightDp
    private val compact = config.screenHeightDp < 570
    private val ink = Color.rgb(23, 23, 23)
    private val muted = Color.rgb(96, 96, 96)
    private val root = LinearLayout(activity)
    private val content = LinearLayout(activity)
    private val cardWidth = minOf(config.screenWidthDp - 32, if (wide) 550 else 420).coerceAtLeast(220)
    private val cardHeight = minOf(config.screenHeightDp - 32, if (wide) 470 else 540).coerceAtLeast(240)
    private lateinit var percent: TextView
    private lateinit var speed: TextView
    private lateinit var eta: TextView
    private lateinit var bar: ProgressBar
    private var start = 0L

    init {
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(24), dp(if (compact) 16 else 24), dp(24), dp(if (compact) 12 else 18))
        root.background = rounded(Color.WHITE, 18)
        val header = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(label("Skryon", 23f, ink, true))
        header.addView(label("VPN", 17f, muted).apply { setPadding(dp(10), 0, 0, 0) })
        root.addView(header)
        content.orientation = LinearLayout.VERTICAL
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    fun show(locked: Boolean): AlertDialog {
        val dialog = AlertDialog.Builder(activity).setCancelable(!locked).create()
        dialog.setView(root, 0, 0, 0, 0)
        dialog.show()
        dialog.setCanceledOnTouchOutside(!locked)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(dp(cardWidth), dp(cardHeight))
        return dialog
    }

    fun offer(version: String?, locked: Boolean, onUpdate: () -> Unit, onLater: () -> Unit) {
        content.removeAllViews()
        space(if (compact) 8 else 22)
        val arrow = label("↑", if (compact) 28f else 36f, ink).apply { gravity = Gravity.END }
        if (config.screenHeightDp >= 420) content.addView(arrow)
        val versionText = label(version ?: "—", if (compact) 72f else 102f, ink, true).apply {
            setSingleLine()
            letterSpacing = -0.055f
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                setAutoSizeTextTypeUniformWithConfiguration(36, if (compact) 72 else 102, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            }
        }
        content.addView(versionText, LinearLayout.LayoutParams(-1, dp(if (compact) 68 else 120)))
        space(if (compact) 4 else 14)
        content.addView(label(if (locked) "Важное обновление." else "Skryon стал лучше.", if (compact) 23f else 27f, ink, true))
        space(8)
        content.addView(label(if (locked) "Обновите приложение для продолжения работы." else "Больше стабильности.\nМеньше лишнего.", if (compact) 16f else 19f, muted))
        content.addView(View(activity), LinearLayout.LayoutParams(1, 0, 1f))
        val primary = action("Обновить   →", true, onUpdate)
        val secondary = action(if (locked) "Выйти" else "Не сейчас", false, onLater)
        primary.id = View.generateViewId()
        secondary.id = View.generateViewId()
        primary.nextFocusDownId = secondary.id
        secondary.nextFocusUpId = primary.id
        primary.nextFocusUpId = primary.id
        secondary.nextFocusDownId = secondary.id
        content.addView(primary, LinearLayout.LayoutParams(-1, dp(if (compact) 44 else 48)))
        space(5)
        content.addView(secondary, LinearLayout.LayoutParams(-1, dp(if (compact) 36 else 42)))
        if (tv) primary.post { primary.requestFocus() }
    }

    fun downloading() {
        content.removeAllViews()
        content.gravity = Gravity.CENTER
        percent = label("0%", if (compact) 66f else 84f, ink, true).apply { gravity = Gravity.CENTER }
        content.addView(percent, LinearLayout.LayoutParams(-1, -2))
        space(18)
        bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = ColorStateList.valueOf(ink)
            progressBackgroundTintList = ColorStateList.valueOf(Color.rgb(228, 228, 228))
        }
        content.addView(bar, LinearLayout.LayoutParams(-1, dp(6)))
        space(16)
        speed = label("— МБ/с", 18f, muted).apply { gravity = Gravity.CENTER }
        eta = label("Осталось —", 16f, muted).apply { gravity = Gravity.CENTER }
        content.addView(speed, LinearLayout.LayoutParams(-1, -2))
        space(5)
        content.addView(eta, LinearLayout.LayoutParams(-1, -2))
        start = SystemClock.elapsedRealtime()
        content.alpha = 0f
        content.animate().alpha(1f).setDuration(300).start()
    }

    fun progress(bytes: Long, total: Long) {
        if (!::bar.isInitialized || total <= 0) return
        val value = (bytes * 100 / total).toInt().coerceIn(0, 100)
        percent.text = "${value}%"
        bar.progress = value
        val elapsed = (SystemClock.elapsedRealtime() - start) / 1000.0
        if (value == 100) {
            speed.text = ""
            eta.text = "Проверка…"
        } else if (elapsed >= 0.3 && bytes > 0) {
            val rate = bytes / elapsed
            speed.text = String.format(java.util.Locale.getDefault(), "%.1f МБ/с", rate / 1048576)
            val seconds = ceil((total - bytes) / rate).toLong().coerceAtLeast(1)
            eta.text = if (seconds >= 60) "Осталось "+ceil(seconds / 60.0).toLong()+" мин." else "Осталось "+seconds+" сек."
        }
    }

    private fun dp(value: Int) = (value * metrics.density + 0.5f).toInt()
    private fun rounded(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(2), stroke)
    }
    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(activity).apply {
        text = value
        textSize = size
        setTextColor(color)
        typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        includeFontPadding = false
    }
    private fun space(value: Int) {
        content.addView(View(activity), LinearLayout.LayoutParams(1, dp(value)))
    }
    private fun action(value: String, primary: Boolean, click: () -> Unit) = label(value, 18f, if (primary) Color.WHITE else muted).apply {
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), rounded(if (primary) Color.DKGRAY else Color.LTGRAY, 24))
            addState(intArrayOf(android.R.attr.state_focused), rounded(if (primary) Color.rgb(48, 48, 48) else Color.rgb(235, 235, 235), 24, if (primary) Color.rgb(140, 140, 140) else ink))
            addState(intArrayOf(), rounded(if (primary) ink else Color.TRANSPARENT, 24))
        }
        setOnClickListener { click() }
    }
}
