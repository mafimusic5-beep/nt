package com.v2ray.ang.ui.premium

import android.app.Activity
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * App-local virtual mouse for ordinary Android TV / Google TV D-pad remotes.
 *
 * The directional keys move a visible cursor and OK generates a genuine
 * down/up touch sequence at that position. This is deliberately limited to
 * Skryon's own window; no Accessibility Service, overlays over other apps,
 * privileged input injection, or extra permissions are needed.
 */
internal class TvRemoteCursorController(private val activity: Activity) {
    private val decor: View = activity.window.decorView
    private val density = activity.resources.displayMetrics.density
    private var cursorX = 0f
    private var cursorY = 0f
    private var placed = false
    private var attached = false
    private var disposed = false

    private val pointer = object : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shape = Path()

        override fun draw(canvas: Canvas) {
            if (!placed) return
            val x = cursorX
            val y = cursorY

            // Familiar white arrow with a thick dark outline, readable over
            // both light and dark screens. The tip is the click location.
            shape.reset()
            shape.moveTo(x, y)
            shape.lineTo(x, y + 26f * density)
            shape.lineTo(x + 6f * density, y + 20f * density)
            shape.lineTo(x + 11f * density, y + 32f * density)
            shape.lineTo(x + 16f * density, y + 30f * density)
            shape.lineTo(x + 11f * density, y + 18f * density)
            shape.lineTo(x + 22f * density, y + 17f * density)
            shape.close()

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f * density
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = Color.rgb(22, 58, 43)
            canvas.drawPath(shape, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            canvas.drawPath(shape, paint)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Android")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private val sizeListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        updateBounds()
    }

    init {
        decor.addOnLayoutChangeListener(sizeListener)
        decor.post {
            if (disposed) return@post
            if (!attached) {
                pointer.setBounds(0, 0, decor.width, decor.height)
                decor.overlay.add(pointer)
                attached = true
            }
            updateBounds()
        }
    }

    /** The normal keyboard and Android system Back behavior stay untouched. */
    fun dispatch(event: KeyEvent): Boolean {
        // Let the television's on-screen keyboard use its own D-pad keys.
        if (ViewCompat.getRootWindowInsets(decor)
                ?.isVisible(WindowInsetsCompat.Type.ime()) == true) return false
        val code = event.keyCode
        val arrow = when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN -> true
            else -> false
        }
        val select = code == KeyEvent.KEYCODE_DPAD_CENTER ||
            code == KeyEvent.KEYCODE_ENTER ||
            code == KeyEvent.KEYCODE_NUMPAD_ENTER ||
            code == KeyEvent.KEYCODE_BUTTON_A

        if (!arrow && !select) return false
        if (event.action == KeyEvent.ACTION_UP) return true
        if (event.action != KeyEvent.ACTION_DOWN) return true
        if (!placed) updateBounds()
        if (!placed) return true

        if (arrow) {
            // Holding the button accelerates movement on 1080p/4K TVs.
            val pixels = (if (event.repeatCount > 8) 65f
                else if (event.repeatCount > 2) 40f else 24f) * density
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> cursorX -= pixels
                KeyEvent.KEYCODE_DPAD_RIGHT -> cursorX += pixels
                KeyEvent.KEYCODE_DPAD_UP -> cursorY -= pixels
                KeyEvent.KEYCODE_DPAD_DOWN -> cursorY += pixels
            }
            keepOnScreen()
            pointer.invalidateSelf()
        } else if (event.repeatCount == 0) {
            clickAtCursor()
        }
        return true
    }

    private fun updateBounds() {
        val width = decor.width
        val height = decor.height
        if (width <= 0 || height <= 0) return
        pointer.setBounds(0, 0, width, height)
        if (!placed) {
            cursorX = width / 2f
            cursorY = height / 2f
            placed = true
        }
        keepOnScreen()
        pointer.invalidateSelf()
    }

    private fun keepOnScreen() {
        val margin = 8f * density
        cursorX = cursorX.coerceIn(margin, (decor.width - margin).coerceAtLeast(margin))
        cursorY = cursorY.coerceIn(margin, (decor.height - margin).coerceAtLeast(margin))
    }

    private fun clickAtCursor() {
        val time = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN,
            cursorX, cursorY, 0)
        val up = MotionEvent.obtain(time, time + 65, MotionEvent.ACTION_UP,
            cursorX, cursorY, 0)
        try {
            // Dispatch through the Activity so Compose and View buttons receive
            // the same events as an ordinary screen tap.
            activity.dispatchTouchEvent(down)
            activity.dispatchTouchEvent(up)
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    fun dispose() {
        disposed = true
        decor.removeOnLayoutChangeListener(sizeListener)
        if (attached) decor.overlay.remove(pointer)
        attached = false
    }

    companion object {
        fun isTv(activity: Activity): Boolean {
            val uiMode = activity.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
            return uiMode == Configuration.UI_MODE_TYPE_TELEVISION ||
                activity.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        }
    }
}
