package com.amrish.jarvis.autopilot

import java.util.Locale

/**
 * Plain-text checks that run on the phone before anything goes to the AI:
 * simple "open X" commands, stop words, the assistant hearing its own voice, and "that was wrong" feedback.
 */
object QuickCommand {
    private val CONNECTORS = Regex("(?i)\\b(and|aur|then|phir|fir|par|pe|me|mein|ko|se|ki|ka|ke|search|play|bhejo|send|call|message)\\b")

    private val PREFIXES = listOf("open app ", "open the ", "open ", "launch ", "start ", "kholo ", "khol do ", "खोलो ", "ऐप खोलो ")
    private val SUFFIXES = listOf(
        " app kholo", " app open karo", " app khol do", " kholo", " khol do", " kholiye", " khol", " open karo", " open kar do",
        " open kijiye", " open", " chalao", " chala do", " chalu karo", " start karo", " launch karo",
        " खोलो", " खोल दो", " ओपन करो", " चलाओ", " चला दो"
    )

    private fun clean(text: String): String = text.trim()
        .replace(Regex("[.!?।,]+$"), "")
        .replace(Regex("^(?i)(hey |ok |okay )?(jarvis|जार्विस)[ ,]*"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** App name for a plain "open YouTube" / "YouTube kholo" command, or null when it is a bigger task. */
    fun openAppName(text: String): String? {
        val t = clean(text)
        val lower = t.lowercase(Locale.ROOT)
        var name: String? = null
        for (p in PREFIXES) if (lower.startsWith(p)) { name = t.substring(p.length); break }
        if (name == null) for (s in SUFFIXES) if (lower.endsWith(s)) { name = t.substring(0, t.length - s.length); break }
        val n = name?.trim()?.removeSuffix(" app")?.removePrefix("app ")?.trim() ?: return null
        if (n.isBlank() || n.length > 40 || n.split(" ").size > 3 || CONNECTORS.containsMatchIn(n)) return null
        return n
    }

    private val STOP = setOf(
        "stop", "stop it", "stop listening", "bas", "bas karo", "ruk", "ruko", "ruk jao", "band karo", "chup",
        "chup ho jao", "cancel", "so jao", "jarvis stop", "रुको", "बस", "बंद करो", "चुप"
    )

    fun isStop(text: String): Boolean = clean(text).lowercase(Locale.ROOT) in STOP

    private val WRONG = Regex("(?i)^(galat|wrong|ye galat hai|galat kiya|that'?s wrong|not this|nahi ye nahi|गलत)\\b")

    fun isWrongFeedback(text: String): Boolean = WRONG.containsMatchIn(clean(text))

    private fun norm(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()

    /**
     * True when the microphone most likely picked up the assistant's own reply
     * ("Opening YouTube" heard back as "opening youtube"), so it must not run again.
     */
    fun isEcho(heard: String, lastSpoken: String, msSinceSpoken: Long): Boolean {
        if (lastSpoken.isBlank() || msSinceSpoken > 15_000) return false
        val h = norm(heard); val s = norm(lastSpoken)
        if (h.length < 4) return false
        if (s.contains(h) || h == s) return true
        val hw = h.split(" ").toSet(); val sw = s.split(" ").toSet()
        val overlap = hw.count { it in sw }
        return hw.size >= 2 && overlap.toDouble() / hw.size >= 0.8
    }
}
