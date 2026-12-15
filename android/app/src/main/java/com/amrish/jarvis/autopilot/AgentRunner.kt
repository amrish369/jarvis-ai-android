package com.amrish.jarvis.autopilot

import com.amrish.jarvis.AppCatalog
import com.amrish.jarvis.JarvisAccessibilityService
import com.amrish.jarvis.Prefs
import com.amrish.jarvis.learning.LearningStore

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * The agent loop: ask the server for one action, run it, wait for the screen to settle,
 * read the screen, and repeat until the goal is done, the user stops it, or 20 steps pass.
 * Lives outside the Activity so it keeps working while other apps are in front.
 */
object AgentRunner {
    interface Listener {
        fun onStatus(text: String)
        fun onLog(line: String)
        fun onRunningChanged(running: Boolean)
    }

    private const val MAX_STEPS = 25
    private val main = Handler(Looper.getMainLooper())
    private val api = AgentApi()
    private var executor: ActionExecutor? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private lateinit var appContext: Context

    var listener: Listener? = null
    @Volatile var running = false
        private set
    private var cancelled = false
    private var runId = 0
    private var goal = ""
    private var language = "hi-IN"
    private var steps = JSONArray()
    private var serverRetries = 0
    /** The agent's plan / progress notes; sent back every step so it remembers what is done (Mobile-Agent-v2 style). */
    private var notepad = ""
    @Volatile private var lastSpoken = ""
    @Volatile private var lastSpokenAt = 0L

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        executor = ActionExecutor(appContext)
        LearningStore.init(appContext)
        tts = TextToSpeech(appContext) { status -> ttsReady = status == TextToSpeech.SUCCESS }
    }

    /**
     * Entry point for every spoken or typed task (app screen, bubble, wake word, continuous conversation).
     * Returns false when the text was ignored (the assistant's own voice, or a stop word with nothing running).
     */
    fun start(goalText: String, lang: String): Boolean {
        val text = goalText.trim()
        if (text.isBlank()) return false
        if (QuickCommand.isEcho(text, lastSpoken, System.currentTimeMillis() - lastSpokenAt)) {
            log("(ignored my own voice: $text)")
            return false
        }
        if (QuickCommand.isStop(text)) { if (running) stop(); return false }
        if (running) { status("Pehle wala kaam chal raha hai"); return false }
        language = lang
        if (QuickCommand.isWrongFeedback(text)) {
            val marked = LearningStore.markLastWrong()
            log("You: $text")
            speak(if (marked) (if (lang == "en-IN") "Sorry, I'll remember that." else "Sorry, yaad rakhunga.")
                  else (if (lang == "en-IN") "Okay." else "Theek hai."))
            return true
        }
        if (tryQuickOpen(text)) return true
        running = true
        cancelled = false
        serverRetries = 0
        runId++
        goal = text
        steps = JSONArray()
        notepad = ""
        listener?.onRunningChanged(true)
        log("You: $text")
        JarvisAccessibilityService.instance?.showStopButton { stop() }
        nextStep(runId)
        return true
    }

    /** "open YouTube" / "YouTube kholo": opened right here, once, with no AI round trip. */
    private fun tryQuickOpen(text: String): Boolean {
        val spoken = QuickCommand.openAppName(text) ?: return false
        val ctx: Context = JarvisAccessibilityService.instance ?: appContext
        val learned = LearningStore.appFor(spoken)
        val opened = (learned != null && AppCatalog.launchByName(ctx, learned)) || AppCatalog.launchByName(ctx, spoken)
        if (!opened) return false // maybe a settings page or a bigger task: let the agent handle it
        log("You: $text")
        val msg = if (language == "en-IN") "Opening $spoken." else "$spoken khol raha hoon."
        log("Control X: $msg")
        speak(msg)
        LearningStore.record(text, "launch_app{app_name:${learned ?: spoken}}", true)
        status("DONE")
        return true
    }

    fun stop() {
        if (!running) return
        cancelled = true
        tts?.stop()
        speak(if (language == "en-IN") "Stopped." else "Ruk gaya.")
        finish("STOPPED")
    }

    private fun finish(statusText: String) {
        if (goal.isNotBlank() && steps.length() > 0) {
            val ok = statusText == "DONE"
            LearningStore.record(goal, recipe(), ok, if (ok) "" else lastError().ifBlank { statusText.lowercase(Locale.ROOT) })
        }
        running = false
        runId++
        JarvisAccessibilityService.instance?.let { it.hideStopButton(); it.hideConfirmation() }
        status(statusText)
        listener?.onRunningChanged(false)
    }

    private fun nextStep(id: Int) {
        if (cancelled || id != runId) return
        if (steps.length() >= MAX_STEPS) { speak("Bahut steps ho gaye, ruk raha hoon."); finish("STEP LIMIT"); return }
        when (LoopGuard.check(guardSteps())) {
            LoopGuard.Verdict.DONE_REPEATED -> { finish("DONE"); return }
            LoopGuard.Verdict.STUCK -> {
                speak(if (language == "en-IN") "I'm stuck on this, stopping." else "Ye nahi ho pa raha, ruk raha hoon.")
                finish("STUCK"); return
            }
            LoopGuard.Verdict.CONTINUE -> Unit
        }
        val service = JarvisAccessibilityService.instance
        val fg = service?.foregroundPackage().orEmpty()
        val screen = screenFor(service, fg)
        status("THINKING… (step ${steps.length() + 1})")
        if (service != null && Prefs.visionEnabled(appContext) &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && needsVision(screen)) {
            service.captureScreenJpeg { shot ->
                if (cancelled || id != runId) return@captureScreenJpeg
                if (shot != null) status("LOOKING AT SCREEN… (step ${steps.length() + 1})")
                askServer(id, screen, fg, shot)
            }
        } else askServer(id, screen, fg, null)
    }

    /**
     * Vision is used only when the accessibility text is not enough: few readable elements,
     * the last step failed or was a point tap, or the goal is about what is on the screen.
     */
    internal fun needsVision(screen: String): Boolean {
        val elements = screen.lineSequence().count { it.startsWith("[") }
        if (screen.contains("Financial app is open") || screen.contains("Foreground is Control X itself")) return false
        if (elements < 8) return true
        val last = if (steps.length() > 0) steps.optJSONObject(steps.length() - 1) else null
        if (last != null && (!last.optBoolean("ok", true) || last.optString("action") == "tap_point" ||
                (last.has("screen_changed") && !last.optBoolean("screen_changed")))) return true
        return VISION_WORDS.containsMatchIn(goal)
    }

    private val VISION_WORDS = Regex(
        "(?i)screen|screenshot|dikh|dekh|photo|image|picture|tasveer|kya likha|read this|padh|icon|color|colour|chart|game"
    )

    /**
     * The screen text the AI sees. It always states that Control X's accessibility service is on
     * (so the AI never goes to Settings to turn on TalkBack), and Control X's own window is not
     * offered as something to tap.
     */
    private fun screenFor(service: JarvisAccessibilityService?, fg: String): String {
        if (service == null) return "Control X accessibility service: OFF. Only direct actions (launch_app, youtube, whatsapp, set_alarm, web_search...) work. Do not open settings to fix this; the user enables it."
        val header = "Control X accessibility service: ON and working. Never open Accessibility settings and never touch TalkBack or other screen readers."
        if (fg == appContext.packageName) return "$header\nForeground is Control X itself (the assistant). Its buttons are not part of the task. Use a direct action such as launch_app."
        return header + "\n" + service.describeScreen()
    }

    private fun askServer(id: Int, screen: String, fg: String, screenshot: String?) {
        api.agentStep(goal, language, steps, screen, fg, screenshot, LearningStore.hintsFor(goal), notepad) { result ->
            main.post {
                if (cancelled || id != runId) return@post
                result.onSuccess {
                    serverRetries = 0
                    if (it.notepad.isNotBlank()) notepad = it.notepad
                    if (it.thought.isNotBlank()) log("💭 ${it.thought}")
                    handle(id, it)
                }
                    .onFailure {
                        val msg = it.message ?: "unknown error"
                        // Free AI limits refill within a minute: wait longer for "busy" than for a network blip.
                        val busy = msg.contains("429") || msg.contains("503")
                        val maxRetries = if (busy) 3 else 2
                        if (serverRetries < maxRetries && !msg.contains("401")) {
                            serverRetries++
                            val wait = if (busy) 10_000L * serverRetries else 1500L * serverRetries
                            status(if (busy) "AI BUSY, WAITING ${wait / 1000}s… (${serverRetries}/$maxRetries)" else "RETRYING… (${serverRetries})")
                            if (busy && serverRetries == 1) speak(if (language == "en-IN") "One moment." else "Ek second.")
                            main.postDelayed({ askServer(id, screen, fg, screenshot) }, wait)
                            return@post
                        }
                        log("Error: $msg")
                        speak(if (language == "en-IN") "Could not reach the AI server." else "AI server se baat nahi ho paayi.")
                        finish("FAILED: $msg")
                    }
            }
        }
    }

    private fun handle(id: Int, a: AgentAction) {
        if (a.action != "none" && LoopGuard.repeatsSuccess(guardSteps(), a.action, a.params.toString())) {
            // The AI asked to open the same thing again: the first time already worked.
            finish("DONE"); return
        }
        if (a.speechReply.isNotBlank()) { log("Control X: ${a.speechReply}"); speak(a.speechReply) }
        if (a.action == "none") { finish("DONE"); return }
        log("→ ${a.action} ${a.params}")

        val service = JarvisAccessibilityService.instance
        val blocked = blockedReason(a, service)
        if (blocked != null) {
            record(a, false, blocked)
            log("✗ $blocked")
            main.postDelayed({ nextStep(id) }, 300)
            return
        }
        val needsConfirm = a.requiresConfirmation || a.action == "call" ||
            (a.action == "click" && AgentAction.isRiskyLabel(service?.labelAt(a.params.optInt("index", -1)).orEmpty())) ||
            (a.action == "long_press" && AgentAction.isRiskyLabel(service?.labelAt(a.params.optInt("index", -1)).orEmpty())) ||
            (a.action == "click_text" && AgentAction.isRiskyLabel(a.params.optString("target_text"))) ||
            (a.action == "tap_point" && AgentAction.isRiskyLabel(a.params.optString("label")))
        if (!needsConfirm) { run(id, a); return }

        if (service == null) {
            speak("Confirmation ke liye Accessibility on karo.")
            finish("NEEDS ACCESSIBILITY")
            return
        }
        status("WAITING FOR YOUR OK")
        val question = describeForConfirm(a, service)
        val shown = service.showConfirmation(question) { allowed ->
            main.post {
                if (cancelled || id != runId) return@post
                if (allowed) run(id, a)
                else {
                    record(a, false, "User cancelled this step")
                    speak(if (language == "en-IN") "Okay, cancelled." else "Theek hai, cancel kar diya.")
                    finish("CANCELLED")
                }
            }
        }
        if (!shown) { speak("Permission box nahi dikha paaya, ruk raha hoon."); finish("CONFIRMATION FAILED") }
    }

    private fun describeForConfirm(a: AgentAction, s: JarvisAccessibilityService): String {
        val p = a.params
        return when (a.action) {
            "call" -> "Call ${p.optString("contact_name").ifBlank { p.optString("phone_number") }}?"
            "click", "long_press" -> "Tap \"${s.labelAt(p.optInt("index", -1)).take(60)}\"? ${a.speechReply}"
            "click_text" -> "Tap \"${p.optString("target_text").take(60)}\"? ${a.speechReply}"
            "tap_point" -> "Tap \"${p.optString("label").ifBlank { "this spot" }.take(60)}\"? ${a.speechReply}"
            else -> a.speechReply.ifBlank { "${a.action} ${p}" }
        }
    }

    private fun run(id: Int, a: AgentAction) {
        status("DOING: ${a.action}")
        when (a.action) {
            "research_web" -> {
                api.research(a.params.optString("query"), language) { r ->
                    main.post {
                        if (cancelled || id != runId) return@post
                        r.onSuccess { answer ->
                            log("Control X: $answer")
                            speak(answer.take(600))
                            record(a, true, null, answer.take(400))
                        }.onFailure { record(a, false, it.message) }
                        if (a.done && r.isSuccess) finish("DONE") else main.postDelayed({ nextStep(id) }, 300)
                    }
                }
            }
            "wait" -> {
                record(a, true, null)
                main.postDelayed({ nextStep(id) }, a.params.optInt("seconds", 2).coerceIn(1, 10) * 1000L)
            }
            else -> {
                val before = JarvisAccessibilityService.instance?.screenSignature()
                val error = executor?.execute(a.action, a.params) ?: "Not initialised"
                record(a, error == null, error)
                if (error != null) log("✗ $error")
                if (error == null && a.action == "launch_app") {
                    QuickCommand.openAppName(goal)?.let { LearningStore.rememberApp(it, a.params.optString("app_name")) }
                }
                // A plain "open X" goal is complete as soon as the app opened.
                val openOnly = a.action == "launch_app" && QuickCommand.openAppName(goal) != null
                if ((a.done || openOnly) && error == null) { finish("DONE"); return }
                if (error != null || before == null) { main.postDelayed({ nextStep(id) }, 400L); return }
                awaitSettled(id, before, settleDelay(a.action))
            }
        }
    }

    /** Minimum time for the next screen to start loading before it is read. */
    private fun settleDelay(action: String): Long = when (action) {
        "launch_app", "open_url", "web_search", "youtube", "maps", "whatsapp", "compose_sms", "open_settings", "call", "open_dialer" -> 1500L
        "click", "click_text", "long_press", "tap_point", "global_action" -> 700L
        "scroll", "type_text" -> 500L
        else -> 400L
    }

    /**
     * Waits until the screen stops changing (two equal reads 400 ms apart, at most ~5 s), then notes on the
     * last step whether the action changed the screen at all. "Screen unchanged" tells the AI the tap
     * probably missed, so it tries another way instead of repeating it (reflection).
     */
    private fun awaitSettled(id: Int, before: String, minDelay: Long) {
        val started = System.currentTimeMillis()
        var last: String? = null
        fun poll() {
            if (cancelled || id != runId) return
            val now = JarvisAccessibilityService.instance?.screenSignature() ?: "none"
            val stable = now == last
            if (stable || System.currentTimeMillis() - started > 5000) {
                steps.optJSONObject(steps.length() - 1)?.put("screen_changed", now != before)
                nextStep(id)
                return
            }
            last = now
            main.postDelayed({ poll() }, 400L)
        }
        main.postDelayed({ poll() }, minDelay)
    }

    /** Never let the agent switch on TalkBack or wander into Accessibility settings when Control X is already on. */
    private fun blockedReason(a: AgentAction, service: JarvisAccessibilityService?): String? {
        if (service == null) return null
        val p = a.params
        if (a.action == "open_settings" && p.optString("page") == "accessibility")
            return "Blocked: Control X accessibility is already ON. Do not open Accessibility settings; continue the goal another way."
        val label = when (a.action) {
            "click", "long_press" -> service.labelAt(p.optInt("index", -1))
            "click_text" -> p.optString("target_text")
            "tap_point" -> p.optString("label")
            else -> ""
        }
        if (LoopGuard.isAccessibilityTrap(label))
            return "Blocked: never toggle TalkBack or screen readers. Control X accessibility is already ON."
        return null
    }

    private val TAPS = setOf("click", "click_text", "tap_point", "long_press")

    private fun guardSteps(): List<LoopGuard.Step> = (0 until steps.length()).mapNotNull { i ->
        steps.optJSONObject(i)?.let {
            val action = it.optString("action")
            val missed = action in TAPS && it.has("screen_changed") && !it.optBoolean("screen_changed")
            LoopGuard.Step(action, it.optJSONObject("params")?.toString() ?: "{}", it.optBoolean("ok") && !missed)
        }
    }

    /** Short "what was done" line saved for learning, e.g. `whatsapp{...} → click "Send"`. */
    private fun recipe(): String = (0 until steps.length()).mapNotNull { steps.optJSONObject(it) }
        .filter { it.optBoolean("ok") }
        .joinToString(" → ") { s ->
            val p = s.optJSONObject("params") ?: JSONObject()
            val detail = listOf("app_name", "query", "contact_name", "target_text", "page", "global_type", "direction", "label")
                .mapNotNull { k -> p.optString(k).takeIf { it.isNotBlank() }?.let { "$k:${it.take(40)}" } }
                .joinToString(",")
            s.optString("action") + if (detail.isNotBlank()) "{$detail}" else ""
        }
        .take(400)

    private fun lastError(): String = (steps.length() - 1 downTo 0).firstNotNullOfOrNull { i ->
        steps.optJSONObject(i)?.optString("error")?.takeIf { it.isNotBlank() }
    }.orEmpty()

    private fun record(a: AgentAction, ok: Boolean, error: String?, result: String? = null) {
        val s = JSONObject().put("action", a.action).put("params", a.params).put("ok", ok)
        if (error != null) s.put("error", error.take(200))
        if (result != null) s.put("result", result)
        steps.put(s)
    }

    private fun speak(text: String) {
        val t = tts ?: return
        if (!ttsReady) return
        t.language = if (language == "en-IN") Locale("en", "IN") else Locale("hi", "IN")
        lastSpoken = text.take(600)
        lastSpokenAt = System.currentTimeMillis()
        t.speak(text.take(600), TextToSpeech.QUEUE_ADD, null, "jarvis_${System.nanoTime()}")
    }

    /** True while the agent's voice is still talking (used to wait before listening again). */
    fun isSpeaking(): Boolean = tts?.isSpeaking == true

    /** Lets other speakers (the app screen) register what they said, for echo filtering. */
    fun noteSpoken(text: String) { lastSpoken = text; lastSpokenAt = System.currentTimeMillis() }

    /** True when [heard] is most likely the assistant's own last reply picked up by the mic. */
    fun isOwnVoice(heard: String): Boolean = QuickCommand.isEcho(heard, lastSpoken, System.currentTimeMillis() - lastSpokenAt)

    private fun status(s: String) { listener?.onStatus(s) }
    private fun log(s: String) { listener?.onLog(s) }
}
