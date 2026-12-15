package com.amrish.jarvis.autopilot

/**
 * Local, authoritative rule for which agent steps need the owner's explicit OK.
 * The model's own requires_confirmation flag can add a confirmation but can never remove one.
 */
object ConfirmationPolicy {
    /** Actions that always need an OK, whatever the label. */
    private val alwaysConfirm = setOf("call")

    private val riskyWords = listOf(
        // English
        "send", "pay", "buy", "order", "purchase", "checkout", "delete", "remove", "uninstall",
        "install", "post", "publish", "submit", "confirm", "transfer", "book", "subscribe", "share",
        "reply", "call", "logout", "log out", "sign out", "reset", "erase", "cancel ride",
        "cancel booking", "cancel trip", "apply", "proceed", "agree", "accept", "request ride",
        // Hinglish
        "bhej", "bhejo", "book karo", "pay karo", "jama", "radd",
        // Hindi
        "भेजें", "भेजो", "भुगतान", "बुक", "जमा करें", "सबमिट", "पुष्टि", "रद्द", "हटाएं", "खरीदें",
        "ऑर्डर", "आवेदन", "स्वीकार"
    )

    fun isRiskyLabel(label: String): Boolean {
        val l = label.lowercase().trim()
        if (l.isEmpty()) return false
        return riskyWords.any { l.contains(it) }
    }

    /**
     * @param targetLabel label of the element a click/long-press/click_text would touch ("" if none).
     */
    fun needsConfirmation(action: String, modelAsked: Boolean, targetLabel: String): Boolean = when {
        modelAsked -> true
        action in alwaysConfirm -> true
        action == "click" || action == "long_press" || action == "click_text" -> isRiskyLabel(targetLabel)
        else -> false
    }
}
