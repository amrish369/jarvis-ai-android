package com.amrish.jarvis.voice

/** Wake words for both engines. Hindi-script spellings come from the online fallback recognizer. */
object WakePhrase {
    private val words = listOf("jarvis", "जार्विस", "जारविस")

    fun matches(text: String): Boolean {
        val t = text.lowercase()
        return words.any { t.contains(it) }
    }
}
