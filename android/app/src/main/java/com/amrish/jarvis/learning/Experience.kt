package com.amrish.jarvis.learning

import java.util.Locale

/** One finished task the assistant can learn from. */
data class Experience(
    val goal: String,
    val recipe: String,
    val success: Boolean,
    val note: String,
    val time: Long
)

/** Pure matching logic for the learning store (kept separate so it can be unit tested). */
object ExperienceMatch {
    private val STOP = setOf("the", "a", "to", "on", "me", "mein", "par", "pe", "ko", "karo", "kar", "do", "please", "jarvis", "hey", "and", "aur", "se", "ka", "ki", "ke", "hai")

    fun words(s: String): Set<String> = s.lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
        .split(" ").filter { it.length > 1 && it !in STOP }.toSet()

    /** 0..1 word overlap between two goals. */
    fun similarity(a: String, b: String): Double {
        val x = words(a); val y = words(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        return x.intersect(y).size.toDouble() / x.union(y).size
    }

    /** Short hint lines for the AI from the most similar past tasks, newest first. */
    fun hints(goal: String, past: List<Experience>, max: Int = 4): String =
        past.asSequence()
            .map { it to similarity(goal, it.goal) }
            .filter { it.second >= 0.34 }
            .sortedWith(compareByDescending<Pair<Experience, Double>> { it.second }.thenByDescending { it.first.time })
            .take(max)
            .joinToString("\n") { (e, _) ->
                val tag = if (e.success) "WORKED" else "FAILED"
                "- \"${e.goal.take(80)}\" $tag: ${e.recipe.take(220)}" + if (e.note.isNotBlank()) " (${e.note.take(100)})" else ""
            }
}
