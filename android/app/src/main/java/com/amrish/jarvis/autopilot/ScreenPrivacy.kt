package com.amrish.jarvis.autopilot

/**
 * Cleans the screen text before it leaves the phone for the AI server.
 * Pure Kotlin so it is unit-tested; the accessibility service already replaces
 * password fields with a placeholder before this runs.
 */
object ScreenPrivacy {
    const val HIDDEN = "[hidden]"

    private val otpContext = Regex(
        "(?i)(otp|one.?time|verification|verify|code|pin|cvv|passcode|ओटीपी|कोड|सत्यापन)"
    )
    private val shortCode = Regex("(?<![\\d₹.,:/-])\\d{4,8}(?![\\d.,:/-])")
    // Indian mobile numbers, optionally with +91 / 0 prefix and a space or dash.
    private val phone = Regex("(?<!\\d)(?:\\+?91[ -]?|0)?[6-9]\\d{4}[ -]?\\d{5}(?!\\d)")
    private val aadhaar = Regex("(?<!\\d)\\d{4}[ -]\\d{4}[ -]\\d{4}(?!\\d)")
    private val email = Regex("(?i)[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}")
    private val card = Regex("(?<!\\d)(?:\\d[ -]?){13,19}(?!\\d)")

    /**
     * @param extraSecrets exact values that must never be sent (e.g. vault entries the agent just used).
     */
    fun redact(screen: String, extraSecrets: Collection<String> = emptyList()): String {
        var out = screen
        extraSecrets.filter { it.trim().length >= 3 }.sortedByDescending { it.length }.forEach {
            out = out.replace(it.trim(), HIDDEN, ignoreCase = true)
        }
        out = card.replace(out) { m -> if (m.value.count(Char::isDigit) >= 13) HIDDEN else m.value }
        out = aadhaar.replace(out, HIDDEN)
        out = phone.replace(out) { m -> maskPhone(m.value) }
        out = email.replace(out, "[email hidden]")
        // A short number on a line that talks about OTP/code is almost certainly a secret.
        out = out.lines().joinToString("\n") { line ->
            if (otpContext.containsMatchIn(line)) shortCode.replace(line, HIDDEN) else line
        }
        return out
    }

    private fun maskPhone(raw: String): String {
        val digits = raw.filter(Char::isDigit)
        return "[phone …" + digits.takeLast(2) + "]"
    }
}
