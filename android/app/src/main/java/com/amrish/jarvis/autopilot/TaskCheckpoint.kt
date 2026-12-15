package com.amrish.jarvis.autopilot

/** Status values written to the checkpoint store. */
object TaskStatus {
    const val RUNNING = "running"
    const val WAITING_CONFIRMATION = "waiting_confirmation"
    const val DONE = "done"
    const val NOT_VERIFIED = "not_verified"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"
    const val STOPPED = "stopped"
    const val STEP_LIMIT = "step_limit"
    const val INTERRUPTED = "interrupted"

    val unfinished = setOf(RUNNING, WAITING_CONFIRMATION, INTERRUPTED)
}

/** Pure resume rule: offer to resume only recent unfinished tasks, and never on its own. */
object ResumeRule {
    /** Older than this, the screen and the world have moved on; start fresh instead. */
    const val MAX_AGE_MS = 30 * 60 * 1000L

    fun canOfferResume(status: String, updatedAtMs: Long, nowMs: Long, stepCount: Int, maxSteps: Int): Boolean =
        status in TaskStatus.unfinished && nowMs - updatedAtMs in 0..MAX_AGE_MS && stepCount < maxSteps
}
