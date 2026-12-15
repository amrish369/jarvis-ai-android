package com.amrish.jarvis.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.amrish.jarvis.JarvisAccessibilityService
import com.amrish.jarvis.MainActivity
import com.amrish.jarvis.Prefs
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.SpeechService

/**
 * Visible, user-started foreground service that waits for "Hey Jarvis".
 *
 * Offline mode (default): a small Vosk model runs on the phone with a tiny grammar
 * ("jarvis", "hey jarvis"), so nothing is sent to the internet and battery use stays low.
 * Until the model is downloaded, the old Android SpeechRecognizer loop is used as a fallback.
 *
 * On a wake word the mic is released and Control X listens for the command right on top of the
 * current app (through the accessibility service), or opens the app if accessibility is off.
 * Listening resumes automatically once nobody else is using the microphone.
 */
class WakeWordService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var paused = false

    // Offline (Vosk)
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var speechService: SpeechService? = null

    // Fallback (Android SpeechRecognizer)
    private var androidRecognizer: SpeechRecognizer? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, notification(statusText()))
        if (!hasMic()) { stopSelf(); return START_NOT_STICKY }
        if (!running) {
            running = true
            paused = false
            begin()
        }
        return START_STICKY
    }

    private fun hasMic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

    private fun begin() {
        if (!running || paused) return
        // Never fight the continuous conversation (or the bubble) for the microphone.
        if (VoiceState.micBusy()) { pauseForOthers(); return }
        handler.removeCallbacks(micWatch)
        handler.postDelayed(micWatch, 1500)
        val offline = Prefs.offlineWakeEnabled(this)
        when {
            offline && VoskModelManager.isReady(this) -> startVosk()
            offline -> {
                startAndroidFallback()
                downloadModel()
            }
            else -> startAndroidFallback()
        }
    }

    // ── offline model ──

    private fun downloadModel() {
        if (VoskModelManager.isDownloading()) return
        updateNotification("Downloading offline wake model (37 MB)…")
        VoskModelManager.download(this, onProgress = { pct ->
            if (pct % 10 == 0) handler.post { updateNotification("Downloading offline wake model… $pct%") }
        }) { error ->
            handler.post {
                if (!running) return@post
                if (error == null) {
                    // Switch from the online fallback to the offline model.
                    stopAndroidFallback()
                    if (!paused) startVosk()
                } else {
                    Log.w(TAG, "Vosk model download failed: $error")
                    updateNotification("Offline model failed, using online wake: say Jarvis")
                }
            }
        }
    }

    private fun startVosk() {
        if (!running || paused) return
        try {
            val m = model ?: Model(VoskModelManager.modelDir(this).absolutePath).also { model = it }
            val r = recognizer ?: Recognizer(m, SAMPLE_RATE, GRAMMAR).also { recognizer = it }
            speechService?.shutdown()
            speechService = SpeechService(r, SAMPLE_RATE).apply { startListening(voskListener) }
            updateNotification(statusText())
        } catch (e: Exception) {
            Log.w(TAG, "Vosk start failed, falling back", e)
            speechService = null
            startAndroidFallback()
        }
    }

    private fun stopVosk() {
        try { speechService?.stop() } catch (_: Exception) { }
        try { speechService?.shutdown() } catch (_: Exception) { }
        speechService = null
    }

    private val voskListener = object : org.vosk.android.RecognitionListener {
        override fun onPartialResult(hypothesis: String?) {
            if (WakePhrase.matches(field(hypothesis, "partial"))) onWake()
        }
        override fun onResult(hypothesis: String?) {
            if (WakePhrase.matches(field(hypothesis, "text"))) onWake()
        }
        override fun onFinalResult(hypothesis: String?) = Unit
        override fun onError(exception: Exception?) {
            Log.w(TAG, "Vosk error", exception)
            handler.post { stopVosk(); handler.postDelayed({ begin() }, 2000) }
        }
        override fun onTimeout() { handler.post { stopVosk(); begin() } }
    }

    private fun field(json: String?, key: String): String =
        try { JSONObject(json ?: "{}").optString(key) } catch (_: Exception) { "" }

    // ── online fallback ──

    private fun startAndroidFallback() {
        if (!running || paused) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return
        androidRecognizer?.destroy()
        androidRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onError(error: Int) { restartFallback(1200) }
                override fun onResults(results: Bundle?) {
                    val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty()
                    if (WakePhrase.matches(phrase)) onWake() else restartFallback(800)
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            try { startListening(request) } catch (_: Exception) { restartFallback(1500) }
        }
    }

    private fun restartFallback(delay: Long) {
        if (running && !paused && speechService == null) handler.postDelayed({ startAndroidFallback() }, delay)
    }

    private fun stopAndroidFallback() {
        androidRecognizer?.cancel()
        androidRecognizer?.destroy()
        androidRecognizer = null
    }

    // ── wake handling ──

    private fun onWake() {
        handler.post {
            if (!running || paused) return@post
            paused = true
            handler.removeCallbacksAndMessages(null)
            stopVosk()
            stopAndroidFallback()
            recognizer?.reset()
            updateNotification("Heard you, listening for the command…")
            val service = JarvisAccessibilityService.instance
            if (service != null) {
                // Mic needs a moment to be released before the command recognizer starts.
                handler.postDelayed({ service.listenForCommand() }, 250)
            } else {
                val launch = Intent(this, MainActivity::class.java).apply {
                    action = MainActivity.ACTION_WAKE
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                try { startActivity(launch) } catch (e: Exception) { Log.w(TAG, "Could not open app", e) }
            }
            handler.postDelayed({ resumeWhenFree() }, 6000)
        }
    }

    private val micWatch = object : Runnable {
        override fun run() {
            if (!running || paused) return
            if (VoiceState.conversationActive || VoiceState.bubbleListening) pauseForOthers()
            else handler.postDelayed(this, 1500)
        }
    }

    private fun pauseForOthers() {
        paused = true
        handler.removeCallbacks(micWatch)
        stopVosk()
        stopAndroidFallback()
        updateNotification("Paused while Control X is listening")
        handler.postDelayed({ resumeWhenFree() }, 2000)
    }

    private fun resumeWhenFree() {
        if (!running) return
        if (VoiceState.micBusy()) { handler.postDelayed({ resumeWhenFree() }, 2000); return }
        paused = false
        begin()
    }

    // ── notification ──

    private fun statusText(): String = when {
        speechService != null -> "Offline wake word on. Say \"Hey Jarvis\""
        Prefs.offlineWakeEnabled(this) && !VoskModelManager.isReady(this) -> "Wake word on (online until the offline model downloads)"
        else -> "Wake word on. Say \"Jarvis\""
    }

    private fun notification(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Control X listening")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Stop", stopPendingIntent())
            .build()

    private fun updateNotification(text: String) {
        if (!running) return
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(text))
    }

    private fun stopPendingIntent(): PendingIntent {
        val intent = Intent(this, WakeWordService::class.java).setAction(ACTION_STOP)
        return PendingIntent.getService(
            this, 41, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Control X wake", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        stopVosk()
        stopAndroidFallback()
        recognizer = null
        model = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.amrish.jarvis.voice.STOP_WAKE"
        private const val TAG = "WakeWord"
        private const val CHANNEL_ID = "jarvis_wake_listener"
        private const val NOTIFICATION_ID = 741
        private const val SAMPLE_RATE = 16000.0f
        /** Tiny grammar: the recognizer can only output these, which keeps false wakes and CPU low. */
        private const val GRAMMAR = "[\"hey jarvis\", \"jarvis\", \"[unk]\"]"
    }
}
