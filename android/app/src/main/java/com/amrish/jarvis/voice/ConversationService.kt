package com.amrish.jarvis.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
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
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.amrish.jarvis.JarvisAccessibilityService
import com.amrish.jarvis.MainActivity
import com.amrish.jarvis.Prefs
import com.amrish.jarvis.autopilot.AgentRunner
import com.amrish.jarvis.autopilot.QuickCommand

/**
 * Continuous voice conversation that keeps working after Control X goes to the background
 * (for example after it opens YouTube). Android only lets an app use the microphone in the
 * background from a visible foreground service, so the listening loop lives here, not in the screen.
 *
 * Loop: listen → hand the sentence to the agent → wait until the agent is finished and has stopped
 * talking (so it never hears itself) → listen again. Say "stop" / "bas" to end, or use the notification.
 */
class ConversationService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var running = false
    private var listening = false
    private var errorsInRow = 0

    override fun onCreate() {
        super.onCreate()
        createChannel()
        AgentRunner.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification("Listening… say a command"), type)
        } catch (e: Exception) {
            Log.w(TAG, "Could not start in foreground", e)
            stopSelf(); return START_NOT_STICKY
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
            !SpeechRecognizer.isRecognitionAvailable(this)) {
            stopSelf(); return START_NOT_STICKY
        }
        if (!running) {
            running = true
            isRunning = true
            VoiceState.conversationActive = true
            status("CONVERSATION ON — SPEAK ANYTIME")
            listenWhenFree(300)
        }
        return START_NOT_STICKY
    }

    /** Waits until the agent is done and silent, and the bubble isn't recording, then listens. */
    private fun listenWhenFree(delay: Long) {
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (!running) return
                if (AgentRunner.running || AgentRunner.isSpeaking() || VoiceState.bubbleListening) {
                    handler.postDelayed(this, 400)
                } else listenOnce()
            }
        }, delay)
    }

    private fun listenOnce() {
        if (!running || listening) return
        destroyRecognizer()
        val lang = Prefs.language(this)
        val rec = try { SpeechRecognizer.createSpeechRecognizer(this) } catch (e: Exception) { null }
        if (rec == null) { listenWhenFree(2000); return }
        recognizer = rec
        listening = true
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { status("LISTENING…"); updateNotification("Listening… say a command") }
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() { status("THINKING…") }
            override fun onError(error: Int) {
                listening = false
                if (!running) return
                val quiet = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                errorsInRow = if (quiet) 0 else errorsInRow + 1
                // Silence is normal: listen again quickly. Real errors back off so the phone isn't hammered.
                val delay = when {
                    quiet -> 250L
                    error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 1500L
                    errorsInRow > 5 -> 5000L
                    else -> 1000L
                }
                listenWhenFree(delay)
            }
            override fun onResults(results: Bundle?) {
                listening = false
                errorsInRow = 0
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                if (running) handle(spoken, lang)
            }
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
        }
        try { rec.startListening(intent) } catch (e: Exception) { listening = false; listenWhenFree(1500) }
    }

    private fun handle(spoken: String, lang: String) {
        if (spoken.isBlank()) { listenWhenFree(250); return }
        if (QuickCommand.isStop(spoken)) {
            if (AgentRunner.running) { AgentRunner.stop(); listenWhenFree(800) }
            else stopSelf()
            return
        }
        heard?.invoke(spoken)
        updateNotification("You: ${spoken.take(60)}")
        AgentRunner.start(spoken, lang)
        // Give the agent a moment to start (and speak) before checking whether the mic is free again.
        listenWhenFree(900)
    }

    private fun destroyRecognizer() {
        recognizer?.let { try { it.cancel(); it.destroy() } catch (_: Exception) { } }
        recognizer = null
        listening = false
    }

    private fun status(s: String) { onStatus?.invoke(s) }

    // ── notification ──

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 51, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 52, Intent(this, ConversationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Control X conversation")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
    }

    private fun updateNotification(text: String) {
        if (running) getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(text))
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Control X conversation", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onDestroy() {
        running = false
        isRunning = false
        VoiceState.conversationActive = false
        handler.removeCallbacksAndMessages(null)
        destroyRecognizer()
        status("CONVERSATION STOPPED")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.amrish.jarvis.voice.STOP_CONVERSATION"
        private const val TAG = "Conversation"
        private const val CHANNEL_ID = "jarvis_conversation"
        private const val NOTIFICATION_ID = 742

        @Volatile var isRunning = false
            private set
        /** Screen hooks (set by MainActivity while it is open). */
        @Volatile var onStatus: ((String) -> Unit)? = null
        @Volatile var heard: ((String) -> Unit)? = null
    }
}
