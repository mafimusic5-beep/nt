package com.v2ray.ang.security

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.v2ray.ang.util.Utils
import kotlin.math.roundToInt

object SkryonActivationDisclosure {

    private const val PREFERENCES = "skryon_activation_disclosure"
    // Bump the version when the disclosure changes materially.
    private const val ACCEPTED_VERSION = "accepted_version"
    private const val VERSION = 3
    private const val PRIVACY_URL = "https://skryon.ru/privacy.html"
    private val green = Color.rgb(0, 143, 91)
    private val openDialogs = mutableMapOf<Activity, Dialog>()

    fun showIfNeeded(
        activity: Activity,
        onAccepted: () -> Unit,
        onDeclined: () -> Unit = {},
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (openDialogs[activity]?.isShowing == true) return

        val preferences = activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        if (preferences.getInt(ACCEPTED_VERSION, 0) == VERSION) {
            onAccepted()
            return
        }

        val tv = com.v2ray.ang.ui.premium.vpn.isSkryonTelevision(activity)
        fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()
        fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }
        fun buttonBackground(color: Int) = RippleDrawable(
            ColorStateList.valueOf(Color.argb(35, 0, 90, 55)),
            rounded(color, 16),
            rounded(Color.WHITE, 16),
        )
        fun textView(
            value: String,
            size: Float = 18f,
            weight: Int = Typeface.NORMAL,
            color: Int = Color.rgb(20, 27, 35),
        ) = TextView(activity).apply {
            text = value
            textSize = if (tv && size == 18f && weight == Typeface.NORMAL) 15f else size
            setTextColor(color)
            typeface = Typeface.create("sans-serif", weight)
            setLineSpacing(dp(if (tv) 2 else 3).toFloat(), 1f)
            if (tv) includeFontPadding = false
        }
        fun row(topMargin: Int = 0) = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { this.topMargin = dp(topMargin) }
        fun separator() = View(activity).apply {
            setBackgroundColor(if (tv) Color.rgb(209, 211, 210) else Color.BLACK)
        }
        fun separatorParams() = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            1,
        )

        val dialog = Dialog(activity, android.R.style.Theme_Material_Light_Dialog_NoActionBar)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(false)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = if (tv) ColorDrawable(Color.rgb(239, 239, 239)) else rounded(Color.WHITE, 24)
            clipToOutline = !tv
            if (tv) setPadding(dp(44), dp(28), dp(40), dp(38))
        }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            if (!tv) setPadding(dp(24), dp(24), dp(24), dp(18))
        }
        val brand = textView("Skryon", size = if (tv) 26f else 18f, weight = Typeface.BOLD)
        if (tv) root.addView(brand, row()) else header.addView(brand, row())
        header.addView(
            textView("Соглашение и\nуведомления", size = if (tv) 32f else 28f, weight = Typeface.BOLD),
            row(20),
        )
        header.addView(
            textView(
                if (tv) "Перед активацией и первым подключением ознакомьтесь с полной информацией справа." else "Перед активацией и первым подключением ознакомьтесь с полной информацией ниже.",
                size = 16f,
                color = Color.rgb(77, 83, 92),
            ),
            row(if (tv) 14 else 10),
        )
        if (!tv) {
            root.addView(header, row())
            root.addView(separator(), separatorParams())
        }

        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            if (tv) setPadding(dp(28), dp(5), dp(4), dp(8)) else setPadding(dp(24), dp(20), dp(24), dp(22))
        }
        body.addView(
            textView("Активация и данные устройства", size = if (tv) 22f else 18f, weight = Typeface.BOLD),
            row(),
        )
        body.addView(
            textView(
                "Перед проверкой кода доступа Skryon передаёт на сервер данные, необходимые для активации."
            ),
            row(if (tv) 10 else 18),
        )
        body.addView(
            textView(
                "Передаются код активации, случайный технический идентификатор установки, имя устройства " +
                    "и открытый криптографический ключ. Сервер также технически обрабатывает IP-адрес " +
                    "и служебные данные запроса: версию приложения, время, одноразовое значение и подпись."
            ),
            row(if (tv) 10 else 22),
        )
        body.addView(
            textView(
                "Код доступа после активации также используется для аутентификации запросов к сервису. " +
                    "Данные нужны для проверки подписки, регистрации или восстановления установки " +
                    "и защиты доступа от злоупотреблений."
            ),
            row(if (tv) 10 else 22),
        )

        val privacyLink = textView("Политика конфиденциальности", size = 17f).apply {
            setTextColor(if (tv) Color.rgb(23, 107, 67) else green)
            paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
            minHeight = dp(if (tv) 32 else 48)
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            if (tv) {
                background = android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), rounded(Color.rgb(231, 236, 232), 4).apply {
                        setStroke(dp(3), Color.rgb(23, 107, 67))
                    })
                    addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
                }
            }
            setOnClickListener { Utils.openUri(activity, PRIVACY_URL) }
        }
        if (tv) {
            privacyLink.setPadding(dp(4), 0, dp(4), 0)
            body.addView(privacyLink, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        } else body.addView(privacyLink, row(18))

        val scroll = ScrollView(activity).apply {
            isFillViewport = false
            if (tv) {
                isFocusable = true
                descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
                isVerticalScrollBarEnabled = true
                isScrollbarFadingEnabled = false
            }
            addView(body)
        }
        if (!tv) {
            root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            root.addView(separator(), separatorParams())
        }

        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            if (!tv) setPadding(dp(24), dp(16), dp(24), dp(18))
        }
        footer.addView(
            textView(
                "Нажимая «Продолжить», вы подтверждаете, что ознакомились с этой информацией и Политикой конфиденциальности.",
                size = 14f,
                color = Color.rgb(77, 83, 92),
            ).apply { gravity = if (tv) Gravity.START else Gravity.CENTER },
            row(),
        )

        val continueButton = Button(activity).apply {
            text = "Продолжить"
            textSize = 18f
            isAllCaps = false
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = buttonBackground(green)
            minHeight = dp(if (tv) 44 else 56)
            setPadding(dp(16), dp(if (tv) 6 else 12), dp(16), dp(if (tv) 6 else 12))
            stateListAnimator = null
            isEnabled = false
            alpha = 0.42f
        }
        if (!tv) footer.addView(continueButton, row(14))

        val cancelButton = Button(activity).apply {
            text = "Отмена"
            textSize = 18f
            isAllCaps = false
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(green)
            background = buttonBackground(Color.TRANSPARENT)
            minHeight = dp(if (tv) 44 else 52)
            setPadding(dp(16), dp(if (tv) 6 else 12), dp(16), dp(if (tv) 6 else 12))
            stateListAnimator = null
            setOnClickListener { dialog.cancel() }
        }
        if (tv) {
            fun tvButtonBackground(fill: Int, focusedStroke: Int) = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), rounded(fill, 10).apply {
                    setStroke(dp(3), focusedStroke)
                })
                addState(intArrayOf(), rounded(fill, 10))
            }
            continueButton.background = tvButtonBackground(Color.rgb(17, 19, 25), Color.rgb(23, 107, 67))
            cancelButton.background = tvButtonBackground(Color.rgb(224, 225, 224), Color.rgb(23, 107, 67))
            cancelButton.setTextColor(Color.rgb(20, 27, 35))
            continueButton.gravity = Gravity.CENTER_VERTICAL or Gravity.START
            cancelButton.gravity = Gravity.CENTER_VERTICAL or Gravity.START
            continueButton.setPadding(dp(24), 0, dp(20), 0)
            cancelButton.setPadding(dp(24), 0, dp(20), 0)
            continueButton.textSize = 19f
            cancelButton.textSize = 19f
            val arrow = object : android.graphics.drawable.Drawable() {
                private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    style = Paint.Style.STROKE
                    strokeWidth = dp(2).toFloat()
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
                override fun draw(canvas: android.graphics.Canvas) {
                    val x = bounds.exactCenterX()
                    val y = bounds.exactCenterY()
                    val path = android.graphics.Path().apply {
                        moveTo(x - dp(3), y - dp(6))
                        lineTo(x + dp(3), y)
                        lineTo(x - dp(3), y + dp(6))
                    }
                    canvas.drawPath(path, paint)
                }
                override fun setAlpha(alpha: Int) { paint.alpha = alpha }
                override fun setColorFilter(filter: android.graphics.ColorFilter?) { paint.colorFilter = filter }
                @Suppress("DEPRECATION")
                override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
            }
            arrow.setBounds(0, 0, dp(18), dp(18))
            continueButton.setCompoundDrawables(null, null, arrow, null)
            val columns = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; setBaselineAligned(false) }
            val left = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 0, dp(24), 0)
            }
            left.addView(header, row())
            left.addView(View(activity), LinearLayout.LayoutParams(1, 0, 1f))
            left.addView(continueButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)))
            left.addView(cancelButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(12); bottomMargin = dp(42) })
            columns.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 35f))
            columns.addView(separator(), LinearLayout.LayoutParams(dp(1).coerceAtLeast(1), ViewGroup.LayoutParams.MATCH_PARENT))
            body.addView(separator(), separatorParams().apply { topMargin = dp(12) })
            body.addView(footer, row(10))
            columns.addView(scroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 65f))
            root.addView(columns, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(24) })
        } else {
            footer.addView(cancelButton, row(6))
        }
        if (!tv) root.addView(footer, row())

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            if (tv) {
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                setDimAmount(0f)
            } else {
                addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setDimAmount(0.38f)
            }
            setGravity(Gravity.CENTER)
        }

        fun updateContinueAvailability() {
            val scrollChild = scroll.getChildAt(0) ?: return
            val atBottom = scroll.height > 0 && scrollChild.height > 0 && scroll.scrollY + scroll.height >= scrollChild.height - dp(2)
            if (continueButton.isEnabled != atBottom) {
                continueButton.isEnabled = atBottom
                continueButton.alpha = if (atBottom) 1f else 0.42f
            }
        }
        if (tv) {
            dialog.setOnKeyListener { _, code, event ->
                if (event.action != android.view.KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                val focused = dialog.currentFocus
                when (code) {
                    android.view.KeyEvent.KEYCODE_DPAD_DOWN -> when (focused) {
                        scroll -> {
                            if (scroll.canScrollVertically(1)) scroll.smoothScrollBy(0, (scroll.height * 0.65f).roundToInt())
                            else privacyLink.requestFocus()
                            true
                        }
                        privacyLink -> { scroll.requestFocus(); true }
                        continueButton -> { cancelButton.requestFocus(); true }
                        else -> false
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_UP -> when (focused) {
                        scroll -> {
                            if (scroll.canScrollVertically(-1)) scroll.smoothScrollBy(0, -(scroll.height * 0.65f).roundToInt())
                            true
                        }
                        cancelButton -> { if (continueButton.isEnabled) continueButton.requestFocus() else scroll.requestFocus(); true }
                        privacyLink -> { scroll.requestFocus(); true }
                        else -> false
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT -> if (focused == scroll || focused == privacyLink) {
                        updateContinueAvailability()
                        if (continueButton.isEnabled) continueButton.requestFocus() else cancelButton.requestFocus()
                        true
                    } else false
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> if (focused == continueButton || focused == cancelButton) {
                        scroll.requestFocus()
                        true
                    } else false
                    else -> false
                }
            }
        }
        val scrollListener = ViewTreeObserver.OnScrollChangedListener {
            updateContinueAvailability()
        }
        scroll.viewTreeObserver.addOnScrollChangedListener(scrollListener)

        val lifecycle = (activity as? LifecycleOwner)?.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) dialog.dismiss()
        }
        dialog.setOnCancelListener { onDeclined() }
        dialog.setOnDismissListener {
            openDialogs.remove(activity)
            lifecycle?.removeObserver(observer)
            if (scroll.viewTreeObserver.isAlive) {
                scroll.viewTreeObserver.removeOnScrollChangedListener(scrollListener)
            }
        }
        continueButton.setOnClickListener {
            if (!continueButton.isEnabled) return@setOnClickListener
            if (activity.isFinishing || activity.isDestroyed) {
                dialog.dismiss()
                return@setOnClickListener
            }
            continueButton.isEnabled = false
            preferences.edit().putInt(ACCEPTED_VERSION, VERSION).apply()
            dialog.dismiss()
            onAccepted()
        }

        openDialogs[activity] = dialog
        lifecycle?.addObserver(observer)
        dialog.show()
        val metrics = activity.resources.displayMetrics
        val width = if (tv) ViewGroup.LayoutParams.MATCH_PARENT else minOf(metrics.widthPixels - dp(24), dp(560)).coerceAtLeast(1)
        val height = if (tv) ViewGroup.LayoutParams.MATCH_PARENT else minOf((metrics.heightPixels * 0.90f).roundToInt(), dp(760)).coerceAtLeast(1)
        dialog.window?.setLayout(width, height)
        scroll.post {
            updateContinueAvailability()
            if (tv) {
                if (continueButton.isEnabled) continueButton.requestFocus() else scroll.requestFocus()
            }
        }
    }
}
