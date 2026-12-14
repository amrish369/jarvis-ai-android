package com.amrish.jarvis.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import com.amrish.jarvis.Prefs
import kotlin.math.abs

/**
 * A small draggable Jarvis button drawn as an accessibility overlay, so it floats over every app
 * without the "display over other apps" permission. Tap = speak a command, long-press = open Control X.
 * Drag to move; it snaps to the nearest screen edge and remembers its place.
 */
class FloatingBubble(
    private val context: Context,
    private val wm: WindowManager,
    private val onTap: () -> Unit,
    private val onLongPress: () -> Unit
) {
    private var view: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private val density = context.resources.displayMetrics.density
    private val sizePx = (56 * density).toInt()

    val isShown: Boolean get() = view != null

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (view != null) return
        val bubble = TextView(context).apply {
            text = "J"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            contentDescription = "Jarvis: tap to speak, long press to open Control X"
            background = circle(IDLE_COLOR)
            elevation = 8 * density
        }
        val lp = WindowManager.LayoutParams(
            sizePx, sizePx,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (Prefs.bubbleRight(context)) screenWidth() - sizePx else 0
            y = Prefs.bubbleY(context).coerceIn(0, maxOf(0, screenHeight() - sizePx))
        }

        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var dragging = false; var longFired = false
        val longPress = Runnable { if (!dragging) { longFired = true; onLongPress() } }

        bubble.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y
                    dragging = false; longFired = false
                    v.postDelayed(longPress, longPressMs)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        v.removeCallbacks(longPress)
                    }
                    if (dragging) {
                        lp.x = (startX + dx).toInt().coerceIn(0, screenWidth() - sizePx)
                        lp.y = (startY + dy).toInt().coerceIn(0, screenHeight() - sizePx)
                        try { wm.updateViewLayout(v, lp) } catch (_: Exception) { }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(longPress)
                    if (dragging) {
                        val right = lp.x + sizePx / 2 > screenWidth() / 2
                        lp.x = if (right) screenWidth() - sizePx else 0
                        try { wm.updateViewLayout(v, lp) } catch (_: Exception) { }
                        Prefs.setBubblePosition(context, lp.y, right)
                    } else if (!longFired && e.actionMasked == MotionEvent.ACTION_UP) {
                        v.performClick()
                        onTap()
                    }
                    true
                }
                else -> false
            }
        }
        try {
            wm.addView(bubble, lp)
            view = bubble
            params = lp
        } catch (_: Exception) { }
    }

    fun hide() {
        view?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        view = null
        params = null
    }

    /** Hidden while a screenshot is taken so the AI does not see the bubble. */
    fun setVisible(visible: Boolean) {
        view?.alpha = if (visible) 1f else 0f
    }

    /** Red and slightly bigger text while listening, blue when idle. */
    fun setListening(listening: Boolean) {
        val v = view ?: return
        v.background = circle(if (listening) LISTEN_COLOR else IDLE_COLOR)
        v.text = if (listening) "●" else "J"
        v.animate().scaleX(if (listening) 1.15f else 1f).scaleY(if (listening) 1.15f else 1f).setDuration(150).start()
    }

    private fun circle(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        setStroke((2 * density).toInt(), Color.rgb(66, 199, 255))
    }

    private fun screenWidth() = context.resources.displayMetrics.widthPixels
    private fun screenHeight() = context.resources.displayMetrics.heightPixels

    private companion object {
        val IDLE_COLOR = Color.argb(225, 8, 30, 52)
        val LISTEN_COLOR = Color.argb(235, 170, 25, 40)
    }
}
