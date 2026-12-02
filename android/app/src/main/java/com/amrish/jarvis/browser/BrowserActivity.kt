package com.amrish.jarvis.browser

import android.content.Intent
import android.os.Bundle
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
import java.util.Locale

class BrowserActivity : AppCompatActivity(), TextToSpeech.OnInitListener {
    private lateinit var agent: BrowserAgent
    private lateinit var address: EditText
    private lateinit var status: TextView
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var lastPageText = ""
    private var autoResearchPending = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Jarvis Secure Browser"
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
                    lastPageText = page
                    if (autoResearchPending) {
                        autoResearchPending = false
                        val reply = buildExtractiveReply(page)
                        status.text = "AI-FREE SEARCH COMPLETE\n\n$reply"
                        speak(reply)
                    } else {
                        status.text = "Page loaded. Say read page, scroll down, or click [text]."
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
            text = "TAP TO CONTROL BY VOICE"
            setOnClickListener { listen() }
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
        }
    }

    private fun listen() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status.text = "Speech recognition unavailable"
            return
        }

        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this)

        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                status.text = "Listening…"
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(value: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                status.text = "Processing…"
            }
            override fun onError(error: Int) {
                status.text = "Speech error ($error). Tap voice again."
            }
            override fun onResults(results: Bundle?) {
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()

                if (spoken.isNotBlank()) handle(spoken)
                else status.text = "No speech detected"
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
            lower == "read page" ||
            lower == "read this page" ||
            lower.contains("पेज पढ़ो") -> {
                agent.readPage()
                speak(
                    lastPageText.take(2500)
                        .ifBlank { "Page text is loading. Try again." }
                )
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

                if (agent.search(query)) speak("Searching Google for $query")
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

            else -> speak(
                "Try search for cats, read page, scroll down, click a link, or go back."
            )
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
        tts?.speak(text.take(2500), TextToSpeech.QUEUE_FLUSH, null, "jarvis_browser")
    }

    override fun onDestroy() {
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
