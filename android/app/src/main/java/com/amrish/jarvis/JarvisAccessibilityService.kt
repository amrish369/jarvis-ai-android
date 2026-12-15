package com.amrish.jarvis

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import android.view.Display
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.amrish.jarvis.autopilot.AgentRunner
import com.amrish.jarvis.overlay.FloatingBubble
import com.amrish.jarvis.voice.VoiceState
import java.io.ByteArrayOutputStream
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
        /** The live, connected service, or null. Cleared on unbind/destroy, so it is never a stale instance. */
        @Volatile private var live: JarvisAccessibilityService? = null
        val instance: JarvisAccessibilityService? get() = live

        /** True only while Android has the service bound and connected (not just "ON in Settings"). */
        fun isConnected(): Boolean = live != null

        /** Kept for older callers: means connected. Use [AccessibilityStatus] for the full state. */
        fun isEnabled(): Boolean = isConnected()
        private const val MAX_ELEMENTS = 70
        private const val SCREENSHOT_WIDTH = 720
    }

    /** Nodes from the last screen snapshot, by the index the AI sees. */
    private val lastNodes = mutableListOf<AccessibilityNodeInfo>()
    /** Label of each node when the screen was read, to detect an index that now points at something else. */
    private val lastLabels = mutableListOf<String>()
    private var stopView: View? = null
    private var confirmView: View? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var bubble: FloatingBubble? = null
    private var commandRecognizer: SpeechRecognizer? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        live = this
        AccessibilityStatus.onChanged(this)
        // A bubble failure must never stop the service from counting as connected.
        if (Prefs.bubbleEnabled(this)) try { showBubble() } catch (_: Exception) { }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        tearDown()
        AccessibilityStatus.onChanged(applicationContext, restartGrace = true)
        return super.onUnbind(intent)
    }

    @Volatile private var lastEventPackage: String? = null

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event?.packageName?.toString()?.let { lastEventPackage = it }
    }
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        tearDown()
        AccessibilityStatus.onChanged(applicationContext, restartGrace = true)
        super.onDestroy()
    }

    private fun tearDown() {
        if (live === this) live = null
        try { hideStopButton(); hideConfirmation(); hideBubble(); endCommandListening() } catch (_: Exception) { }
        lastNodes.clear(); lastLabels.clear()
    }

    fun foregroundPackage(): String =
        rootInActiveWindow?.packageName?.toString() ?: lastEventPackage.orEmpty()

    /** Banking, UPI and trading apps are never read or touched. */
    private fun isFinancialScreen(): Boolean = ActionPolicy.isFinancialPackage(foregroundPackage())

    // ── screen reading ──

    /** Numbered list of useful elements, e.g. `[3] button "Send"`. Indices are valid until the next call. */
    fun describeScreen(): String {
        lastNodes.clear()
        lastLabels.clear()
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
        val label = listOf(text, desc, hint).firstOrNull { it.isNotBlank() }.orEmpty().take(80)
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
            lastLabels.add(label)
            val extra = buildString {
                if (node.isFocused) append(" (focused)")
                if (!node.isEnabled) append(" (disabled)")
            }
            lines.add("[$idx] $role \"$label\"$extra")
        }
        for (i in 0 until node.childCount) walk(node.getChild(i), lines, depth + 1)
    }

    /**
     * Cheap fingerprint of what is on screen (app + visible texts), used to tell whether an action
     * changed anything and whether the screen has finished loading. Does not touch the element list.
     */
    fun screenSignature(): String {
        val root = rootInActiveWindow ?: return "none"
        val sb = StringBuilder(root.packageName?.toString().orEmpty())
        var count = 0
        fun visit(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 25 || count > 150 || !n.isVisibleToUser) return
            val t = n.text ?: n.contentDescription
            if (!t.isNullOrBlank()) { sb.append('|').append(t.toString().take(40)); count++ }
            if (n.isChecked) sb.append("[on]")
            if (n.isFocused) sb.append("[f]")
            for (i in 0 until n.childCount) visit(n.getChild(i), depth + 1)
        }
        visit(root, 0)
        return sb.toString().hashCode().toString() + ":" + count
    }

    /**
     * The node for [index] from the last screen read, refreshed. Null when it left the screen or now shows
     * a different label (the screen changed after it was read), so a stale index never taps the wrong thing.
     */
    private fun nodeAt(index: Int): AccessibilityNodeInfo? {
        val n = lastNodes.getOrNull(index) ?: return null
        if (!n.refresh() || !n.isVisibleToUser) return null
        val expected = lastLabels.getOrNull(index).orEmpty()
        if (expected.isNotBlank() && currentLabel(n) != expected) return null
        return n
    }

    private fun currentLabel(node: AccessibilityNodeInfo): String {
        val text = node.text?.toString()?.trim()?.replace("\n", " ").orEmpty()
        val desc = node.contentDescription?.toString()?.trim()?.replace("\n", " ").orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= 26) node.hintText?.toString()?.trim().orEmpty() else ""
        return listOf(text, desc, hint).firstOrNull { it.isNotBlank() }.orEmpty().take(80)
    }

    // ── media playback (YouTube) ──

    /**
     * Fresh signals from the current screen for playback checks: `id:<view id>` and `desc:<content description>`
     * of visible nodes. Read from a new root every call, so it always reflects the screen after a transition.
     */
    fun playerSignals(): List<String> {
        if (isFinancialScreen()) return emptyList()
        val root = rootInActiveWindow ?: return emptyList()
        val out = mutableListOf<String>()
        fun visit(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 30 || out.size > 400 || !n.isVisibleToUser) return
            n.viewIdResourceName?.let { out.add("id:$it") }
            n.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { out.add("desc:" + it.take(200)) }
            for (i in 0 until n.childCount) visit(n.getChild(i), d + 1)
        }
        visit(root, 0)
        return out
    }

    /**
     * Taps the most relevant video in a YouTube results list (skips ads, Shorts and [skip] labels).
     * Returns the label that was tapped, or null when no video result is visible.
     */
    fun clickBestVideoResult(query: String, skip: Set<String>): String? {
        if (isFinancialScreen()) return null
        val root = rootInActiveWindow ?: return null
        val candidates = mutableListOf<Pair<AccessibilityNodeInfo, String>>()
        fun visit(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 30 || candidates.size > 40 || !n.isVisibleToUser) return
            val label = (n.contentDescription ?: n.text)?.toString()?.trim().orEmpty()
            if (n.isClickable && label.isNotBlank()) candidates.add(n to label)
            for (i in 0 until n.childCount) visit(n.getChild(i), d + 1)
        }
        visit(root, 0)
        val labels = candidates.map { it.second }
        val pick = com.amrish.jarvis.autopilot.PlaybackCheck.bestResult(query, labels, skip) ?: return null
        val node = candidates[pick].first
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK) || tapCenter(node)) return candidates[pick].second
        return null
    }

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

    // ── floating bubble + in-place voice command ──

    fun showBubble() {
        if (bubble?.isShown == true) return
        bubble = FloatingBubble(this, wm,
            onTap = { listenForCommand() },
            onLongPress = { openControlX() }
        ).also { it.show() }
    }

    fun hideBubble() {
        bubble?.hide()
        bubble = null
    }

    private fun openControlX() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        try { startActivity(i) } catch (_: Exception) { }
    }

    /**
     * Listens for one command on top of whatever app is open and hands it to the agent.
     * Used by the bubble and by the "Hey Jarvis" wake word. Tapping while the agent runs stops it.
     */
    fun listenForCommand() {
        mainHandler.post {
            if (AgentRunner.running) { AgentRunner.stop(); return@post }
            if (commandRecognizer != null) { endCommandListening(); return@post }
            if (VoiceState.conversationActive) { toast("Conversation on hai, seedha boliye"); return@post }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                toast("Microphone permission chahiye — Control X kholo")
                openControlX()
                return@post
            }
            if (!SpeechRecognizer.isRecognitionAvailable(this)) { toast("Speech recognition is not available"); return@post }
            val lang = Prefs.language(this)
            VoiceState.bubbleListening = true
            bubble?.setListening(true)
            beep()
            val rec = SpeechRecognizer.createSpeechRecognizer(this)
            commandRecognizer = rec
            rec.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onError(error: Int) {
                    endCommandListening()
                    if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                        toast(if (lang == "en-IN") "Didn't catch that" else "Samajh nahi aaya, dobara bolo")
                }
                override fun onResults(results: Bundle?) {
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                    endCommandListening()
                    if (spoken.isBlank()) return
                    toast("You: $spoken")
                    AgentRunner.init(this@JarvisAccessibilityService)
                    AgentRunner.start(spoken, lang)
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            try { rec.startListening(intent) } catch (_: Exception) { endCommandListening() }
        }
    }

    private fun endCommandListening() {
        commandRecognizer?.let { try { it.cancel(); it.destroy() } catch (_: Exception) { } }
        commandRecognizer = null
        VoiceState.bubbleListening = false
        bubble?.setListening(false)
    }

    private fun beep() {
        try {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 60)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
            mainHandler.postDelayed({ tone.release() }, 300)
        } catch (_: Exception) { }
    }

    private fun toast(text: String) = mainHandler.post { Toast.makeText(this, text, Toast.LENGTH_SHORT).show() }

    // ── vision: screenshot for the agent (Android 11+) ──

    /**
     * Captures the screen as a small JPEG (base64), with Control X's own overlays hidden.
     * Returns null on Android 10 and older, on financial apps, on secure screens or on any error.
     */
    fun captureScreenJpeg(callback: (String?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) { callback(null); return }
        if (isFinancialScreen()) { callback(null); return }
        captureR(callback)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun captureR(callback: (String?) -> Unit) {
        val hidden = listOfNotNull(stopView, confirmView).onEach { it.alpha = 0f }
        bubble?.setVisible(false)
        fun restore() { hidden.forEach { it.alpha = 1f }; bubble?.setVisible(true) }
        mainHandler.postDelayed({
            try {
                takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        restore()
                        Thread {
                            val b64 = try { encodeScreenshot(result) } catch (_: Exception) { null }
                            mainHandler.post { callback(b64) }
                        }.start()
                    }
                    override fun onFailure(errorCode: Int) { restore(); callback(null) }
                })
            } catch (_: Exception) { restore(); callback(null) }
        }, 60)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun encodeScreenshot(result: AccessibilityService.ScreenshotResult): String? {
        val buffer = result.hardwareBuffer
        try {
            val hw = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) ?: return null
            val soft = hw.copy(Bitmap.Config.ARGB_8888, false)
            hw.recycle()
            soft ?: return null
            val scale = minOf(1f, SCREENSHOT_WIDTH.toFloat() / soft.width)
            val scaled = if (scale < 1f) Bitmap.createScaledBitmap(soft, (soft.width * scale).toInt(), (soft.height * scale).toInt(), true) else soft
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 60, out)
            if (scaled !== soft) scaled.recycle()
            soft.recycle()
            return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } finally {
            buffer.close()
        }
    }

    /** Taps a point given as 0..1000 of the screenshot width/height (vision answers). */
    fun tapNormalized(x: Int, y: Int): Boolean {
        if (isFinancialScreen() || x !in 0..1000 || y !in 0..1000) return false
        val (w, h) = fullScreenSize()
        val px = (x / 1000f * (w - 1)).coerceIn(0f, w - 1f)
        val py = (y / 1000f * (h - 1)).coerceIn(0f, h - 1f)
        return gesture(px, py, px, py, 80)
    }

    private fun fullScreenSize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            return b.width() to b.height()
        }
        val m = resources.displayMetrics
        return m.widthPixels to m.heightPixels
    }
}
