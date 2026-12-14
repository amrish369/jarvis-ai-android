package com.amrish.jarvis.auth

/**
 * Pure helpers for the Worker's device tokens (format: dv1.<payload>.<signature>).
 * The app never verifies the signature — only the Worker can — it just decides
 * whether a stored token is still worth sending.
 */
object DeviceToken {
    /** Renew a little before expiry so a request never goes out with a token that dies mid-flight. */
    const val EXPIRY_MARGIN_SECONDS = 5 * 60L

    fun looksValid(token: String?): Boolean {
        if (token.isNullOrBlank() || token.length > 2048) return false
        val parts = token.split('.')
        if (parts.size != 3 || parts[0] != "dv1") return false
        val b64url = Regex("^[A-Za-z0-9_-]+$")
        return parts[1].matches(b64url) && parts[2].matches(b64url)
    }

    fun isUsable(token: String?, expiresAtEpochSeconds: Long, nowEpochSeconds: Long): Boolean =
        looksValid(token) && expiresAtEpochSeconds - EXPIRY_MARGIN_SECONDS > nowEpochSeconds

    /** Days left, rounded down, never negative. */
    fun daysLeft(expiresAtEpochSeconds: Long, nowEpochSeconds: Long): Long =
        ((expiresAtEpochSeconds - nowEpochSeconds) / 86_400L).coerceAtLeast(0L)

    /**
     * Which bearer to send: a usable paired token wins; otherwise the legacy build-time
     * token (kept only until the live Worker has pairing switched on); otherwise none.
     */
    fun chooseBearer(paired: String?, expiresAt: Long, legacy: String, now: Long): String? = when {
        isUsable(paired, expiresAt, now) -> paired
        legacy.isNotBlank() -> legacy
        else -> null
    }
}
