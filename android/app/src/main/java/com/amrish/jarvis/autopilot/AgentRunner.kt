package com.amrish.jarvis.autopilot

import com.amrish.jarvis.JarvisAccessibilityService
import com.amrish.jarvis.Prefs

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

    private const val MAX_STEPS = 20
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

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        executor = ActionExecutor(appContext)
        tts = TextToSpeech(appContext) { status -> ttsReady = status == TextToSpeech.SUCCESS }
    }

    fun start(goalText: String, lang: String) {
        if (running) { status("Pehle wala kaam chal raha hai"); return }
        running = true
        cancelled = false
        runId++
        goal = goalText
        language = lang
        steps = JSONArray()
        listener?.onRunningChanged(true)
        log("You: $goalText")
        JarvisAccessibilityService.instance?.showStopButton { stop() }
        nextStep(runId)
    }

    fun stop() {
        if (!running) return
        cancelled = true
        tts?.stop()
        speak(if (language == "en-IN") "Stopped." else "Ruk gaya.")
        finish("STOPPED")
    }

    private fun finish(statusText: String) {
        running = false
        runId++
        JarvisAccessibilityService.instance?.let { it.hideStopButton(); it.hideConfirmation() }
        status(statusText)
        listener?.onRunningChanged(false)
    }

    private fun nextStep(id: Int) {
        if (cancelled || id != runId) return
        if (steps.length() >= MAX_STEPS) { speak("Bahut steps ho gaye, ruk raha hoon."); finish("STEP LIMIT"); return }
        val service = JarvisAccessibilityService.instance
        val screen = service?.describeScreen().orEmpty()
        val fg = service?.foregroundPackage().orEmpty()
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
        if (screen.startsWith("Financial app")) return false
        if (elements < 8) return true
        val last = if (steps.length() > 0) steps.optJSONObject(steps.length() - 1) else null
        if (last != null && (!last.optBoolean("ok", true) || last.optString("action") == "tap_point")) return true
        return VISION_WORDS.containsMatchIn(goal)
    }

    private val VISION_WORDS = Regex(
        "(?i)screen|screenshot|dikh|dekh|photo|image|picture|tasveer|kya likha|read this|padh|icon|color|colour|chart|game"
    )

    private fun askServer(id: Int, screen: String, fg: String, screenshot: String?) {
        api.agentStep(goal, language, steps, screen, fg, screenshot) { result ->
            main.post {
                if (cancelled || id != runId) return@post
                result.onSuccess { handle(id, it) }
                    .onFailure {
                        val msg = it.message ?: "unknown error"
                        log("Error: $msg")
                        speak(if (language == "en-IN") "Could not reach the AI server." else "AI server se baat nahi ho paayi.")
                        finish("FAILED: $msg")
                    }
            }
        }
    }

    private fun handle(id: Int, a: AgentAction) {
        if (a.speechReply.isNotBlank()) { log("Control X: ${a.speechReply}"); speak(a.speechReply) }
        if (a.action == "none") { finish("DONE"); return }
        log("→ ${a.action} ${a.params}")

        val service = JarvisAccessibilityService.instance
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
                val error = executor?.execute(a.action, a.params) ?: "Not initialised"
                record(a, error == null, error)
                if (error != null) log("✗ $error")
                if (a.done && error == null) { finish("DONE"); return }
                main.postDelayed({ nextStep(id) }, settleDelay(a.action))
            }
        }
    }

    /** Time for the next screen to load before reading it. */
    private fun settleDelay(action: String): Long = when (action) {
        "launch_app", "open_url", "web_search", "youtube", "maps", "whatsapp", "compose_sms", "open_settings", "call", "open_dialer" -> 2500L
        "click", "click_text", "long_press", "tap_point", "global_action" -> 1500L
        "scroll", "type_text" -> 900L
        else -> 600L
    }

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
        t.speak(text.take(600), TextToSpeech.QUEUE_ADD, null, "jarvis_${System.nanoTime()}")
    }

    /** True while the agent's voice is still talking (used to wait before listening again). */
    fun isSpeaking(): Boolean = tts?.isSpeaking == true

    private fun status(s: String) { listener?.onStatus(s) }
    private fun log(s: String) { listener?.onLog(s) }
}
