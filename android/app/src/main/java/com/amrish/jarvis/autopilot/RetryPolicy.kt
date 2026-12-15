package com.amrish.jarvis.autopilot

import java.io.IOException

/** HTTP failure from the gateway, keeping the status code so retries can be decided. */
class AgentHttpException(val code: Int, message: String) : IllegalStateException(message)

/** Only temporary failures are retried; a wrong answer or a 401 is never retried blindly. */
object RetryPolicy {
    const val MAX_ATTEMPTS = 3

    fun isTemporary(error: Throwable): Boolean = when (error) {
        is AgentHttpException -> error.code == 429 || error.code == 502 || error.code == 503 || error.code == 504
        is IOException -> true
        else -> false
    }

    /** 2 s, 5 s, 10 s. */
    fun delayMs(attempt: Int): Long = when (attempt) {
        1 -> 2_000L
        2 -> 5_000L
        else -> 10_000L
    }

    fun shouldRetry(error: Throwable, attemptsSoFar: Int): Boolean =
        attemptsSoFar < MAX_ATTEMPTS && isTemporary(error)
}
