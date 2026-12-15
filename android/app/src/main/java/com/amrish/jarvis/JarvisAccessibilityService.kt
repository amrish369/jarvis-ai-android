package com.amrish.jarvis

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.amrish.jarvis.security.ActionPolicy
import java.util.Locale

/**
 * User-enabled accessibility service: reads the screen as numbered elements, performs taps,
 * typing, scrolling and global actions, and shows Control X overlays (Stop button, confirmations)
 * on top of other apps without needing the "draw over apps" permission.
 */
class JarvisAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var instance: JarvisAccessibilityService? = null
            private set

        fun isEnabled(): Boolean = instance != null
        private const val MAX_ELEMENTS = 70
    }

    /** Nodes from the last screen snapshot, by the index the AI sees. */
    private val lastNodes = mutableListOf<AccessibilityNodeInfo>()
    private var stopView: View? = null
    private var confirmView: View? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    @Volatile private var lastEventPackage: String? = null

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event?.packageName?.toString()?.let { lastEventPackage = it }
    }
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        hideStopButton()
        hideConfirmation()
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun foregroundPackage(): String =
        rootInActiveWindow?.packageName?.toString() ?: lastEventPackage.orEmpty()

    /** Banking, UPI and trading apps are never read or touched. */
    private fun isFinancialScreen(): Boolean = ActionPolicy.isFinancialPackage(foregroundPackage())

    // ── screen reading ──

    /** Numbered list of useful elements, e.g. `[3] button "Send"`. Indices are valid until the next call. */
    fun describeScreen(): String {
        lastNodes.clear()
        val root = rootInActiveWindow ?: return "No active window"
        if (isFinancialScreen()) return "Financial app is open. Control X does not read or control banking, UPI or trading apps."
        val lines = mutableListOf<String>()
        walk(root, lines, 0)
        if (lines.isEmpty()) return "Screen has no readable elements (app may block accessibility or is loading)"
        return lines.joinToString("\n").take(6000)
    }

    private fun walk(node: AccessibilityNodeInfo?, lines: MutableList<String>, depth: Int) {
        if (node == null || depth > 25 || lines.size >= MAX_ELEMENTS) return
        if (!node.isVisibleToUser) return
        val text = node.text?.toString()?.trim()?.replace("\n", " ").orEmpty()
        val desc = node.contentDescription?.toString()?.trim()?.replace("\n", " ").orEmpty()
        val hint = if (android.os.Build.VERSION.SDK_INT >= 26) node.hintText?.toString()?.trim().orEmpty() else ""
        // Password fields: never read their content, only say that one exists.
        val label = if (node.isPassword) "[password field — owner types it]"
            else listOf(text, desc, hint).firstOrNull { it.isNotBlank() }.orEmpty().take(80)
        val role = when {
            node.isEditable -> "input"
            node.isCheckable -> if (node.isChecked) "toggle(on)" else "toggle(off)"
            node.isClickable || node.isLongClickable -> "button"
            node.isScrollable -> "list"
            else -> "text"
        }
        val useful = node.isEditable || node.isScrollable ||
            ((node.isClickable || node.isLongClickable || node.isCheckable) && label.isNotBlank()) ||
            (role == "text" && label.isNotBlank())
        if (useful) {
            val idx = lastNodes.size
            lastNodes.add(node)
            val extra = buildString {
                if (node.isFocused) append(" (focused)")
                if (!node.isEnabled) append(" (disabled)")
            }
            lines.add("[$idx] $role \"$label\"$extra")
        }
        for (i in 0 until node.childCount) walk(node.getChild(i), lines, depth + 1)
    }

    private fun nodeAt(index: Int): AccessibilityNodeInfo? = lastNodes.getOrNull(index)?.takeIf { it.refresh() }

    fun labelAt(index: Int): String {
        val n = lastNodes.getOrNull(index) ?: return ""
        return (n.text ?: n.contentDescription ?: "").toString()
    }

    // ── actions ──

    fun clickIndex(index: Int): Boolean {
        if (isFinancialScreen()) return false
        val node = nodeAt(index) ?: return false
        val target = clickableAncestor(node)
        if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        return tapCenter(node)
    }

    fun longPressIndex(index: Int): Boolean {
        if (isFinancialScreen()) return false
        val node = nodeAt(index) ?: return false
        var n: AccessibilityNodeInfo? = node
        repeat(8) {
            val cur = n ?: return@repeat
            if (cur.isLongClickable && cur.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return true
            n = cur.parent
        }
        val r = Rect().also { node.getBoundsInScreen(it) }
        return gesture(r.centerX().toFloat(), r.centerY().toFloat(), r.centerX().toFloat(), r.centerY().toFloat(), 700)
    }

    fun clickText(target: String): Boolean {
        if (target.isBlank() || isFinancialScreen()) return false
        val root = rootInActiveWindow ?: return false
        val nodes = root.findAccessibilityNodeInfosByText(target)
        val exact = nodes.sortedBy { if ((it.text ?: it.contentDescription)?.toString()?.equals(target, true) == true) 0 else 1 }
        for (node in exact) {
            if (!node.isVisibleToUser) continue
            val c = clickableAncestor(node)
            if (c?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
            if (tapCenter(node)) return true
        }
        return false
    }

    fun typeText(value: String): Boolean = typeText(value, null)

    fun typeText(value: String, index: Int?): Boolean {
        if (value.isBlank() || isFinancialScreen()) return false
        val root = rootInActiveWindow ?: return false
        val field = index?.let { nodeAt(it) }?.takeIf { it.isEditable }
            ?: root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
            ?: firstEditable(root, 0)
            ?: return false
        // The agent never types into password fields; credentials stay with the owner.
        if (field.isPassword) return false
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value.take(4000))
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun firstEditable(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (node == null || depth > 25) return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) firstEditable(node.getChild(i), depth + 1)?.let { return it }
        return null
    }

    fun scroll(direction: String, index: Int?): Boolean {
        if (isFinancialScreen()) return false
        val dir = direction.lowercase(Locale.ROOT)
        val forward = dir == "down" || dir == "right"
        val node = index?.let { nodeAt(it) }?.let { scrollableAncestor(it) }
            ?: rootInActiveWindow?.let { largestScrollable(it) }
        if (node != null) {
            val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (node.performAction(action)) return true
        }
        // Fallback: swipe gesture across the middle of the screen.
        val w = resources.displayMetrics.widthPixels.toFloat()
        val h = resources.displayMetrics.heightPixels.toFloat()
        return when (dir) {
            "down" -> gesture(w / 2, h * 0.75f, w / 2, h * 0.25f, 350)
            "up" -> gesture(w / 2, h * 0.25f, w / 2, h * 0.75f, 350)
            "right" -> gesture(w * 0.85f, h / 2, w * 0.15f, h / 2, 300)
            "left" -> gesture(w * 0.15f, h / 2, w * 0.85f, h / 2, 300)
            else -> false
        }
    }

    private fun largestScrollable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0
        fun visit(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 25) return
            if (n.isScrollable && n.isVisibleToUser) {
                val r = Rect().also { n.getBoundsInScreen(it) }
                val a = r.width() * r.height()
                if (a > bestArea) { bestArea = a; best = n }
            }
            for (i in 0 until n.childCount) visit(n.getChild(i), d + 1)
        }
        visit(root, 0)
        return best
    }

    private fun scrollableAncestor(start: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var n: AccessibilityNodeInfo? = start
        repeat(10) {
            val cur = n ?: return null
            if (cur.isScrollable) return cur
            n = cur.parent
        }
        return null
    }

    private fun clickableAncestor(start: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var n: AccessibilityNodeInfo? = start
        repeat(8) {
            val cur = n ?: return null
            if (cur.isClickable && cur.isEnabled) return cur
            n = cur.parent
        }
        return null
    }

    private fun tapCenter(node: AccessibilityNodeInfo): Boolean {
        val r = Rect().also { node.getBoundsInScreen(it) }
        if (r.isEmpty) return false
        return gesture(r.centerX().toFloat(), r.centerY().toFloat(), r.centerX().toFloat(), r.centerY().toFloat(), 80)
    }

    private fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, duration: Long): Boolean {
        if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) return false
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        return dispatchGesture(g, null, null)
    }

    private fun isInsideScreen(x: Int, y: Int): Boolean {
        val m = resources.displayMetrics
        return x in 0 until m.widthPixels && y in 0 until m.heightPixels
    }

    fun tap(x: Int, y: Int): Boolean {
        if (isFinancialScreen() || !isInsideScreen(x, y)) return false
        return gesture(x.toFloat(), y.toFloat(), x.toFloat(), y.toFloat(), 80)
    }

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 350): Boolean {
        if (isFinancialScreen() || !isInsideScreen(x1, y1) || !isInsideScreen(x2, y2)) return false
        return gesture(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), durationMs.coerceIn(100, 1500))
    }

    fun launchPackage(packageName: String): Boolean {
        val safe = packageName.trim().take(180)
        if (safe.isBlank() || ActionPolicy.isFinancialPackage(safe)) return false
        val intent: Intent = packageManager.getLaunchIntentForPackage(safe) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { startActivity(intent); true } catch (_: Exception) { false }
    }

    fun global(type: String): Boolean = when (type.uppercase(Locale.ROOT)) {
        "HOME" -> performGlobalAction(GLOBAL_ACTION_HOME)
        "BACK" -> performGlobalAction(GLOBAL_ACTION_BACK)
        "RECENTS" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        "NOTIFICATIONS" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        "QUICK_SETTINGS" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        "POWER_DIALOG" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
        else -> false
    }

    // ── overlays (TYPE_ACCESSIBILITY_OVERLAY needs no extra permission) ──

    private val wm: WindowManager get() = getSystemService(WINDOW_SERVICE) as WindowManager

    private fun overlayParams(gravity: Int, focusable: Boolean) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { this.gravity = gravity; y = 120 }

    private fun pill(color: Int) = GradientDrawable().apply {
        cornerRadius = 48f
        setColor(color)
        setStroke(3, Color.rgb(66, 199, 255))
    }

    fun showStopButton(onStop: () -> Unit) {
        if (stopView != null) return
        val b = Button(this).apply {
            text = "■  STOP CONTROL X"
            setTextColor(Color.WHITE)
            background = pill(Color.argb(230, 150, 20, 30))
            setPadding(40, 10, 40, 10)
            setOnClickListener { onStop() }
        }
        try { wm.addView(b, overlayParams(Gravity.TOP or Gravity.CENTER_HORIZONTAL, false)); stopView = b } catch (_: Exception) { }
    }

    fun hideStopButton() {
        stopView?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        stopView = null
    }

    /** Shows Allow / Cancel on top of whatever app is open. Exactly one callback fires. */
    fun showConfirmation(message: String, onResult: (Boolean) -> Unit): Boolean {
        hideConfirmation()
        var answered = false
        fun answer(v: Boolean) { if (!answered) { answered = true; hideConfirmation(); onResult(v) } }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pill(Color.argb(240, 5, 11, 20))
            setPadding(44, 32, 44, 28)
        }
        val title = TextView(this).apply {
            text = "Control X permission"
            setTextColor(Color.rgb(66, 199, 255))
            textSize = 14f
        }
        val msg = TextView(this).apply {
            text = message.take(300)
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(0, 12, 0, 20)
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        val cancel = Button(this).apply { text = "Cancel"; setOnClickListener { answer(false) } }
        val allow = Button(this).apply { text = "Allow"; setOnClickListener { answer(true) } }
        row.addView(cancel); row.addView(allow)
        box.addView(title); box.addView(msg); box.addView(row)
        return try {
            wm.addView(box, overlayParams(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, true).apply {
                width = (resources.displayMetrics.widthPixels * 0.92).toInt()
            })
            confirmView = box
            true
        } catch (_: Exception) { false }
    }

    fun hideConfirmation() {
        confirmView?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        confirmView = null
    }
}
