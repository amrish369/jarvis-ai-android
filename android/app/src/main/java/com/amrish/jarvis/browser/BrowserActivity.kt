package com.amrish.jarvis.browser

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.amrish.jarvis.memory.MemoryStore
import java.util.Locale

class BrowserActivity : AppCompatActivity(), TextToSpeech.OnInitListener {
    private lateinit var agent: BrowserAgent
    private lateinit var address: EditText
    private lateinit var status: TextView
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var lastPageText = ""
    private var autoResearchPending = false
    private lateinit var memory: MemoryStore
    private val voiceHandler = Handler(Looper.getMainLooper())
    private var continuousListening = false
    private var listening = false
    private var speaking = false
    private var lastQuestion = ""

    private fun scheduleListening(delay: Long = 800L) {
        if (!continuousListening || isFinishing || isDestroyed) return
        voiceHandler.removeCallbacksAndMessages(null)
        voiceHandler.postDelayed({
            if (continuousListening && !speaking && !listening) listen()
        }, delay)
    }

    private fun stopVoice() {
        continuousListening = false
        listening = false
        voiceHandler.removeCallbacksAndMessages(null)
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
    }

    private fun saveResearch(category: String, content: String) {
        if (content.isNotBlank()) memory.remember(category, content.take(1800))
    }

    private fun answerFromPage(question: String): String? {
        val ignored = setOf(
            "what", "when", "where", "which", "who", "how", "does",
            "the", "and", "for", "are", "was", "is", "this", "that",
            "kya", "kaise", "kab", "kahan", "hai", "hain", "ka", "ki",
            "ke", "ko", "mein", "aur", "batao", "mujhe"
        )
        val words = Regex("[\\p{L}\\p{N}]{3,}")
            .findAll(question.lowercase(Locale.ROOT))
            .map { it.value }.filterNot { it in ignored }.toSet()
        if (words.isEmpty() || lastPageText.isBlank()) return null

        val ranked = lastPageText.replace(Regex("\\s+"), " ")
            .split(Regex("(?<=[.!?])\\s+"))
            .map { it.trim() }
            .filter { it.length in 25..600 }
            .map { sentence ->
                sentence to words.count {
                    sentence.lowercase(Locale.ROOT).contains(it)
                }
            }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(4)

        if (ranked.isEmpty()) return null
        val best = ranked.first().second
        return ranked.filter { it.second == best }
            .joinToString(" ") { it.first }.take(1500)
    }

    private fun searchAndRead(query: String) {
        lastQuestion = query
        autoResearchPending = true
        status.text = "Searching and reading results..."
        if (!agent.search(query)) {
            autoResearchPending = false
            speak("Search could not be started.")
        }
    }

    private fun processQuestion(question: String) {
        lastQuestion = question
        val answer = answerFromPage(question)
        if (answer != null) {
            val reply = "Current page ke mutabik: $answer"
            saveResearch("browser_qa", "Q: $question\nA: $reply")
            status.text = reply
            speak(reply)
        } else {
            status.text = "Page par answer nahi mila. Searching web..."
            searchAndRead(question)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Jarvis Secure Browser"
        memory = MemoryStore(this)
        tts = TextToSpeech(this, this)

        status = TextView(this).apply {
            text = "Jarvis Browser ready. HTTPS only; financial destinations blocked."
        }

        address = EditText(this).apply {
            hint = "https://example.com"
            setSingleLine(true)
        }

        agent = BrowserAgent(
            this,
            { message -> runOnUiThread { status.text = message } },
            { page ->
                runOnUiThread {
                    lastPageText = page.take(12000)
                    saveResearch("browser_page", "URL: ${agent.webView.url.orEmpty()}\n${lastPageText.take(1500)}")
                    if (autoResearchPending) {
                        autoResearchPending = false
                        val reply = buildExtractiveReply(lastPageText)
                        status.text = "SEARCH COMPLETE\n\n$reply"
                        saveResearch("browser_qa", "Q: $lastQuestion\nA: $reply")
                        speak(reply)
                    } else {
                        status.text = "Page loaded. Ask a question about this page."
                    }
                }
            }
        )

        val open = Button(this).apply {
            text = "OPEN WEBSITE"
            setOnClickListener {
                val raw = address.text.toString().trim()
                agent.navigate(
                    if (raw.startsWith("https://", true)) raw else "https://$raw"
                )
            }
        }

        val voice = Button(this).apply {
            text = "START CONTINUOUS VOICE"
            setOnClickListener {
                continuousListening = !continuousListening
                text = if (continuousListening) "CONTINUOUS VOICE: ON"
                       else "CONTINUOUS VOICE: OFF"
                if (continuousListening) listen() else stopVoice()
            }
        }

        val read = Button(this).apply {
            text = "READ PAGE"
            setOnClickListener { agent.readPage() }
        }

        val back = Button(this).apply {
            text = "BACK"
            setOnClickListener {
                if (!agent.goBack()) status.text = "No previous page"
            }
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(address, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(open)
            addView(voice)
            addView(read)
            addView(back)
            addView(status)
            addView(agent.webView, LinearLayout.LayoutParams(-1, 0, 1f))
        }

        setContentView(layout)

        intent.getStringExtra(EXTRA_URL)?.let {
            address.setText(it)
            agent.navigate(it)
        }

        intent.getStringExtra(EXTRA_AUTO_SEARCH_QUERY)?.takeIf { it.isNotBlank() }?.let {
            autoResearchPending = true
            address.setText(
                "https://www.google.com/search?q=" +
                    android.net.Uri.encode(it)
            )
            if (!agent.search(it)) {
                autoResearchPending = false
                status.text = "Could not start browser search."
            } else {
                status.text = "Searching and reading results…"
            }
        }
    }

    override fun onInit(code: Int) {
        if (code == TextToSpeech.SUCCESS) {
            tts?.language = Locale.forLanguageTag("hi-IN")
            tts?.setOnUtteranceProgressListener(
                object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(id: String?) {
                        runOnUiThread { speaking = true }
                    }
                    override fun onDone(id: String?) {
                        runOnUiThread {
                            speaking = false
                            scheduleListening()
                        }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) {
                        runOnUiThread {
                            speaking = false
                            scheduleListening()
                        }
                    }
                }
            )
        }
    }

    private fun listen() {
        if (!continuousListening || speaking || listening ||
            isFinishing || isDestroyed) return
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            status.text = "Microphone permission required."
            continuousListening = false
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status.text = "Speech recognition unavailable"
            return
        }

        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this)

        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                listening = true
                status.text = "LISTENING — Ask your question"
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(value: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                status.text = "Processing…"
            }
            override fun onError(error: Int) {
                listening = false
                status.text = "Listening retry..."
                scheduleListening(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1400L else 800L)
            }
            override fun onResults(results: Bundle?) {
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()

                listening = false
                if (spoken.isNotBlank()) handle(spoken)
                else status.text = "No speech detected"
                scheduleListening(1200L)
            }
            override fun onPartialResults(results: Bundle?) {}
            override fun onEvent(type: Int, params: Bundle?) {}
        })

        recognizer?.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
        )
    }

    private fun handle(raw: String) {
        val command = raw.trim()
        val lower = command.lowercase(Locale.ROOT)

        when {
            lower in listOf("stop listening", "stop voice", "सुनना बंद करो") -> {
                stopVoice()
                speak("Voice listening stopped.")
            }

            lower in listOf("resume listening", "start listening", "फिर सुनो") -> {
                continuousListening = true
                speak("Listening resumed.")
            }

            lower == "read page" ||
            lower == "read this page" ||
            lower.contains("पेज पढ़ो") -> {
                if (lastPageText.isNotBlank()) speak(lastPageText.take(2500))
                else {
                    agent.readPage()
                    speak("Page is loading. Please ask again.")
                }
            }

            lower.contains("scroll down") ||
            lower.contains("नीचे स्क्रॉल") -> {
                agent.scroll(true)
                speak("Scrolling down")
            }

            lower.contains("scroll up") ||
            lower.contains("ऊपर स्क्रॉल") -> {
                agent.scroll(false)
                speak("Scrolling up")
            }

            lower == "back" ||
            lower == "go back" ||
            lower == "पीछे जाओ" -> {
                speak(if (agent.goBack()) "Going back" else "No previous page")
            }

            lower.startsWith("search ") ||
            lower.startsWith("search for ") ||
            lower.startsWith("google ") ||
            lower.startsWith("सर्च ") ||
            lower.startsWith("खोजो ") -> {
                val query = command
                    .replace(Regex("(?i)^search( for)?\\s*"), "")
                    .replace(Regex("(?i)^google\\s*"), "")
                    .removePrefix("सर्च ")
                    .removePrefix("खोजो ")
                    .trim()

                if (query.isNotBlank()) searchAndRead(query)
                else speak("Say a search query")
            }

            lower.startsWith("click ") ||
            lower.startsWith("क्लिक ") -> {
                val target = command
                    .replace(Regex("(?i)^click\\s*"), "")
                    .removePrefix("क्लिक ")
                    .trim()

                if (target.isNotBlank()) {
                    AlertDialog.Builder(this)
                        .setTitle("Confirm website action")
                        .setMessage("Click visible item: $target?")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Confirm") { _, _ ->
                            agent.clickVisibleTextAfterApproval(target)
                            status.text = "Click requested: $target"
                        }
                        .show()
                }
            }

            lower.startsWith("open ") ||
            lower.startsWith("खोलो ") -> {
                val site = command
                    .replace(Regex("(?i)^open\\s*"), "")
                    .removePrefix("खोलो ")
                    .trim()

                agent.navigate(
                    if (site.startsWith("https://", true)) site
                    else "https://$site"
                )
            }

            else -> processQuestion(command)
        }
    }

    private fun buildExtractiveReply(page: String): String {
        val ignored = listOf(
            "skip to", "accessibility", "sign in", "sign out",
            "settings", "privacy", "terms", "feedback",
            "advertising", "images", "videos", "shopping", "maps"
        )

        val lines = page.lines()
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.length in 35..260 }
            .filterNot { line ->
                ignored.any { line.equals(it, ignoreCase = true) }
            }
            .distinct()
            .take(7)

        if (lines.isEmpty()) {
            return "Search page khul gaya, lekin readable snippets nahi mile."
        }

        return "Web search results se mili jaankari:\\n" +
            lines.mapIndexed { index, line ->
                "${index + 1}. $line"
            }.joinToString("\\n")
    }

    private fun speak(text: String) {
        if (text.isBlank()) {
            scheduleListening()
            return
        }
        speaking = true
        tts?.speak(
            text.take(2500),
            TextToSpeech.QUEUE_FLUSH,
            null,
            "jarvis_browser_${System.currentTimeMillis()}"
        ) ?: run {
            speaking = false
            scheduleListening()
        }
    }

    override fun onPause() {
        listening = false
        recognizer?.cancel()
        super.onPause()
    }

    override fun onDestroy() {
        stopVoice()
        tts?.stop()
        recognizer?.destroy()
        tts?.shutdown()
        agent.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "browser_url"
        const val EXTRA_AUTO_SEARCH_QUERY = "auto_search_query"
    }
}
