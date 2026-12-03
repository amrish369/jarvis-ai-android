package com.amrish.jarvis

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.view.Gravity
import android.graphics.Color
import android.graphics.Typeface
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {
    private lateinit var status: TextView
    private lateinit var transcript: TextView
    private lateinit var reactor: TextView
    private lateinit var languageButton: Button
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var language = "hi-IN"
    private val api = JarvisApi()
    private var currentSessionId: String? = null
    private var isTaskRunning = false

    private val micPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startListening()
        else setStatus("Microphone permission is required for voice input.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(5, 11, 20)
        window.navigationBarColor = Color.rgb(5, 11, 20)
        tts = TextToSpeech(this, this)
        buildUi()
        refreshAccessibilityStatus()
    }

    private fun buildUi() {
        val bg = Color.rgb(5, 11, 20)
        val cyan = Color.rgb(66, 199, 255)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(28, 40, 28, 32)
            setBackgroundColor(bg)
        }
        val title = TextView(this).apply {
            text = "J.A.R.V.I.S"
            textSize = 28f
            letterSpacing = 0.22f
            setTextColor(cyan)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        val subtitle = TextView(this).apply {
            text = "PERSONAL AI CONTROL SYSTEM"
            textSize = 10f
            letterSpacing = 0.18f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }
        reactor = TextView(this).apply {
            text = "◉"
            textSize = 112f
            setTextColor(cyan)
            gravity = Gravity.CENTER
            setShadowLayer(28f, 0f, 0f, cyan)
            contentDescription = "Tap to speak to Jarvis"
            setOnClickListener { requestMicAndListen() }
        }
        status = TextView(this).apply {
            text = "SYSTEM STANDBY"
            textSize = 13f
            letterSpacing = 0.1f
            setTextColor(cyan)
            gravity = Gravity.CENTER
        }
        transcript = TextView(this).apply {
            text = "Tap the reactor and speak."
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(8, 22, 8, 22)
        }
        languageButton = Button(this).apply {
            text = "Language: Hindi"
            setOnClickListener {
                language = if (language == "hi-IN") "en-IN" else "hi-IN"
                text = if (language == "hi-IN") "Language: Hindi" else "Language: English"
            }
        }
        val accessibility = Button(this).apply {
            text = "Enable Phone Control"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val listen = Button(this).apply {
            text = "TAP TO SPEAK"
            setOnClickListener { requestMicAndListen() }
        }
        listOf(title, subtitle, reactor, status, transcript, languageButton, listen, accessibility)
            .forEach { layout.addView(it, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                if (it === reactor) 190 else LinearLayout.LayoutParams.WRAP_CONTENT
            )) }
        setContentView(layout)
    }

    private fun requestMicAndListen() {
        if (isTaskRunning) {
            setStatus("Task already running. Wait or restart app.")
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED) startListening()
        else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            setStatus("Speech recognition is unavailable on this device.")
            return
        }
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = setStatus("LISTENING…")
            override fun onBeginningOfSpeech() { reactor.alpha = 0.65f }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { reactor.alpha = 1f; setStatus("THINKING…") }
            override fun onError(error: Int) {
                reactor.alpha = 1f
                setStatus("Speech error ($error). Tap to try again.")
            }
            override fun onResults(results: Bundle?) {
                reactor.alpha = 1f
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                if (spoken.isBlank()) { setStatus("No speech detected."); return }
                transcript.text = "You: $spoken"
                startTask(spoken)
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        speechRecognizer?.startListening(intent)
    }

    private fun startTask(text: String) {
        isTaskRunning = true
        setStatus("CONNECTING TO JARVIS…")
        api.startTask(text, language) { result ->
            runOnUiThread {
                result.onSuccess { action ->
                    currentSessionId = action.sessionId
                    handleAction(action, text)
                }.onFailure {
                    isTaskRunning = false
                    setStatus("AI connection failed: ${it.message ?: "unknown error"}")
                    speak("AI server se connection nahi ho paaya.")
                }
            }
        }
    }

    private fun handleAction(action: JarvisAction, originalText: String) {
        transcript.text = "You: $originalText\n\nJarvis: ${action.speechReply}"
        speak(action.speechReply)

        if (action.done || action.action == "none") {
            isTaskRunning = false
            setStatus("READY")
            return
        }

        val success = dispatch(action)
        val error = if (!success) "Action failed" else null
        val screenSummary = JarvisAccessibilityService.instance?.getScreenSummary()

        val sid = currentSessionId
        if (sid == null) {
            isTaskRunning = false
            setStatus("Session lost")
            return
        }

        setStatus("WAITING FOR NEXT STEP…")
        api.sendFeedback(sid, success, error, screenSummary) { fbResult ->
            runOnUiThread {
                fbResult.onSuccess { next ->
                    handleAction(next, originalText)
                }.onFailure {
                    isTaskRunning = false
                    setStatus("Feedback failed: ${it.message}")
                }
            }
        }
    }

    private fun dispatch(decision: JarvisAction): Boolean {
        val params = decision.params
        val service = JarvisAccessibilityService.instance
        return when (decision.action) {
            "none" -> true
            "launch_app" -> AppCatalog.launchByName(this, params.optString("package").ifBlank { params.optString("app_name") })
            "open_dialer" -> AppCatalog.openDialer(this, params.optString("phone_number").takeIf { it.isNotBlank() })
            "click_text" -> service?.clickText(params.optString("target_text")) ?: false
            "type_text" -> service?.typeText(params.optString("input_text")) ?: false
            "tap_xy" -> service?.tap(params.optInt("x", -1), params.optInt("y", -1)) ?: false
            "global_action" -> service?.global(params.optString("global_type")) ?: false
            else -> false
        }
    }

    private fun setStatus(value: String) {
        status.text = value.uppercase(Locale.ROOT)
    }

    private fun speak(text: String) {
        tts?.speak(text.take(500), TextToSpeech.QUEUE_FLUSH, null, "jarvis_reply")
    }

    override fun onInit(statusCode: Int) {
        if (statusCode == TextToSpeech.SUCCESS) {
            tts?.language = Locale("hi", "IN")
        }
    }

    private fun refreshAccessibilityStatus() {
        setStatus(if (JarvisAccessibilityService.isEnabled()) "CONTROL ENGINE ONLINE"
            else "ENABLE ACCESSIBILITY CONTROL")
    }

    override fun onDestroy() {
        speechRecognizer?.destroy()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}