package com.amrish.jarvis.autopilot

/** Stops the agent from doing the same thing again and again. */
object LoopGuard {
    data class Step(val action: String, val params: String, val ok: Boolean)

    enum class Verdict { CONTINUE, DONE_REPEATED, STUCK }

    /** Actions that do the whole job at once; doing one twice means the first one already worked. */
    private val ONE_SHOT = setOf(
        "launch_app", "open_url", "web_search", "youtube", "maps", "open_settings", "set_alarm",
        "set_timer", "torch", "whatsapp", "compose_sms", "open_dialer", "media"
    )

    fun check(steps: List<Step>): Verdict {
        if (steps.size < 2) return Verdict.CONTINUE
        val a = steps[steps.size - 2]; val b = steps.last()
        val same = a.action == b.action && a.params == b.params
        if (same && a.ok && b.ok && b.action in ONE_SHOT) return Verdict.DONE_REPEATED
        if (steps.size >= 3) {
            val c = steps[steps.size - 3]
            if (same && c.action == b.action && c.params == b.params) return Verdict.STUCK
        }
        if (steps.size >= 4 && steps.takeLast(4).none { it.ok }) return Verdict.STUCK
        return Verdict.CONTINUE
    }

    /** Would this next action repeat a one-shot action that already succeeded? */
    fun repeatsSuccess(steps: List<Step>, action: String, params: String): Boolean =
        action in ONE_SHOT && steps.any { it.ok && it.action == action && it.params == params }

    private val SETTINGS_TRAP = Regex("(?i)talkback|talk back|select to speak|screen reader|voice assistant|टॉकबैक")

    /** Labels the agent must never toggle: Control X is already the accessibility service it needs. */
    fun isAccessibilityTrap(label: String): Boolean = SETTINGS_TRAP.containsMatchIn(label)
}
