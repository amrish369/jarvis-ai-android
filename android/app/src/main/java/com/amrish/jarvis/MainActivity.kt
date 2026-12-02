package com.amrish.jarvis

import android.Manifest
import android.app.AlertDialog
import android.app.Activity
import android.content.Intent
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
import android.widget.LinearLayout
import android.widget.TextView
import android.view.Gravity
import android.view.View
import android.graphics.Color
import android.graphics.Typeface
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.startForegroundService
import org.json.JSONObject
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
    private lateinit var appUpdater: AppUpdater

    private val micPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startListening()
        else {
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

    private val contactsPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) dialContact(pendingContactName)
        else setStatus("Contacts permission denied.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(5, 11, 20)
        window.navigationBarColor = Color.rgb(5, 11, 20)
        tts = TextToSpeech(this, this)
        buildUi()
        appUpdater = AppUpdater(this)
        refreshAccessibilityStatus()
        appUpdater.checkForUpdate()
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
        val updateButton = Button(this).apply {
            text = "CHECK FOR UPDATES"
            setOnClickListener { appUpdater.checkForUpdate(force = true) }
        }
        val accessibility = Button(this).apply {
            text = "Enable Phone Control"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val wakeStart = Button(this).apply {
            text = "START WAKE LISTENING"
            setOnClickListener { requestWakePermissionAndStart() }
        }
        val wakeStop = Button(this).apply {
            text = "STOP WAKE LISTENING"
            setOnClickListener {
                stopService(Intent(this@MainActivity,
                    com.amrish.jarvis.voice.WakeWordService::class.java))
                setStatus("WAKE LISTENING STOPPED")
            }
        }
        val permissions = Button(this).apply {
            text = "PERMISSIONS & ACCESS"
            setOnClickListener { showPermissionCenter() }
        }
        val listen = Button(this).apply {
            text = "TAP TO SPEAK ONCE"
            setOnClickListener {
                continuousMode = false
                requestMicAndListen()
            }
        }
        val conversation = Button(this).apply {
            text = "START CONTINUOUS CONVERSATION"
            setOnClickListener {
                if (continuousMode) stopConversation()
                else startConversation()
            }
        }
        listOf(title, subtitle, reactor, status, transcript, languageButton,
            conversation, listen, wakeStart, wakeStop, updateButton, permissions, accessibility)
            .forEach { layout.addView(it, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                if (it === reactor) 190 else LinearLayout.LayoutParams.WRAP_CONTENT
            )) }
        setContentView(layout)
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
            startConversation()
        }
    }

    private fun showPermissionCenter() {
        val mic = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val contacts = ContextCompat.checkSelfPermission(
            this, Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

        val accessibility = JarvisAccessibilityService.isEnabled()

        val details = """
            MICROPHONE: ${if (mic) "GRANTED" else "NOT GRANTED"}
            CONTACTS: ${if (contacts) "GRANTED" else "NOT GRANTED"}
            ACCESSIBILITY: ${if (accessibility) "ENABLED" else "DISABLED"}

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
            .setTitle("Jarvis Permission Centre")
            .setView(content)
            .setPositiveButton("CLOSE", null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized) refreshAccessibilityStatus()
        if (::appUpdater.isInitialized) appUpdater.resumePendingInstall()
    }

    private fun startConversation() {
        continuousMode = true
        setStatus("CONTINUOUS CONVERSATION STARTING")
        requestMicAndListen()
    }

    private fun stopConversation() {
        continuousMode = false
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

    private fun sendCommand(text: String) {
        setStatus("CONNECTING TO JARVIS…")
        api.decide(text, language) { result ->
            runOnUiThread {
                result.onSuccess { decision ->
                    transcript.text = "You: $text\n\nJarvis: ${decision.speechReply}"
                    dispatch(decision)
                    speak(decision.speechReply)
                }.onFailure {
                    setStatus("AI connection failed: ${it.message ?: "unknown error"}")
                    speak("AI server se connection nahi ho paaya.")
                }
            }
        }
    }

    private fun dispatch(decision: JarvisAction) {
        val params = decision.params
        val service = JarvisAccessibilityService.instance
        val ok = when (decision.action) {
            "none" -> true
            "launch_app" -> AppCatalog.launchByName(this, params.optString("package").ifBlank { params.optString("app_name").ifBlank { params.optString("name") } })
            "open_dialer" -> AppCatalog.openDialer(this, params.optString("phone_number").takeIf { it.isNotBlank() })
            "open_url" -> openSecureBrowser(params.optString("url"))
            "call_contact" -> requestContactDial(params.optString("contact_name"))
            "click_text" -> service?.clickText(params.optString("target_text")) ?: false
            "type_text" -> service?.typeText(params.optString("input_text")) ?: false
            "tap_xy" -> service?.tap(params.optInt("x", -1), params.optInt("y", -1)) ?: false
            "global_action" -> service?.global(params.optString("global_type")) ?: false
            else -> false
        }
        if (!ok && decision.action != "none") {
            setStatus(if (service == null && decision.action !in setOf("launch_app", "open_dialer"))
                "Enable Jarvis in Accessibility settings first." else "Action could not be completed.")
        } else setStatus("READY")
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
        setStatus(if (JarvisAccessibilityService.isEnabled()) "CONTROL ENGINE ONLINE"
            else "ENABLE ACCESSIBILITY CONTROL")
    }

    override fun onDestroy() {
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
