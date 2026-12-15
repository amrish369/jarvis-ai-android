package com.amrish.jarvis.autopilot

import com.amrish.jarvis.JarvisAccessibilityService

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * The one primary agent loop: ask the server for one action, run it, wait for the screen to settle,
 * read the screen, and repeat until the goal is done, the user stops it, or 20 steps pass.
 *
 * Phase A additions:
 * - runs under [AgentService] (foreground) so Android does not kill it while other apps are in front;
 * - saves an encrypted checkpoint after every step ([CheckpointStore]); after a crash the app *offers*
 *   to resume, it never resumes on its own;
 * - retries only temporary network/429/5xx failures ([RetryPolicy]);
 * - local confirmation rules ([ConfirmationPolicy]) that the model cannot switch off;
 * - screen text is cleaned by [ScreenPrivacy] before it is sent to the AI;
 * - "done" is only reported when the last step actually succeeded.
 */
object AgentRunner {
    interface Listener {
        fun onStatus(text: String)
        fun onLog(line: String)
        fun onRunningChanged(running: Boolean)
    }

    const val MAX_STEPS = 20
    private val main = Handler(Looper.getMainLooper())
    private val api = AgentApi()
    private var executor: ActionExecutor? = null
    private var store: CheckpointStore? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private lateinit var appContext: Context

    var listener: Listener? = null
    @Volatile var running = false
        private set
    private var cancelled = false
    private var runId = 0
    private var taskId = ""
    private var goal = ""
    private var language = "hi-IN"
    private var steps = JSONArray()
    private var attempts = 0
    private var lastStepOk = true

    /** Values the agent must never send to the AI (filled from the vault in Phase C). */
    val sessionSecrets = mutableSetOf<String>()

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        executor = ActionExecutor(appContext)
        store = CheckpointStore(appContext).also { s -> runCatching { s.markRunningAsInterrupted() } }
        tts = TextToSpeech(appContext) { status -> ttsReady = status == TextToSpeech.SUCCESS }
    }

    fun start(goalText: String, lang: String) =
        begin(UUID.randomUUID().toString(), goalText, lang, JSONArray(), resumed = false)

    /** Task the app can offer to resume, or null. */
    fun resumable(): TaskCheckpoint? {
        val cp = runCatching { store?.latest() }.getOrNull() ?: return null
        return cp.takeIf {
            ResumeRule.canOfferResume(it.status, it.updatedAt, System.currentTimeMillis(), it.stepCount, MAX_STEPS)
        }
    }

    /** Called only after the owner tapped Resume. */
    fun resume(cp: TaskCheckpoint) = begin(cp.id, cp.goal, cp.language, cp.steps, resumed = true)

    fun discardResumable() {
        resumable()?.let { runCatching { store?.setStatus(it.id, TaskStatus.CANCELLED) } }
    }

    private fun begin(id: String, goalText: String, lang: String, previous: JSONArray, resumed: Boolean) {
        if (running) { status("Pehle wala kaam chal raha hai"); return }
        running = true
        cancelled = false
        runId++
        taskId = id
        goal = goalText
        language = lang
        steps = previous
        attempts = 0
        lastStepOk = true
        listener?.onRunningChanged(true)
        log(if (resumed) "Resuming: $goalText" else "You: $goalText")
        AgentService.start(appContext, goalText.take(80))
        checkpoint(TaskStatus.RUNNING)
        JarvisAccessibilityService.instance?.showStopButton { stop() }
        nextStep(runId)
    }

    fun stop() {
        if (!running) return
        cancelled = true
        tts?.stop()
        speak(if (language == "en-IN") "Stopped." else "Ruk gaya.")
        finish(TaskStatus.STOPPED, "STOPPED")
    }

    private fun finish(taskStatus: String, statusText: String) {
        running = false
        runId++
        sessionSecrets.clear()
        JarvisAccessibilityService.instance?.let { it.hideStopButton(); it.hideConfirmation() }
        runCatching { store?.setStatus(taskId, taskStatus) }
        AgentService.stop(appContext)
        AgentService.result(appContext, resultTitle(taskStatus), "${goal.take(120)}\n${summary()}")
        status(statusText)
        listener?.onRunningChanged(false)
    }

    private fun resultTitle(s: String) = when (s) {
        TaskStatus.DONE -> "Task completed"
        TaskStatus.NOT_VERIFIED -> "Task finished, not verified"
        TaskStatus.CANCELLED -> "Task cancelled"
        TaskStatus.STOPPED -> "Task stopped"
        TaskStatus.STEP_LIMIT -> "Task stopped at step limit"
        else -> "Task failed"
    }

    private fun summary(): String {
        var ok = 0; var failed = 0
        for (i in 0 until steps.length()) if (steps.optJSONObject(i)?.optBoolean("ok") == true) ok++ else failed++
        return "$ok steps ok, $failed failed"
    }

    private fun checkpoint(s: String) {
        runCatching {
            store?.save(TaskCheckpoint(taskId, goal, language, steps, s, System.currentTimeMillis(), steps.length()))
        }
    }

    private fun nextStep(id: Int) {
        if (cancelled || id != runId) return
        if (steps.length() >= MAX_STEPS) {
            speak("Bahut steps ho gaye, ruk raha hoon.")
            finish(TaskStatus.STEP_LIMIT, "STEP LIMIT"); return
        }
        val service = JarvisAccessibilityService.instance
        val screen = ScreenPrivacy.redact(service?.describeScreen().orEmpty(), sessionSecrets)
        val fg = service?.foregroundPackage().orEmpty()
        val label = "THINKING… (step ${steps.length() + 1})"
        status(label)
        AgentService.update(appContext, "Step ${steps.length() + 1}: ${goal.take(60)}")
        api.agentStep(goal, language, steps, screen, fg) { result ->
            main.post {
                if (cancelled || id != runId) return@post
                result.onSuccess { attempts = 0; handle(id, it) }
                    .onFailure { err ->
                        attempts++
                        if (RetryPolicy.shouldRetry(err, attempts)) {
                            val wait = RetryPolicy.delayMs(attempts)
                            log("Retry $attempts/${RetryPolicy.MAX_ATTEMPTS - 1} in ${wait / 1000}s: ${err.message}")
                            status("RETRYING IN ${wait / 1000}s")
                            main.postDelayed({ nextStep(id) }, wait)
                            return@post
                        }
                        val msg = err.message ?: "unknown error"
                        log("Error: $msg")
                        speak(if (language == "en-IN") "Could not reach the AI server." else "AI server se baat nahi ho paayi.")
                        // A temporary failure that ran out of retries stays resumable.
                        if (RetryPolicy.isTemporary(err)) {
                            checkpoint(TaskStatus.INTERRUPTED)
                            running = false; runId++
                            JarvisAccessibilityService.instance?.let { it.hideStopButton(); it.hideConfirmation() }
                            AgentService.stop(appContext)
                            AgentService.result(appContext, "Task paused", "Network problem. Open Control X to resume.\n${goal.take(120)}")
                            status("PAUSED: $msg")
                            listener?.onRunningChanged(false)
                        } else finish(TaskStatus.FAILED, "FAILED: $msg")
                    }
            }
        }
    }

    private fun handle(id: Int, a: AgentAction) {
        if (a.speechReply.isNotBlank()) { log("Control X: ${a.speechReply}"); speak(a.speechReply) }
        if (a.action == "none") {
            if (lastStepOk) finish(TaskStatus.DONE, "DONE")
            else finish(TaskStatus.NOT_VERIFIED, "FINISHED — LAST STEP FAILED, NOT VERIFIED")
            return
        }
        log("→ ${a.action} ${a.params}")

        val service = JarvisAccessibilityService.instance
        val target = when (a.action) {
            "click", "long_press" -> service?.labelAt(a.params.optInt("index", -1)).orEmpty()
            "click_text" -> a.params.optString("target_text")
            else -> ""
        }
        if (!ConfirmationPolicy.needsConfirmation(a.action, a.requiresConfirmation, target)) { run(id, a); return }

        if (service == null) {
            speak("Confirmation ke liye Accessibility on karo.")
            finish(TaskStatus.FAILED, "NEEDS ACCESSIBILITY")
            return
        }
        status("WAITING FOR YOUR OK")
        checkpoint(TaskStatus.WAITING_CONFIRMATION)
        AgentService.update(appContext, "Waiting for your OK")
        val question = describeForConfirm(a, service)
        val shown = service.showConfirmation(question) { allowed ->
            main.post {
                if (cancelled || id != runId) return@post
                if (allowed) { checkpoint(TaskStatus.RUNNING); run(id, a) }
                else {
                    record(a, false, "User cancelled this step")
                    speak(if (language == "en-IN") "Okay, cancelled." else "Theek hai, cancel kar diya.")
                    finish(TaskStatus.CANCELLED, "CANCELLED")
                }
            }
        }
        if (!shown) { speak("Permission box nahi dikha paaya, ruk raha hoon."); finish(TaskStatus.FAILED, "CONFIRMATION FAILED") }
    }

    private fun describeForConfirm(a: AgentAction, s: JarvisAccessibilityService): String {
        val p = a.params
        return when (a.action) {
            "call" -> "Call ${p.optString("contact_name").ifBlank { p.optString("phone_number") }}?"
            "click", "long_press" -> "Tap \"${s.labelAt(p.optInt("index", -1)).take(60)}\"? ${a.speechReply}"
            "click_text" -> "Tap \"${p.optString("target_text").take(60)}\"? ${a.speechReply}"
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
                        if (a.done && r.isSuccess) finish(TaskStatus.DONE, "DONE") else main.postDelayed({ nextStep(id) }, 300)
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
                if (a.done && error == null) { finish(TaskStatus.DONE, "DONE"); return }
                main.postDelayed({ nextStep(id) }, settleDelay(a.action))
            }
        }
    }

    /** Time for the next screen to load before reading it. */
    private fun settleDelay(action: String): Long = when (action) {
        "launch_app", "open_url", "web_search", "youtube", "maps", "whatsapp", "compose_sms", "open_settings", "call", "open_dialer" -> 2500L
        "click", "click_text", "long_press", "global_action" -> 1500L
        "scroll", "type_text" -> 900L
        else -> 600L
    }

    private fun record(a: AgentAction, ok: Boolean, error: String?, result: String? = null) {
        lastStepOk = ok
        // Typed text is not kept in the history sent back to the AI if it is a known secret.
        val params = JSONObject(a.params.toString())
        if (a.action == "type_text" && sessionSecrets.any { params.optString("input_text").contains(it) })
            params.put("input_text", ScreenPrivacy.HIDDEN)
        val s = JSONObject().put("action", a.action).put("params", params).put("ok", ok)
        if (error != null) s.put("error", error.take(200))
        if (result != null) s.put("result", result)
        steps.put(s)
        checkpoint(TaskStatus.RUNNING)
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
