package com.amrish.jarvis

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.Locale

class MainActivity : AppCompatActivity(), AgentRunner.Listener {
    private lateinit var status: TextView
    private lateinit var transcript: TextView
    private lateinit var scroll: ScrollView
    private lateinit var reactor: TextView
    private lateinit var languageButton: Button
    private lateinit var stopButton: Button
    private var speechRecognizer: SpeechRecognizer? = null
    private var language = "hi-IN"
    private val logLines = ArrayDeque<String>()

    private val permissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) startListening()
        else onStatus("Microphone permission is required for voice input.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(5, 11, 20)
        window.navigationBarColor = Color.rgb(5, 11, 20)
        AgentRunner.init(this)
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        AgentRunner.listener = this
        onRunningChanged(AgentRunner.running)
        if (!AgentRunner.running) refreshAccessibilityStatus()
    }

    private fun buildUi() {
        val bg = Color.rgb(5, 11, 20)
        val cyan = Color.rgb(66, 199, 255)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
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
            textSize = 96f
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
            text = "Tap the reactor and speak.\nTry: \"YouTube par lofi chalao\", \"Subah 6 baje ka alarm\", \"Rahul ko WhatsApp par hi bhejo\""
            textSize = 15f
            setTextColor(Color.WHITE)
            setPadding(8, 18, 8, 18)
        }
        scroll = ScrollView(this).apply { addView(transcript) }
        languageButton = Button(this).apply {
            text = "Language: Hindi"
            setOnClickListener {
                language = if (language == "hi-IN") "en-IN" else "hi-IN"
                text = if (language == "hi-IN") "Language: Hindi" else "Language: English"
            }
        }
        val listen = Button(this).apply {
            text = "TAP TO SPEAK"
            setOnClickListener { requestMicAndListen() }
        }
        stopButton = Button(this).apply {
            text = "STOP"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(150, 20, 30))
            setOnClickListener { AgentRunner.stop() }
        }
        val accessibility = Button(this).apply {
            text = "Enable Phone Control"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        val match = LinearLayout.LayoutParams.MATCH_PARENT
        layout.addView(title, LinearLayout.LayoutParams(match, wrap))
        layout.addView(subtitle, LinearLayout.LayoutParams(match, wrap))
        layout.addView(reactor, LinearLayout.LayoutParams(match, 170))
        layout.addView(status, LinearLayout.LayoutParams(match, wrap))
        layout.addView(scroll, LinearLayout.LayoutParams(match, 0, 1f))
        listOf(listen, stopButton, languageButton, accessibility).forEach {
            layout.addView(it, LinearLayout.LayoutParams(match, wrap))
        }
        setContentView(layout)
    }

    private fun requestMicAndListen() {
        if (AgentRunner.running) {
            onStatus("Task chal raha hai. Rokna ho to STOP dabao.")
            return
        }
        val wanted = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
        val missing = wanted.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (Manifest.permission.RECORD_AUDIO !in missing) startListening()
        else permissions.launch(missing.toTypedArray())
    }

    private fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            onStatus("Speech recognition is unavailable on this device.")
            return
        }
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = onStatus("LISTENING…")
            override fun onBeginningOfSpeech() { reactor.alpha = 0.65f }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { reactor.alpha = 1f; onStatus("THINKING…") }
            override fun onError(error: Int) {
                reactor.alpha = 1f
                onStatus("Speech error ($error). Tap to try again.")
            }
            override fun onResults(results: Bundle?) {
                reactor.alpha = 1f
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                if (spoken.isBlank()) { onStatus("No speech detected."); return }
                logLines.clear()
                if (!JarvisAccessibilityService.isEnabled()) onLog("Note: Phone Control off hai, sirf seedhe actions chalenge.")
                AgentRunner.start(spoken, language)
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

    // AgentRunner.Listener (always called on the main thread)
    override fun onStatus(text: String) {
        if (::status.isInitialized) status.text = text.uppercase(Locale.ROOT)
    }

    override fun onLog(line: String) {
        logLines.addLast(line)
        while (logLines.size > 60) logLines.removeFirst()
        if (::transcript.isInitialized) {
            transcript.text = logLines.joinToString("\n\n")
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    override fun onRunningChanged(running: Boolean) {
        if (::stopButton.isInitialized) stopButton.isEnabled = running
        if (::reactor.isInitialized) reactor.alpha = if (running) 0.8f else 1f
    }

    private fun refreshAccessibilityStatus() {
        onStatus(if (JarvisAccessibilityService.isEnabled()) "CONTROL ENGINE ONLINE" else "ENABLE ACCESSIBILITY CONTROL")
    }

    override fun onDestroy() {
        if (AgentRunner.listener === this) AgentRunner.listener = null
        speechRecognizer?.destroy()
        super.onDestroy()
    }
}
