package com.amrish.jarvis.autopilot

import java.util.Locale

/** Pure checks for "play a song/video" goals: what the goal wants and whether playback really started. */
object PlaybackCheck {
    enum class Result { PLAYING, PLAYER_PAUSED, NOT_IN_PLAYER, UNKNOWN }

    private val STRONG_PLAY = Regex("(?i)\\b(bajao|baja\\s*do|bajaa\\s*do|sunao|suna\\s*do|sunaao)\\b|बजाओ|बजा दो|सुनाओ")
    private val PLAY_VERB = Regex("(?i)\\b(play|chalao|chala\\s*do|chalaao|chalaa\\s*do|laga\\s*do|lagao|start|dekhna|dikhao|watch)\\b|चलाओ|चला दो|प्ले|लगाओ")
    private val MEDIA = Regex("(?i)\\b(song|songs|gaana|gana|gaane|gane|geet|music|video|videos|bhajan|track|album|movie|trailer|youtube|yt|lofi|podcast)\\b|गाना|गाने|गीत|वीडियो|यूट्यूब|भजन")

    /** True when the user wants something to actually play, not just a search. */
    fun wantsPlayback(goal: String): Boolean =
        STRONG_PLAY.containsMatchIn(goal) || (PLAY_VERB.containsMatchIn(goal) && MEDIA.containsMatchIn(goal))

    private val PLAYER_ID = Regex("(?i)watch_player|player_view|player_fragment|watch_while|player_overlays|player_control|youtube_controls")
    private val PAUSE_BUTTON = Regex("(?i)^(pause|pause video|वीडियो रोकें|रोकें)$")
    private val PLAY_BUTTON = Regex("(?i)^(play|play video|वीडियो चलाएं|चलाएं)$")

    /**
     * [signals] are `id:` / `desc:` strings from the screen. Music already playing before the task
     * ([musicActiveAtStart]) only counts when a player is visible, so an old song is not mistaken for success.
     */
    fun classify(musicActive: Boolean, musicActiveAtStart: Boolean, foreground: String, signals: List<String>): Result {
        val ids = signals.filter { it.startsWith("id:") }
        val descs = signals.filter { it.startsWith("desc:") }.map { it.removePrefix("desc:").trim() }
        val pauseShown = descs.any { PAUSE_BUTTON.matches(it) }
        val playShown = descs.any { PLAY_BUTTON.matches(it) }
        val inPlayer = ids.any { PLAYER_ID.containsMatchIn(it) } || pauseShown || playShown
        return when {
            musicActive && (!musicActiveAtStart || inPlayer) -> Result.PLAYING
            inPlayer && pauseShown && !playShown -> Result.PLAYING
            inPlayer -> Result.PLAYER_PAUSED
            foreground.lowercase(Locale.ROOT).contains("youtube") -> Result.NOT_IN_PLAYER
            else -> Result.UNKNOWN
        }
    }

    private val DURATION = Regex("(?i)\\d+\\s*(second|seconds|minute|minutes|hour|hours|sec|min|सेकंड|मिनट|घंटे|घंटा)|\\b\\d{1,2}:\\d{2}\\b")
    private val AD = Regex("(?i)\\b(sponsored|ad|ads|advertisement|promoted)\\b|प्रायोजित|विज्ञापन")
    private val SHORTS = Regex("(?i)\\bshorts?\\b|play short")
    private val NOT_VIDEO = Regex("(?i)^(search|voice search|back|navigate up|more options|filters?|go to channel|action menu|home|subscriptions|you|library|create)\$")

    /**
     * Index in [labels] of the most relevant video result: must look like a video (has a duration),
     * not an ad or Short, not already tried; scored by how many query words it contains, topmost wins ties.
     */
    fun bestResult(query: String, labels: List<String>, skip: Set<String>): Int? {
        val words = query.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 2 && it !in STOP_WORDS }
        var best: Int? = null
        var bestScore = -1
        labels.forEachIndexed { i, raw ->
            val l = raw.lowercase(Locale.ROOT)
            if (raw in skip || l.length < 12 || NOT_VIDEO.matches(raw.trim())) return@forEachIndexed
            if (!DURATION.containsMatchIn(l) || AD.containsMatchIn(l) || SHORTS.containsMatchIn(l)) return@forEachIndexed
            val score = words.count { l.contains(it) }
            if (score > bestScore) { best = i; bestScore = score }
        }
        return best
    }

    private val STOP_WORDS = setOf(
        "play", "song", "songs", "video", "youtube", "par", "pe", "on", "ka", "ki", "ke", "ko", "chalao", "bajao",
        "sunao", "karo", "do", "the", "a", "an", "gaana", "gana", "hindi", "please", "jarvis", "mera", "mujhe", "wala", "wali"
    )

    /** Search text for a playback goal when the AI did not give one: the goal minus command words. */
    fun queryFrom(goal: String): String = goal.split(Regex("\\s+"))
        .filter { it.lowercase(Locale.ROOT).trim(',', '.', '!', '?') !in COMMAND_WORDS }
        .joinToString(" ").trim().ifBlank { goal }

    private val COMMAND_WORDS = setOf("youtube", "par", "pe", "on", "play", "chalao", "bajao", "sunao", "karo", "kar", "do", "jarvis", "please", "mujhe", "chala", "baja")
}
