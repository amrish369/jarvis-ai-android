package com.amrish.jarvis

import android.Manifest
import android.app.AlertDialog
import android.app.Activity
import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Build
import android.provider.Settings
import android.provider.ContactsContract
import android.net.Uri
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.startForegroundService
import org.json.JSONObject
import com.amrish.jarvis.autopilot.AgentRunner
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {
    private lateinit var status: TextView
    private lateinit var transcript: TextView
    private lateinit var reactor: TextView
    private lateinit var languageButton: Button
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var language = "hi-IN"
    private var continuousMode = false
    private var restartPending = false
    private val api = JarvisApi()
    private val researchHistory = mutableListOf<Pair<String, String>>()
    private lateinit var appUpdater: AppUpdater

    private val micPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && pendingConversation) { pendingConversation = false; startConversation() }
        else if (granted) startListening()
        else {
            pendingConversation = false
            continuousMode = false
            setStatus("Microphone permission is required for voice input.")
        }
    }

    private var pendingContactName = ""

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startWakeListening()
        else setStatus("Notification permission denied. Wake mode not started.")
    }

    private var pendingAgentGoal: String? = null

    /** Contacts + Call are asked once, the first time a task goes to the agent. Denying still runs the task. */
    private val agentPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        pendingAgentGoal?.let { pendingAgentGoal = null; AgentRunner.start(it, language) }
    }

    private val agentLog = ArrayDeque<String>()

    private val contactsPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) dialContact(pendingContactName)
        else setStatus("Contacts permission denied.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.amrish.jarvis.auth.AuthStore.init(this)
        language = Prefs.language(this)
        window.statusBarColor = Color.rgb(5, 11, 20)
        window.navigationBarColor = Color.rgb(5, 11, 20)
        tts = TextToSpeech(this, this)
        buildUi()
        AgentRunner.init(this)
        attachAgentListener()
        attachConversationHooks()
        appUpdater = AppUpdater(this)
        watchControlState()
        refreshAccessibilityStatus()
    }

    // ── phone-control status: Disabled / Connecting / Connected / Disconnected, updated live ──

    private val uiHandler = Handler(Looper.getMainLooper())
    private val controlListener: (ControlState) -> Unit = { refreshAccessibilityStatus() }
    private val settingsObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            // The user just toggled the service in Settings: give Android time to bind it.
            AccessibilityStatus.onChanged(this@MainActivity, restartGrace = true)
        }
    }
    private val connectingTicker = Runnable { refreshAccessibilityStatus() }

    private fun watchControlState() {
        AccessibilityStatus.addListener(controlListener)
        try {
            contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, settingsObserver)
            contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED), false, settingsObserver)
        } catch (_: Exception) { }
    }


    private fun buildUi() {
        val bg = Color.BLACK
        val white = Color.WHITE

        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

        fun control(symbol: String, description: String, action: () -> Unit) =
            TextView(this).apply {
                text = symbol
                textSize = 27f
                gravity = Gravity.CENTER
                setTextColor(white)
                contentDescription = description
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.rgb(40, 40, 42))
                    setStroke(dp(1), Color.rgb(75, 75, 78))
                }
                setOnClickListener { action() }
            }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(16))
            setBackgroundColor(bg)
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        top.addView(
            control("☰", "Open menu") { showMainMenu() },
            LinearLayout.LayoutParams(dp(54), dp(54))
        )
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        top.addView(
            control("☷", "Settings") { showSettingsMenu() },
            LinearLayout.LayoutParams(dp(54), dp(54))
        )
        root.addView(top)

        val stage = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }

        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        reactor = TextView(this).apply {
            text = ""
            gravity = Gravity.CENTER
            contentDescription = "Tap to speak to Control X"
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.rgb(35, 91, 220),
                    Color.rgb(103, 157, 255),
                    Color.rgb(190, 214, 255)
                )
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(1), Color.rgb(135, 177, 255))
            }
            elevation = dp(18).toFloat()
            setOnClickListener {
                continuousMode = false
                requestMicAndListen()
            }
        }

        status = TextView(this).apply {
            text = "READY WHEN YOU ARE"
            textSize = 12f
            letterSpacing = 0.14f
            setTextColor(Color.rgb(185, 195, 215))
            gravity = Gravity.CENTER
            setPadding(0, dp(34), 0, dp(10))
        }

        transcript = TextView(this).apply {
            text = "Tap the orb and speak"
            textSize = 15f
            setTextColor(Color.rgb(230, 230, 235))
            gravity = Gravity.CENTER
            maxLines = 4
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }

        center.addView(reactor, LinearLayout.LayoutParams(dp(220), dp(220)))
        center.addView(status)
        center.addView(transcript)

        stage.addView(center, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ))
        root.addView(stage)

        AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(
                    reactor, View.SCALE_X, 1f, 1.045f, 1f
                ).apply {
                    duration = 2600
                    repeatCount = android.animation.ValueAnimator.INFINITE
                },
                ObjectAnimator.ofFloat(
                    reactor, View.SCALE_Y, 1f, 1.045f, 1f
                ).apply {
                    duration = 2600
                    repeatCount = android.animation.ValueAnimator.INFINITE
                },
                ObjectAnimator.ofFloat(
                    reactor, View.ALPHA, 0.94f, 1f, 0.94f
                ).apply {
                    duration = 2600
                    repeatCount = android.animation.ValueAnimator.INFINITE
                }
            )
            start()
        }

        val composer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(32).toFloat()
                setColor(Color.rgb(43, 43, 45))
                setStroke(dp(1), Color.rgb(70, 70, 73))
            }
            setPadding(dp(12), dp(7), dp(7), dp(7))
        }

        val message = EditText(this).apply {
            hint = "Ask Control X"
            setHintTextColor(Color.LTGRAY)
            setTextColor(white)
            textSize = 16f
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(dp(8), dp(8), dp(4), dp(8))
            background = null

            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    val command = text.toString().trim()
                    if (command.isNotBlank()) {
                        text.clear()
                        continuousMode = false
                        transcript.text = "You: $command"
                        sendCommand(command)
                    }
                    true
                } else false
            }
        }

        val mic = control("🎙", "Start voice input") {
            continuousMode = false
            requestMicAndListen()
        }.apply {
            textSize = 23f
        }

        val stop = control("×", "Stop voice session") {
            stopConversation()
            setStatus("VOICE SESSION STOPPED")
        }.apply {
            textSize = 30f
            setTextColor(Color.BLACK)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
        }

        composer.addView(message, LinearLayout.LayoutParams(0, dp(48), 1f))
        composer.addView(mic, LinearLayout.LayoutParams(dp(48), dp(48)))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bottom.addView(
            composer,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        bottom.addView(stop, LinearLayout.LayoutParams(dp(54), dp(54)).apply {
            marginStart = dp(10)
        })

        root.addView(bottom)
        setContentView(root)
    }

    private fun showMainMenu() {
        val items = arrayOf(
            "New voice conversation",
            "Open secure browser",
            "Start wake listening",
            "Stop wake listening",
            "Phone control & permissions",
            "Enable accessibility control"
        )

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Control X")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> startConversation()
                    1 -> startActivity(Intent(
                        this,
                        com.amrish.jarvis.browser.BrowserActivity::class.java
                    ))
                    2 -> requestWakePermissionAndStart()
                    3 -> {
                        stopService(Intent(
                            this,
                            com.amrish.jarvis.voice.WakeWordService::class.java
                        ))
                        setStatus("WAKE LISTENING STOPPED")
                    }
                    4 -> showPermissionCenter()
                    5 -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            }
            .show()
    }

    private fun showSettingsMenu() {
        val languageLabel =
            if (language == "hi-IN") "Switch to English" else "Switch to Hindi"

        val pairLabel = if (com.amrish.jarvis.auth.AuthStore.isPaired())
            "Device paired (${com.amrish.jarvis.auth.AuthStore.daysLeft()} days left)"
        else "Pair this device"

        val bubbleLabel = "Floating Jarvis bubble: " + if (Prefs.bubbleEnabled(this)) "ON" else "OFF"
        val visionLabel = "Screen vision for the agent: " + if (Prefs.visionEnabled(this)) "ON" else "OFF"
        val wakeLabel = "Offline \"Hey Jarvis\" model: " + when {
            !Prefs.offlineWakeEnabled(this) -> "OFF"
            com.amrish.jarvis.voice.VoskModelManager.isReady(this) -> "ON (downloaded)"
            else -> "ON (downloads on first use, 37 MB)"
        }

        val items = arrayOf(
            languageLabel,
            "Permissions & access",
            "Check for updates",
            "Accessibility settings",
            pairLabel,
            bubbleLabel,
            visionLabel,
            wakeLabel,
            "What Jarvis has learned"
        )

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Settings")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        language = if (language == "hi-IN") "en-IN" else "hi-IN"
                        Prefs.setLanguage(this, language)
                        setStatus(
                            if (language == "hi-IN") "LANGUAGE: HINDI"
                            else "LANGUAGE: ENGLISH"
                        )
                    }
                    1 -> showPermissionCenter()
                    2 -> appUpdater.checkForUpdate(force = true)
                    3 -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    4 -> showPairingDialog()
                    5 -> toggleBubble()
                    6 -> {
                        val on = !Prefs.visionEnabled(this)
                        Prefs.setVisionEnabled(this, on)
                        setStatus(if (on) "SCREEN VISION ON (Android 11+)" else "SCREEN VISION OFF")
                        if (on) transcript.text = "When an app's text can't be read, the agent sends a small screenshot " +
                            "to the AI so it can see the screen. Banking/UPI apps are never captured."
                    }
                    7 -> {
                        val on = !Prefs.offlineWakeEnabled(this)
                        Prefs.setOfflineWakeEnabled(this, on)
                        setStatus(if (on) "OFFLINE WAKE WORD ON" else "OFFLINE WAKE WORD OFF")
                        transcript.text = "Restart wake listening from the menu to apply."
                    }
                    8 -> showLearning()
                }
            }
            .show()
    }

    private fun showLearning() {
        com.amrish.jarvis.learning.LearningStore.init(this)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("What Jarvis has learned")
            .setMessage(com.amrish.jarvis.learning.LearningStore.summary() +
                "\n\nJarvis remembers what worked and what failed, on this phone only, and uses it next time. " +
                "Say \"galat\" right after a task to mark it as wrong.")
            .setPositiveButton("Close", null)
            .setNeutralButton("Forget everything") { _, _ ->
                com.amrish.jarvis.learning.LearningStore.clear()
                setStatus("LEARNING MEMORY CLEARED")
            }
            .show()
    }

    private fun toggleBubble() {
        val on = !Prefs.bubbleEnabled(this)
        Prefs.setBubbleEnabled(this, on)
        val service = JarvisAccessibilityService.instance
        if (!on) {
            service?.hideBubble()
            setStatus("BUBBLE OFF")
            return
        }
        if (service == null) {
            val state = AccessibilityStatus.current(this)
            if (state == ControlState.DISABLED) {
                setStatus("Enable Control X in Accessibility to show the bubble")
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } else {
                // Enabled but not bound yet: the bubble appears by itself once the service connects.
                setStatus(AccessibilityStatus.statusLine(state))
            }
            return
        }
        service.showBubble()
        setStatus("BUBBLE ON")
        transcript.text = "Tap the J bubble in any app and speak. Long-press opens Control X. Drag to move it."
    }

    private fun showPairingDialog() {
        val store = com.amrish.jarvis.auth.AuthStore
        if (store.isPaired()) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Device paired")
                .setMessage("This phone has its own access key, valid for ${store.daysLeft()} more days. " +
                    "Unpair to remove it from this phone.")
                .setNegativeButton("Close", null)
                .setPositiveButton("Re-pair") { _, _ -> askPairingCode() }
                .setNeutralButton("Unpair") { _, _ ->
                    store.clear()
                    setStatus("DEVICE UNPAIRED")
                }
                .show()
        } else askPairingCode()
    }

    private fun askPairingCode() {
        val input = EditText(this).apply {
            hint = "Pairing code"
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Pair this device")
            .setMessage("Enter the pairing code you set on the server. The code is sent once over HTTPS " +
                "and is not stored on the phone.")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Pair") { _, _ ->
                setStatus("PAIRING…")
                val device = (android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL).trim()
                com.amrish.jarvis.auth.PairingApi().pair(input.text.toString(), device) { result ->
                    runOnUiThread {
                        result.onSuccess {
                            setStatus("DEVICE PAIRED")
                            transcript.text = "Device paired. Access valid for ${com.amrish.jarvis.auth.AuthStore.daysLeft()} days."
                        }.onFailure { e ->
                            setStatus("PAIRING FAILED")
                            transcript.text = e.message ?: "Pairing failed."
                        }
                    }
                }
            }
            .show()
    }


    private fun requestWakePermissionAndStart() {
        if (ContextCompat.checkSelfPermission(
                this, Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            setStatus("Grant microphone permission, then start wake mode.")
            return
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }

        startWakeListening()
    }

    private fun startWakeListening() {
        if (Build.VERSION.SDK_INT >= 31 &&
            !android.os.PowerManager::class.java.isInstance(
                getSystemService(android.content.Context.POWER_SERVICE)
            )) {
            setStatus("Power service unavailable.")
            return
        }

        val intent = Intent(this, com.amrish.jarvis.voice.WakeWordService::class.java)
        try {
            startForegroundService(this, intent)
            setStatus("WAKE LISTENING STARTED")
        } catch (e: Exception) {
            setStatus("Could not start wake mode: ${e.message ?: "system restriction"}")
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == ACTION_WAKE) {
            // One command after "Hey Jarvis" (accessibility off). Continuous mode is started from the menu.
            continuousMode = false
            requestMicAndListen()
        }
    }

    private fun showPermissionCenter() {
        val mic = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val contacts = ContextCompat.checkSelfPermission(
            this, Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

        val accessibility = AccessibilityStatus.details(AccessibilityStatus.current(this))

        val details = """
            MICROPHONE: ${if (mic) "GRANTED" else "NOT GRANTED"}
            CONTACTS: ${if (contacts) "GRANTED" else "NOT GRANTED"}
            ACCESSIBILITY: $accessibility

            Microphone and Contacts are requested only when needed.
            Accessibility must be enabled manually by you.
        """.trimIndent()

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 20, 40, 10)
        }

        content.addView(TextView(this).apply {
            text = details
            textSize = 15f
            setTextColor(Color.WHITE)
        })

        content.addView(Button(this).apply {
            text = "OPEN APP PERMISSION SETTINGS"
            setOnClickListener {
                val intent = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }
        })

        content.addView(Button(this).apply {
            text = "OPEN ACCESSIBILITY SETTINGS"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })

        AlertDialog.Builder(this)
            .setTitle("Control X Permission Centre")
            .setView(content)
            .setPositiveButton("CLOSE", null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized) refreshAccessibilityStatus()
    }

    /**
     * Continuous conversation runs in a foreground service so it keeps listening after Control X
     * opens another app. The screen only shows its status.
     */
    private fun startConversation() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingConversation = true
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED && !getPreferences(MODE_PRIVATE).getBoolean("asked_notif", false)) {
            // The "listening" notification needs this on Android 13+; asked once, works without it too.
            getPreferences(MODE_PRIVATE).edit().putBoolean("asked_notif", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 77)
        }
        continuousMode = false
        speechRecognizer?.cancel()
        try {
            startForegroundService(this, Intent(this, com.amrish.jarvis.voice.ConversationService::class.java))
            setStatus("CONVERSATION ON — SPEAK ANYTIME")
            transcript.text = "Keeps listening even in other apps. Say \"stop\" or \"bas\" to end, or use the notification."
        } catch (e: Exception) {
            setStatus("Could not start conversation: ${e.message ?: "system restriction"}")
        }
    }

    private var pendingConversation = false

    private fun attachConversationHooks() {
        com.amrish.jarvis.voice.ConversationService.onStatus = { s -> runOnUiThread { if (!isFinishing) setStatus(s) } }
        com.amrish.jarvis.voice.ConversationService.heard = { s -> runOnUiThread { if (!isFinishing) transcript.text = "You: $s" } }
    }

    private fun stopConversation() {
        AgentRunner.stop()
        stopService(Intent(this, com.amrish.jarvis.voice.ConversationService::class.java))
        continuousMode = false
        com.amrish.jarvis.voice.VoiceState.conversationActive = false
        restartPending = false
        speechRecognizer?.cancel()
        speechRecognizer?.destroy()
        speechRecognizer = null
        tts?.stop()
        setStatus("CONVERSATION STOPPED")
    }

    private fun scheduleNextListening(delayMs: Long = 500L) {
        if (!continuousMode || restartPending) return
        restartPending = true
        window.decorView.postDelayed({
            restartPending = false
            if (continuousMode && !isFinishing && !isDestroyed) startListening()
        }, delayMs)
    }

    private fun requestMicAndListen() {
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
                if (continuousMode) {
                    setStatus("LISTENING RETRY…")
                    scheduleNextListening(
                        if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1200L else 700L
                    )
                } else {
                    setStatus("Speech error ($error). Tap to try again.")
                }
            }
            override fun onResults(results: Bundle?) {
                reactor.alpha = 1f
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                if (spoken.isBlank()) {
                    setStatus("I DID NOT CATCH THAT. LISTENING AGAIN…")
                    scheduleNextListening()
                    return
                }
                transcript.text = "You: $spoken"
                sendCommand(spoken)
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


    private fun handleLocalAutomation(raw: String): Boolean {
        val command = raw.trim().replace(Regex("\\s+"), " ")
        if (command.isBlank()) return false

        val lower = command.lowercase(Locale.ROOT)

        fun reply(message: String) {
            transcript.text = "You: $command\n\nControl X: $message"
            setStatus(message)
            speak(message)
        }

        val settingsAction = when (lower) {
            "settings", "open settings", "सेटिंग्स खोलो" ->
                Settings.ACTION_SETTINGS
            "wifi settings", "open wifi settings", "वाईफाई सेटिंग्स" ->
                Settings.ACTION_WIFI_SETTINGS
            "bluetooth settings", "open bluetooth settings", "ब्लूटूथ सेटिंग्स" ->
                Settings.ACTION_BLUETOOTH_SETTINGS
            "display settings", "open display settings", "डिस्प्ले सेटिंग्स" ->
                Settings.ACTION_DISPLAY_SETTINGS
            "sound settings", "open sound settings", "आवाज सेटिंग्स" ->
                Settings.ACTION_SOUND_SETTINGS
            "battery settings", "open battery settings", "बैटरी सेटिंग्स" ->
                Settings.ACTION_BATTERY_SAVER_SETTINGS
            "accessibility settings", "open accessibility settings",
            "एक्सेसिबिलिटी सेटिंग्स" ->
                Settings.ACTION_ACCESSIBILITY_SETTINGS
            else -> null
        }

        if (settingsAction != null) {
            return try {
                startActivity(Intent(settingsAction))
                reply("Opening Android settings.")
                true
            } catch (_: Exception) {
                reply("Settings screen unavailable.")
                true
            }
        }

        val globalAction = when (lower) {
            "back", "go back", "पीछे जाओ", "वापस जाओ" -> "BACK"
            "home", "go home", "home screen", "होम जाओ" -> "HOME"
            "recent apps", "recents", "हाल के ऐप" -> "RECENTS"
            "show notifications", "open notifications",
            "notifications", "नोटिफिकेशन दिखाओ" -> "NOTIFICATIONS"
            "quick settings", "open quick settings", "क्विक सेटिंग्स" ->
                "QUICK_SETTINGS"
            else -> null
        }

        if (globalAction != null) {
            val service = JarvisAccessibilityService.instance
            if (service == null) {
                reply(AccessibilityStatus.unavailableMessage(AccessibilityStatus.current(this)))
                return true
            }
            val ok = service.global(globalAction)
            reply(if (ok) "Done." else "Action unavailable.")
            return true
        }

        val downCommands = listOf(
            "scroll down", "page down", "नीचे स्क्रॉल", "नीचे स्क्रॉल करो"
        )
        val upCommands = listOf(
            "scroll up", "page up", "ऊपर स्क्रॉल", "ऊपर स्क्रॉल करो"
        )

        if (lower in downCommands || lower in upCommands) {
            val service = JarvisAccessibilityService.instance
            if (service == null) {
                reply(AccessibilityStatus.unavailableMessage(AccessibilityStatus.current(this)))
                return true
            }

            val metrics = resources.displayMetrics
            val x = metrics.widthPixels / 2
            val down = lower in downCommands

            val ok = if (down) {
                service.swipe(
                    x, (metrics.heightPixels * 0.78f).toInt(),
                    x, (metrics.heightPixels * 0.28f).toInt()
                )
            } else {
                service.swipe(
                    x, (metrics.heightPixels * 0.28f).toInt(),
                    x, (metrics.heightPixels * 0.78f).toInt()
                )
            }

            reply(if (ok) "Scrolling." else "Scroll unavailable or blocked.")
            return true
        }


        // Media search commands: open the requested app and search its content.
        val mediaMatch = Regex(
            """^(?:open|launch|play|search)\s+(?:youtube|you\s*tube|yt)\s+(?:(?:play|search|for)\s+)?(.+)$""",
            RegexOption.IGNORE_CASE
        ).find(command)

        if (mediaMatch != null) {
            val query = mediaMatch.groupValues[1].trim()
            if (query.isBlank()) {
                val opened = AppCatalog.launchByName(this, "youtube")
                reply(if (opened) "Opening YouTube." else "YouTube app is not installed.")
                return true
            }

            try {
                val searchUri = Uri.parse(
                    "https://www.youtube.com/results?search_query=" +
                        Uri.encode(query)
                )
                val youtubeIntent = Intent(Intent.ACTION_VIEW, searchUri).apply {
                    setPackage("com.google.android.youtube")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }

                if (youtubeIntent.resolveActivity(packageManager) != null) {
                    startActivity(youtubeIntent)
                    reply("YouTube par $query search kar raha hoon.")
                } else {
                    val opened = AppCatalog.launchByName(this, "youtube")
                    if (opened) {
                        reply("YouTube khol diya. Search manually: $query")
                    } else {
                        reply("YouTube app installed nahi hai. Search browser mein khol raha hoon.")
                        openBrowserResearch("YouTube $query")
                    }
                }
            } catch (_: Exception) {
                reply("YouTube search open nahi ho paayi.")
            }
            return true
        }

        // Browser / search commands pehle handle karo
        // Only plain search requests; anything mentioning an app or a task goes to the agent.
        val mentionsTask = Regex("(?i)whatsapp|youtube|message|msg|call|alarm|timer|torch|sms|maps|bhej|chala|play|\\b(aur|and|then|phir)\\b").containsMatchIn(lower)
        if (!mentionsTask && (lower.startsWith("search") || lower.startsWith("google") ||
            lower.startsWith("open browser") || lower.startsWith("browser") ||
            lower.startsWith("सर्च") || lower.startsWith("खोज") ||
            lower.endsWith(" search karo") || lower.endsWith(" google karo"))) {
            val query = command
                .replace(Regex("(?i)(open\\s+)?(browser\\s+)?(search\\s+)?"), "")
                .replace(Regex("(?i)\\s*(google|browser|search)\\s*"), " ")
                .trim()
                .ifBlank { command }
            openBrowserResearch(query)
            return true
        }

        val appName = when {
            lower.startsWith("open app ") ->
                command.substring(9).trim()
            lower.startsWith("open ") ->
                command.substring(5).trim()
            lower.startsWith("launch ") ->
                command.substring(7).trim()
            lower.startsWith("खोलो ") ->
                command.removePrefix("खोलो ").trim()
            lower.startsWith("ऐप खोलो ") ->
                command.removePrefix("ऐप खोलो ").trim()
            else -> ""
        }

        // "open X and do Y" is a task for the agent, not a plain app launch.
        val simpleApp = appName.isNotBlank() && appName.split(" ").size <= 3 &&
            !Regex("(?i)\\b(and|aur|then|phir|par|pe|me|mein|ko|se)\\b").containsMatchIn(appName)
        if (simpleApp) {
            if (appName.length > 80) {
                reply("App name is too long.")
                return true
            }

            val opened = AppCatalog.launchByName(this, appName)
            reply(
                if (opened) "Opening $appName."
                else "$appName unavailable or blocked by security policy."
            )
            return true
        }

        return false
    }

    private fun sendCommand(text: String) {
        // The mic sometimes hears Control X's own reply ("Opening YouTube"): never run that again.
        if (AgentRunner.isOwnVoice(text)) { setStatus("READY"); scheduleNextListening(); return }
        if (handleLocalAutomation(text)) return

        val isTask = Regex("(?i)whatsapp|youtube|message|msg|call|alarm|timer|torch|sms|maps|bhej|chala|play|lagao|band|on kar|off kar").containsMatchIn(text)
        val directQuery = if (isTask) null else HybridRouter.simpleSearchQuery(text)
        if (directQuery != null) {
            openBrowserResearch(directQuery)
            return
        }

        startAgent(text)
    }

    /** Multi-step agent: reads the screen, does one action, waits, repeats until the task is done. */
    private fun startAgent(goal: String) {
        agentLog.clear()
        val prefs = getSharedPreferences("control_x_agent", MODE_PRIVATE)
        val missing = listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE).filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty() && !prefs.getBoolean("asked_agent_permissions", false)) {
            prefs.edit().putBoolean("asked_agent_permissions", true).apply()
            pendingAgentGoal = goal
            agentPermissions.launch(missing.toTypedArray())
            return
        }
        when (AccessibilityStatus.current(this)) {
            ControlState.DISABLED -> setStatus("Enable Control X in Accessibility for screen control")
            ControlState.DISCONNECTED -> setStatus(AccessibilityStatus.statusLine(ControlState.DISCONNECTED))
            else -> Unit // connected, or connecting: the agent waits for the live service itself
        }
        AgentRunner.start(goal, language)
    }

    private fun attachAgentListener() {
        AgentRunner.listener = object : AgentRunner.Listener {
            override fun onStatus(text: String) = runOnUiThread { setStatus(text) }
            override fun onLog(line: String) = runOnUiThread {
                agentLog.addLast(line)
                while (agentLog.size > 8) agentLog.removeFirst()
                transcript.text = agentLog.joinToString("\n\n")
            }
            override fun onRunningChanged(running: Boolean) = runOnUiThread {
                if (!running && continuousMode) resumeListeningAfterAgent()
            }
        }
    }

    /** Waits until the agent has finished talking, so the mic does not hear its own voice. */
    private fun resumeListeningAfterAgent(attempt: Int = 0) {
        if (!continuousMode || isFinishing || isDestroyed) return
        if (AgentRunner.isSpeaking() && attempt < 75) {
            window.decorView.postDelayed({ resumeListeningAfterAgent(attempt + 1) }, 400L)
        } else scheduleNextListening(600L)
    }

    private fun openBrowserResearch(query: String) {
        val clean = query.trim().take(300)
        if (clean.length < 2) {
            speak("Kis topic par search karna hai?")
            return
        }

        setStatus("OPENING BROWSER — AI-FREE SEARCH…")
        transcript.text = "Searching browser: $clean"

        try {
            startActivity(
                Intent(this, com.amrish.jarvis.browser.BrowserActivity::class.java)
                    .putExtra(
                        com.amrish.jarvis.browser.BrowserActivity.EXTRA_AUTO_SEARCH_QUERY,
                        clean
                    )
            )
        } catch (_: Exception) {
            setStatus("BROWSER SEARCH FAILED")
            speak("Browser open nahi ho paaya.")
        }
    }

    private fun runWebResearch(query: String) {
        val clean = query.trim().take(1000)
        if (clean.length < 2) {
            speak("Kis topic par research karni hai?")
            return
        }

        setStatus("SEARCHING AND READING WEBSITES…")
        transcript.text = "Researching: $clean"

        val historySnapshot = researchHistory.toList()
        api.research(clean, language, historySnapshot) { result ->
            runOnUiThread {
                result.onSuccess { answer ->
                    researchHistory.add("user" to clean)
                    researchHistory.add("assistant" to answer.take(1200))
                    while (researchHistory.size > 8) researchHistory.removeAt(0)

                    transcript.text = answer.take(3500)
                    setStatus("RESEARCH COMPLETE")
                    speak(answer.take(1200))
                }.onFailure { error ->
                    setStatus("RESEARCH FAILED")
                    val message = error.message ?: "Unknown error"
                    transcript.text = "Research failed: $message"
                    speak("Research abhi complete nahi ho paayi. $message")
                }
            }
        }
    }

    private fun openSecureBrowser(url: String): Boolean {
        if (!com.amrish.jarvis.security.ActionPolicy.isSafeHttpsUrl(url)) return false
        return try {
            startActivity(
                Intent(this, com.amrish.jarvis.browser.BrowserActivity::class.java)
                    .putExtra(
                        com.amrish.jarvis.browser.BrowserActivity.EXTRA_URL,
                        url
                    )
            )
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun requestContactDial(name: String): Boolean {
        val clean = name.trim().take(100)
        if (clean.isBlank()) {
            setStatus("Contact name missing.")
            return false
        }
        pendingContactName = clean
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS)
            == PackageManager.PERMISSION_GRANTED) {
            return dialContact(clean)
        }
        contactsPermission.launch(Manifest.permission.READ_CONTACTS)
        return true
    }

    private fun dialContact(query: String): Boolean {
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val matches = mutableListOf<Pair<String, String>>()

        try {
            contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE ASC"
            )?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
                )
                val numberIndex = cursor.getColumnIndex(
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                )
                while (cursor.moveToNext()) {
                    if (nameIndex < 0 || numberIndex < 0) continue
                    val contactName = cursor.getString(nameIndex).orEmpty()
                    val number = cursor.getString(numberIndex).orEmpty()
                    if (contactName.isNotBlank() && number.isNotBlank()) {
                        matches.add(contactName to number)
                    }
                }
            }
        } catch (e: Exception) {
            setStatus("Could not read contacts: ${e.message ?: "unknown error"}")
            return false
        }

        val exact = matches.filter { it.first.equals(query, ignoreCase = true) }
        val candidates = if (exact.isNotEmpty()) exact else
            matches.filter { it.first.contains(query, ignoreCase = true) }

        if (candidates.isEmpty()) {
            setStatus("Contact not found: $query")
            speak("Contact nahi mila.")
            return false
        }

        val numbers = candidates.map { it.second }.distinct()
        if (numbers.size != 1) {
            setStatus("Multiple matching numbers. Use the full contact name.")
            speak("Ek se zyada number mile. Kripya poora naam batayein.")
            return false
        }

        return try {
            val intent = Intent(
                Intent.ACTION_DIAL,
                Uri.fromParts("tel", numbers.first(), null)
            )
            startActivity(intent)
            setStatus("Dialer opened. Review and confirm the call.")
            true
        } catch (e: Exception) {
            setStatus("Could not open dialer: ${e.message ?: "unknown error"}")
            false
        }
    }

    private fun setStatus(value: String) {
        status.text = value.uppercase(Locale.ROOT)
    }

    private fun speak(text: String) {
        AgentRunner.noteSpoken(text.take(500))
        if (!continuousMode) {
            tts?.speak(text.take(500), TextToSpeech.QUEUE_FLUSH, null, "jarvis_reply")
            return
        }
        val result = tts?.speak(
            text.take(500), TextToSpeech.QUEUE_FLUSH, null, "jarvis_reply"
        )
        if (result == null || result == TextToSpeech.ERROR) {
            scheduleNextListening(900L)
        }
    }

    override fun onInit(statusCode: Int) {
        if (statusCode == TextToSpeech.SUCCESS) {
            tts?.language = Locale("hi", "IN")
            tts?.setOnUtteranceProgressListener(
                object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit

                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == "jarvis_reply") runOnUiThread {
                            if (continuousMode) scheduleNextListening(450L)
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId == "jarvis_reply") runOnUiThread {
                            if (continuousMode) scheduleNextListening(900L)
                        }
                    }
                }
            )
        }
    }

    private fun refreshAccessibilityStatus() {
        if (!::status.isInitialized || isFinishing || isDestroyed) return
        val state = AccessibilityStatus.current(this)
        // Never overwrite the agent's own progress line while a task runs.
        if (!AgentRunner.running) setStatus(AccessibilityStatus.statusLine(state))
        uiHandler.removeCallbacks(connectingTicker)
        // While connecting, re-check every second so the line moves on to Connected or Disconnected by itself.
        if (state == ControlState.CONNECTING) uiHandler.postDelayed(connectingTicker, 1000L)
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(connectingTicker)
        AccessibilityStatus.removeListener(controlListener)
        try { contentResolver.unregisterContentObserver(settingsObserver) } catch (_: Exception) { }
        AgentRunner.listener = null
        com.amrish.jarvis.voice.ConversationService.onStatus = null
        com.amrish.jarvis.voice.ConversationService.heard = null
        continuousMode = false
        restartPending = false
        speechRecognizer?.destroy()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    companion object {
        const val ACTION_WAKE = "com.amrish.jarvis.ACTION_WAKE"
    }
}
